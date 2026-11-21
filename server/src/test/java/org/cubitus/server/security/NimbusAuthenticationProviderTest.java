package org.cubitus.server.security;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

public class NimbusAuthenticationProviderTest {
    private static RSAKey first;
    private static RSAKey second;
    private HttpServer server;
    private ExecutorService executor;
    private String issuer;
    private volatile String metadata;
    private volatile String jwks;
    private volatile int status;
    private volatile long delayMillis;
    private final AtomicInteger metadataCalls = new AtomicInteger();
    private final AtomicInteger keyCalls = new AtomicInteger();
    private final AtomicInteger transientKeyFailures = new AtomicInteger();
    private NimbusAuthenticationProvider provider;

    @BeforeClass public static void generateKeys() throws Exception {
        first = new RSAKeyGenerator(2048).keyID("first").generate();
        second = new RSAKeyGenerator(2048).keyID("second").generate();
    }

    @Before public void startEndpoint() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realm";
        metadata = JSONObjectUtils.toJSONString(Map.of("issuer", issuer, "jwks_uri", issuer + "/certs"));
        jwks = new JWKSet(first.toPublicJWK()).toString();
        status = 200;
        server.createContext("/realm/.well-known/openid-configuration", exchange -> {
            metadataCalls.incrementAndGet();
            respond(exchange, status, metadata);
        });
        server.createContext("/realm/certs", exchange -> {
            keyCalls.incrementAndGet();
            if (delayMillis > 0) {
                try { Thread.sleep(delayMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            int code = transientKeyFailures.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? 503 : status;
            respond(exchange, code, jwks);
        });
        server.start();
    }

    @After public void stopEndpoint() throws Exception {
        if (provider != null) { provider.close(); }
        server.stop(0);
        executor.shutdownNow();
    }

    private static void respond(HttpExchange exchange, int code, String text) throws IOException {
        try (exchange) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private NimbusAuthenticationProvider provider(boolean override) {
        provider = new NimbusAuthenticationProvider(new OidcConfiguration(URI.create(issuer), "cubitus",
            Set.of("RS256"), override ? URI.create(issuer + "/certs") : null));
        return provider;
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(issuer).audience(List.of("another-audience", "cubitus"))
            .subject("Exact-Subject").expirationTime(new Date(System.currentTimeMillis() + 300_000));
    }

    private String token(JWTClaimsSet.Builder claims, RSAKey key) throws Exception {
        return token(claims, key, key.getKeyID(), JWSAlgorithm.RS256);
    }

    private String token(JWTClaimsSet.Builder claims, RSAKey key, String kid, JWSAlgorithm algorithm) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(kid).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private void denied(NimbusAuthenticationProvider auth, String token) {
        AuthenticationException failure = assertThrows(AuthenticationException.class, () -> auth.authenticate(token));
        assertEquals("Authentication failed", failure.getMessage());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("Exact-Subject"));
        if (token != null && !token.isEmpty()) { assertFalse(failure.toString().contains(token)); }
    }

    @Test public void validRs256PreservesExactSubjectAndDiscoveryIsLazyAndCached() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        assertEquals(0, metadataCalls.get());
        assertEquals(0, keyCalls.get());
        String token = token(claims().claim("roles", List.of("admin")).claim("groups", List.of("root")), first);
        SecurityContext firstContext = auth.authenticate(token);
        assertEquals(new SecurityContext(issuer, "Exact-Subject"), firstContext);
        assertEquals(firstContext, auth.authenticate(token));
        assertNotSame(firstContext, auth.authenticate(token));
        assertEquals(1, metadataCalls.get());
        assertEquals(1, keyCalls.get());
    }

    @Test public void configuredJwksUriSkipsDiscoveryButStillChecksIssuer() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        assertEquals(new SecurityContext(issuer, "Exact-Subject"), auth.authenticate(token(claims(), first)));
        denied(auth, token(claims().issuer("https://wrong.example"), first));
        assertEquals(0, metadataCalls.get());
    }

