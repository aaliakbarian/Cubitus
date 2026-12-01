package org.cubitus.server.authorization;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class HttpKeycloakAdminClientTest {
    private HttpServer server;
    private URI base;
    private Path adminSecret;
    private final List<String> requests = new ArrayList<>();
    private String users = "[{\"id\":\"durable-subject\",\"username\":\"cubitus-admin\"}]";
    private int createStatus = 201;
    private String token = "{\"access_token\":\"private-token\"}";
    private int lookupStatus = 200;
    private String discoveredIssuer;

    @Before public void start() throws Exception {
        adminSecret = Files.createTempFile("cubitus-keycloak-admin-", ".secret");
        Files.writeString(adminSecret, "temporary-secret\n");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        discoveredIssuer = base + "/realms/cubitus";
        server.createContext("/", this::handle);
        server.start();
    }

    @After public void stop() throws Exception {
        server.stop(0);
        Files.deleteIfExists(adminSecret);
    }

    private HttpKeycloakAdminClient client() {
        return new HttpKeycloakAdminClient(base, "cubitus", base + "/realms/cubitus",
            "temporary-admin", adminSecret, Duration.ofSeconds(2));
    }

    @Test public void existingUsernameBindsStableSubjectWithoutMutatingPassword() throws Exception {
        PrincipalIdentity identity = client().ensureUser("cubitus-admin", "permanent-secret".toCharArray());
        assertEquals(new PrincipalIdentity(base + "/realms/cubitus", "durable-subject"), identity);
        assertTrue(requests.contains("GET /admin/realms/cubitus/users?username=cubitus-admin&exact=true"));
        assertTrue(requests.stream().noneMatch(request -> request.startsWith("POST /admin/")));
    }

    @Test public void createsThenFetchesStableIdAndDuplicateRetryFetchesSameUser() {
        for (int status : new int[] {201, 409}) {
            users = "[]";
            createStatus = status;
            assertEquals("durable-subject", client().ensureUser("cubitus-admin", "permanent-secret".toCharArray()).subject());
        }
    }

    @Test public void rejectsWrongRealmBeforeSendingProvisioningCredentials() {
        discoveredIssuer = base + "/realms/other";
        assertThrows(IllegalStateException.class, () -> client().ensureUser("cubitus-admin", "password".toCharArray()));
        assertEquals(List.of("GET /realms/cubitus/.well-known/openid-configuration"), requests);
    }

    @Test public void rejectsMalformedAmbiguousOrInexactUserResponses() {
        for (String invalid : List.of("not-json", "{}", "[{\"username\":\"cubitus-admin\"}]",
            "[{\"id\":\"one\",\"username\":\"other\"}]", "[{\"id\":\"one\",\"username\":\"cubitus-admin\"},{\"id\":\"two\",\"username\":\"cubitus-admin\"}]")) {
            users = invalid;
            assertThrows(IllegalStateException.class, () -> client().ensureUser("cubitus-admin", "password".toCharArray()));
        }
    }

    @Test public void failuresNeverExposeBodyTokenPasswordOrSecretPath() {
        lookupStatus = 503;
        users = "private-token temporary-secret permanent-secret";
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> client().ensureUser("cubitus-admin", "permanent-secret".toCharArray()));
        assertRedacted(failure);
        lookupStatus = 200;
        token = "{\"error\":\"temporary-secret\"}";
        assertRedacted(assertThrows(IllegalStateException.class,
            () -> client().ensureUser("cubitus-admin", "permanent-secret".toCharArray())));
    }

    @Test public void unavailableServerAndMissingSecretFailCoarsely() throws Exception {
        Files.delete(adminSecret);
        assertRedacted(assertThrows(IllegalStateException.class,
            () -> client().ensureUser("cubitus-admin", "permanent-secret".toCharArray())));
        server.stop(0);
        assertRedacted(assertThrows(IllegalStateException.class,
            () -> client().ensureUser("cubitus-admin", "permanent-secret".toCharArray())));
    }

    @Test public void oversizedResponseAndRedirectAreRejected() {
        users = " ".repeat(70_000);
        assertThrows(IllegalStateException.class, () -> client().ensureUser("cubitus-admin", "password".toCharArray()));
        lookupStatus = 302;
        assertThrows(IllegalStateException.class, () -> client().ensureUser("cubitus-admin", "password".toCharArray()));
    }

    private void assertRedacted(Throwable failure) {
        assertNull(failure.getCause());
        for (String secret : List.of("temporary-secret", "permanent-secret", "private-token", adminSecret.toString())) {
            assertFalse(failure.toString(), failure.toString().contains(secret));
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().toString();
        requests.add(exchange.getRequestMethod() + " " + path);
        if (path.equals("/realms/cubitus/.well-known/openid-configuration")) {
            reply(exchange, 200, "{\"issuer\":\"" + discoveredIssuer + "\"}");
        } else if (path.equals("/realms/master/protocol/openid-connect/token")) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(body.contains("username=temporary-admin"));
            assertTrue(body.contains("password=temporary-secret"));
            assertTrue(body.contains("client_id=admin-cli"));
            reply(exchange, 200, token);
        } else if (path.startsWith("/admin/realms/cubitus/users")) {
            assertEquals("Bearer private-token", exchange.getRequestHeaders().getFirst("Authorization"));
            if (exchange.getRequestMethod().equals("POST")) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(body.contains("permanent-secret"));
                assertTrue(body.contains("\"temporary\":false"));
                users = "[{\"id\":\"durable-subject\",\"username\":\"cubitus-admin\"}]";
                reply(exchange, createStatus, "");
            } else reply(exchange, lookupStatus, users);
        } else reply(exchange, 404, "not found");
    }

    private void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
