package org.cubitus.server.security;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.text.ParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

/** Server-selected algorithms and claims, with lazy, bounded discovery and JWK caching. */
public final class NimbusAuthenticationProvider implements AuthenticationProvider, AutoCloseable {
    private static final Pattern BOUNDARY_WHITESPACE = Pattern.compile("(?U)(^\\s|\\s$)");
    private final OidcConfiguration configuration;
    private final DefaultResourceRetriever retriever = new DefaultResourceRetriever(
        OidcConfiguration.CONNECT_TIMEOUT_MILLIS,
        OidcConfiguration.READ_TIMEOUT_MILLIS,
        OidcConfiguration.RESPONSE_SIZE_LIMIT_BYTES);
    private DefaultJWTProcessor<com.nimbusds.jose.proc.SecurityContext> processor;
    private JWKSource<com.nimbusds.jose.proc.SecurityContext> keys;
    private boolean closed;

    public NimbusAuthenticationProvider(OidcConfiguration configuration) {
        this.configuration = Objects.requireNonNull(configuration);
    }

    @Override public SecurityContext authenticate(String bearerToken) throws AuthenticationException {
        try {
            SignedJWT jwt = SignedJWT.parse(bearerToken);
            if (!configuration.jwsAlgorithms().contains(jwt.getHeader().getAlgorithm().getName())) {
                throw new IllegalArgumentException();
            }
            if (processor().process(jwt, null).getExpirationTime() == null) {
                throw new IllegalArgumentException();
            }
            // Nimbus normalises numeric subjects for interoperability; Cubitus requires a string.
            Object rawSubject = jwt.getPayload().toJSONObject().get("sub");
            if (!(rawSubject instanceof String subject) || subject.isBlank() || BOUNDARY_WHITESPACE.matcher(subject).find()) {
                throw new IllegalArgumentException();
            }
            return new SecurityContext(configuration.issuer().toString(), subject);
        } catch (ParseException | JOSEException | BadJOSEException | IOException | RuntimeException e) {
            // Never retain the library exception: it can contain token, claim or endpoint detail.
            throw new AuthenticationException("Authentication failed");
        }
    }

    private synchronized DefaultJWTProcessor<com.nimbusds.jose.proc.SecurityContext> processor()
        throws IOException, ParseException {
        if (closed) {
            throw new IllegalStateException();
        }
        if (processor == null) {
            URI uri = configuration.jwksUri();
            if (uri == null) {
                String issuer = configuration.issuer().toString();
                URL discovery = URI.create(issuer.replaceAll("/$", "")
                    + "/.well-known/openid-configuration").toURL();
                Map<String, Object> metadata = JSONObjectUtils.parse(discover(discovery).getContent());
                if (!issuer.equals(JSONObjectUtils.getString(metadata, "issuer"))) {
                    throw new IllegalArgumentException();
                }
                uri = OidcConfiguration.httpUri(JSONObjectUtils.getString(metadata, "jwks_uri"), false);
            }
            Set<JWSAlgorithm> algorithms = configuration.jwsAlgorithms().stream()
                .map(JWSAlgorithm::parse).collect(Collectors.toSet());
            DefaultJWTProcessor<com.nimbusds.jose.proc.SecurityContext> configured = new DefaultJWTProcessor<>();
            DefaultJWTClaimsVerifier<com.nimbusds.jose.proc.SecurityContext> verifier = new DefaultJWTClaimsVerifier<>(
                configuration.audience(), new JWTClaimsSet.Builder().issuer(configuration.issuer().toString()).build(),
                Set.of("exp", "sub"));
            verifier.setMaxClockSkew(OidcConfiguration.CLOCK_SKEW_SECONDS);
            configured.setJWTClaimsSetVerifier(verifier);
            keys = JWKSourceBuilder.<com.nimbusds.jose.proc.SecurityContext>create(uri.toURL(), retriever)
                .cache(OidcConfiguration.JWK_CACHE_MILLIS, OidcConfiguration.CACHE_REFRESH_TIMEOUT_MILLIS)
                .refreshAheadCache(OidcConfiguration.REFRESH_AHEAD_MILLIS, false)
                .rateLimited(OidcConfiguration.RATE_LIMIT_MILLIS)
                .retrying(true)
                .outageTolerant(false)
                .build();
            configured.setJWSKeySelector(new JWSVerificationKeySelector<>(algorithms, keys));
            processor = configured;
        }
        return processor;
    }

    private Resource discover(URL url) throws IOException {
        try {
            return retriever.retrieveResource(url);
        } catch (IOException firstAttempt) {
            return retriever.retrieveResource(url);
        }
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            if (keys instanceof Closeable resource) {
                resource.close();
            }
        }
    }
}