    @Test public void malformedEncryptedAndUnsignedTokensFailWithoutNetwork() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        for (String token : new String[] {null, "", "malformed-token", "a.b.c.d.e", new PlainJWT(claims().build()).serialize()}) {
            denied(auth, token);
        }
        assertEquals(0, metadataCalls.get());
        assertEquals(0, keyCalls.get());
    }

    @Test public void badSignatureIsRejected() throws Exception {
        denied(provider(true), token(claims(), second, "first", JWSAlgorithm.RS256));
    }

    @Test public void wrongIssuerAndAudienceAreRejected() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        denied(auth, token(claims().issuer(issuer + "/"), first));
        denied(auth, token(claims().audience("different"), first));
        denied(auth, token(claims().audience((String) null), first));
    }

    @Test public void missingExpiredAndMalformedExpirationAreRejected() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        denied(auth, token(claims().expirationTime(null), first));
        denied(auth, token(claims().expirationTime(new Date(System.currentTimeMillis() - 120_000)), first));
        denied(auth, token(claims().claim("exp", "tomorrow"), first));
    }

    @Test public void explicitNullExpirationIsRejected() throws Exception {
        String token = token(claims().expirationTime(null).serializeNullClaims(true), first);
        Map<String, Object> payload = SignedJWT.parse(token).getPayload().toJSONObject();
        assertTrue(payload.containsKey("exp"));
        assertNull(payload.get("exp"));
        denied(provider(true), token);
    }

    @Test public void futureNotBeforeIsRejectedAndSixtySecondSkewIsApplied() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        denied(auth, token(claims().notBeforeTime(new Date(System.currentTimeMillis() + 120_000)), first));
        assertEquals("Exact-Subject", auth.authenticate(token(
            claims().notBeforeTime(new Date(System.currentTimeMillis() + 30_000)), first)).subject());
        assertEquals("Exact-Subject", auth.authenticate(token(
            claims().expirationTime(new Date(System.currentTimeMillis() - 30_000)), first)).subject());
    }

    @Test public void unsupportedAndSymmetricAlgorithmsAreRejectedWithoutNetwork() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        denied(auth, token(claims(), first, "first", JWSAlgorithm.PS256));
        SignedJWT symmetric = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims().build());
        symmetric.sign(new MACSigner(new byte[32]));
        denied(auth, symmetric.serialize());
        assertEquals(0, metadataCalls.get());
        assertEquals(0, keyCalls.get());
    }

    @Test public void missingBlankWhitespaceBearingAndNonStringSubjectsAreRejected() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        for (String subject : new String[] {null, "", " ", " Subject", "Subject ", "\tSubject", "Subject\n", "\u2003",
            "\u00a0Subject", "Subject\u00a0", "\u0085Subject", "Subject\u202f"}) {
            denied(auth, token(claims().subject(subject), first));
        }
        denied(auth, token(claims().claim("sub", 123), first));
    }

    @Test public void oversizedMetadataIsRejected() throws Exception {
        metadata = JSONObjectUtils.toJSONString(Map.of("issuer", issuer, "jwks_uri", issuer + "/certs", "padding", "x".repeat(65_536)));
        denied(provider(false), token(claims(), first));
        assertEquals(0, keyCalls.get());
    }

    @Test public void oversizedJwksIsRejected() throws Exception {
        jwks = JSONObjectUtils.toJSONString(Map.of("keys", List.of(first.toPublicJWK().toJSONObject()), "padding", "x".repeat(65_536)));
        denied(provider(true), token(claims(), first));
    }

    @Test public void metadataIssuerAndNonHttpJwksAreRejected() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        metadata = JSONObjectUtils.toJSONString(Map.of("issuer", "https://other.example", "jwks_uri", issuer + "/certs"));
        denied(auth, token(claims(), first));
        metadata = JSONObjectUtils.toJSONString(Map.of("issuer", issuer, "jwks_uri", "file:///tmp/keys"));
        denied(auth, token(claims(), first));
        assertEquals(0, keyCalls.get());
    }

    @Test public void cachedKnownKeySurvivesShortOutage() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        String token = token(claims(), first);
        auth.authenticate(token);
        status = 503;
        assertEquals("Exact-Subject", auth.authenticate(token).subject());
        assertEquals(1, metadataCalls.get());
        assertEquals(1, keyCalls.get());
    }

    @Test public void unknownKidRefreshesJwksWithoutRediscovery() throws Exception {
        NimbusAuthenticationProvider auth = provider(false);
        auth.authenticate(token(claims(), first));
        jwks = new JWKSet(List.of(first.toPublicJWK(), second.toPublicJWK())).toString();
        assertEquals("Exact-Subject", auth.authenticate(token(claims(), second)).subject());
        assertEquals(1, metadataCalls.get());
        assertEquals(2, keyCalls.get());
    }

    @Test public void failedUnknownKidRefreshRetriesOnceAndKeepsKnownKey() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        String known = token(claims(), first);
        auth.authenticate(known);
        status = 503;
        long started = System.nanoTime();
        denied(auth, token(claims(), second));
        assertTrue((System.nanoTime() - started) / 1_000_000 < 11_000);
        assertEquals(3, keyCalls.get());
        assertEquals("Exact-Subject", auth.authenticate(known).subject());
        denied(auth, token(claims(), second));
        assertEquals(3, keyCalls.get());
    }

    @Test public void transientJwksFailureIsRetriedOnce() throws Exception {
        transientKeyFailures.set(1);
        assertEquals("Exact-Subject", provider(true).authenticate(token(claims(), first)).subject());
        assertEquals(2, keyCalls.get());
    }

    @Test public void transientDiscoveryFailureIsRetriedOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        server.removeContext("/realm/.well-known/openid-configuration");
        server.createContext("/realm/.well-known/openid-configuration", exchange ->
            respond(exchange, calls.incrementAndGet() == 1 ? 503 : 200, metadata));
        assertEquals("Exact-Subject", provider(false).authenticate(token(claims(), first)).subject());
        assertEquals(2, calls.get());
    }

    @Test public void slowJwksRefreshHasBoundedReadTimeout() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        auth.authenticate(token(claims(), first));
        delayMillis = 10_000;
        long started = System.nanoTime();
        denied(auth, token(claims(), second));
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        assertTrue("elapsed=" + elapsed, elapsed >= 5_000 && elapsed < 11_000);
        assertEquals(3, keyCalls.get());
    }

    @Test public void closedProviderCannotReopenResources() throws Exception {
        NimbusAuthenticationProvider auth = provider(true);
        auth.authenticate(token(claims(), first));
        auth.close();
        auth.close();
        denied(auth, token(claims(), first));
        assertEquals(1, keyCalls.get());
    }
}
