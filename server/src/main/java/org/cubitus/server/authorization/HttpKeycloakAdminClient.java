package org.cubitus.server.authorization;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.ParseException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/** Bounded provisioning only. Keycloak roles never grant Cubitus authority. */
public final class HttpKeycloakAdminClient implements KeycloakAdminClient {
    private static final int MAX_RESPONSE_BYTES = 65536;
    private final HttpClient client;
    private final URI base;
    private final String realm;
    private final String issuer;
    private final String adminUsername;
    private final Path adminPasswordFile;
    private final Duration timeout;

    public HttpKeycloakAdminClient(URI base, String realm, String issuer, String adminUsername,
        Path adminPasswordFile, Duration timeout) {
        if (!http(base) || base.getRawQuery() != null || base.getRawFragment() != null || base.getUserInfo() != null
            || realm == null || !realm.matches("[A-Za-z0-9._-]+") || issuer == null || issuer.isBlank()
            || !http(URI.create(issuer)) || adminUsername == null || adminUsername.isBlank()
            || timeout == null || timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid Keycloak bootstrap configuration");
        }
        this.base = URI.create(base.toString().replaceAll("/+$", "") + "/");
        this.realm = realm;
        this.issuer = issuer;
        this.adminUsername = adminUsername;
        this.adminPasswordFile = Objects.requireNonNull(adminPasswordFile);
        this.timeout = timeout;
        client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Consumes and clears the supplied password, including on failure. */
    @Override public PrincipalIdentity ensureUser(String username, char[] password) {
        Objects.requireNonNull(password);
        try {
            if (username == null || username.isBlank() || password.length == 0 || password.length > 4096) throw failed();
            Response discovery = request("GET", "realms/" + realm + "/.well-known/openid-configuration", null, null, null);
            if (discovery.status() != 200 || !issuer.equals(JSONObjectUtils.getString(JSONObjectUtils.parse(discovery.body()), "issuer"))) {
                throw failed();
            }
            String token = token();
            PrincipalIdentity existing = lookup(username, token);
            if (existing != null) return existing;
            byte[] representation = JSONObjectUtils.toJSONString(Map.of("username", username, "enabled", true,
                "credentials", List.of(Map.of("type", "password", "value", new String(password), "temporary", false))))
                .getBytes(StandardCharsets.UTF_8);
            Response created = request("POST", "admin/realms/" + realm + "/users", token, "application/json", representation);
            if (created.status() != 201 && created.status() != 409) throw failed();
            PrincipalIdentity confirmed = lookup(username, token);
            if (confirmed == null) throw failed();
            return confirmed;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (Exception failure) {
            // Neither upstream response bodies nor exception causes may escape this boundary.
            throw failed();
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private String token() throws Exception {
        char[] adminPassword = BootstrapConfiguration.readPassword(adminPasswordFile);
        try {
            byte[] form = ("grant_type=password&client_id=admin-cli&username=" + encode(adminUsername)
                + "&password=" + encode(new String(adminPassword))).getBytes(StandardCharsets.UTF_8);
            Response response = request("POST", "realms/master/protocol/openid-connect/token", null,
                "application/x-www-form-urlencoded", form);
            if (response.status() != 200) throw failed();
            String token = JSONObjectUtils.getString(JSONObjectUtils.parse(response.body()), "access_token");
            if (token == null || token.isBlank()) throw failed();
            return token;
        } finally {
            Arrays.fill(adminPassword, '\0');
        }
    }

    private PrincipalIdentity lookup(String username, String token) throws Exception {
        Response response = request("GET", "admin/realms/" + realm + "/users?username=" + encode(username) + "&exact=true",
            token, null, null);
        if (response.status() != 200) throw failed();
        List<Object> users = JSONObjectUtils.getJSONArray(JSONObjectUtils.parse("{\"users\":" + response.body() + "}"), "users");
        if (users == null || users.size() > 1) throw failed();
        if (users.isEmpty()) return null;
        if (!(users.get(0) instanceof Map<?, ?> user) || !username.equals(user.get("username"))
            || !(user.get("id") instanceof String subject) || subject.isBlank()) throw failed();
        return new PrincipalIdentity(issuer, subject);
    }

    private Response request(String method, String path, String token, String contentType, byte[] body) throws Exception {
        java.util.concurrent.CompletableFuture<HttpResponse<byte[]>> future = null;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(base.resolve(path)).timeout(timeout)
                .header("Accept", "application/json");
            if (token != null) builder.header("Authorization", "Bearer " + token);
            if (contentType != null) builder.header("Content-Type", contentType);
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
            future = client.sendAsync(builder.build(), info -> new BoundedBody());
            HttpResponse<byte[]> response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            byte[] bytes = response.body();
            try { return new Response(response.statusCode(), new String(bytes, StandardCharsets.UTF_8)); }
            finally { Arrays.fill(bytes, (byte) 0); }
        } finally {
            if (future != null && !future.isDone()) future.cancel(true);
            if (body != null) Arrays.fill(body, (byte) 0);
        }
    }

    private static boolean http(URI uri) {
        return uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null;
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static IllegalStateException failed() { return new IllegalStateException("Keycloak bootstrap unavailable"); }
    private record Response(int status, String body) {}

    /** Enforces the cap during receipt, before the JDK subscriber allocates an unbounded response. */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int received;
        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; delegate.onSubscribe(value); }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - received) {
                    subscription.cancel();
                    delegate.onError(new IOException("Keycloak response exceeds limit"));
                    return;
                }
                received += buffer.remaining();
            }
            delegate.onNext(buffers);
        }
        @Override public void onError(Throwable failure) { delegate.onError(failure); }
        @Override public void onComplete() { delegate.onComplete(); }
    }
}
