package org.cubitus.server.authorization;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class BootstrapAdministratorServiceTest {
    private static final PrincipalIdentity ID = new PrincipalIdentity("http://issuer/realms/cubitus", "stable-id");
    private static final ServerAdministrator ADMIN = new ServerAdministrator(ID, true, Instant.EPOCH, Instant.EPOCH);

    @Test public void existingBootstrapDoesNotConsultConfigurationClientOrSecrets() {
        Store store = new Store();
        store.value = ADMIN;
        BootstrapAdministratorService service = new BootstrapAdministratorService(store,
            () -> { throw new AssertionError("configuration read after bootstrap"); },
            (username, password) -> { throw new AssertionError("Keycloak called after bootstrap"); });
        assertEquals(ADMIN, service.ensureBootstrapAdministrator());
    }

    @Test public void lazyKeycloakClientIsNotConstructedForPersistedBootstrap() {
        Store store = new Store();
        store.value = ADMIN;
        AtomicInteger clientConstructions = new AtomicInteger();
        BootstrapAdministratorService service = new BootstrapAdministratorService(store,
            () -> { throw new AssertionError("configuration read after bootstrap"); },
            () -> {
                clientConstructions.incrementAndGet();
                throw new AssertionError("Keycloak client constructed after bootstrap");
            });

        assertEquals(ADMIN, service.ensureBootstrapAdministrator());
        assertEquals(0, clientConstructions.get());
    }

    @Test public void firstBootstrapConstructsLazyKeycloakClientOnlyOnce() throws Exception {
        Path secret = Files.createTempFile("cubitus-bootstrap-lazy-", ".secret");
        try {
            Files.writeString(secret, "password");
            Store store = new Store();
            AtomicInteger clientConstructions = new AtomicInteger();
            BootstrapAdministratorService service = new BootstrapAdministratorService(store,
                () -> new BootstrapConfiguration("cubitus-admin", secret),
                () -> {
                    clientConstructions.incrementAndGet();
                    return (username, password) -> ID;
                });

            assertEquals(ID, service.ensureBootstrapAdministrator().identity());
            assertEquals(1, clientConstructions.get());
            assertEquals(ID, service.ensureBootstrapAdministrator().identity());
            assertEquals(1, clientConstructions.get());
        } finally { Files.deleteIfExists(secret); }
    }

    @Test public void firstBootstrapPersistsExactIdentityAndClearsPassword() throws Exception {
        Path secret = Files.createTempFile("cubitus-bootstrap-", ".secret");
        try {
            Files.writeString(secret, "permanent-password\n");
            Store store = new Store();
            char[][] captured = new char[1][];
            BootstrapAdministratorService service = new BootstrapAdministratorService(store,
                () -> new BootstrapConfiguration("cubitus-admin", secret), (username, password) -> {
                    assertEquals("cubitus-admin", username);
                    assertArrayEquals("permanent-password".toCharArray(), password);
                    captured[0] = password;
                    return ID;
                });
            assertEquals(ID, service.ensureBootstrapAdministrator().identity());
            assertTrue(store.value.bootstrap());
            assertArrayEquals(new char[18], captured[0]);
            Files.delete(secret);
            assertEquals(ID, service.ensureBootstrapAdministrator().identity());
        } finally { Files.deleteIfExists(secret); }
    }

    @Test public void retryAfterPersistenceFailureUsesSameSubjectAndClearsFailedAttemptPassword() throws Exception {
        Path secret = Files.createTempFile("cubitus-bootstrap-retry-", ".secret");
        try {
            Files.writeString(secret, "password");
            Store store = new Store();
            store.fail = true;
            char[][] captured = new char[2][];
            int[] calls = {0};
            BootstrapAdministratorService service = new BootstrapAdministratorService(store,
                () -> new BootstrapConfiguration("cubitus-admin", secret), (username, password) -> {
                    captured[ calls[0]++ ] = password;
                    return ID;
                });
            assertThrows(IllegalStateException.class, service::ensureBootstrapAdministrator);
            assertArrayEquals(new char[8], captured[0]);
            store.fail = false;
            assertEquals(ID, service.ensureBootstrapAdministrator().identity());
            assertEquals(2, calls[0]);
            assertArrayEquals(new char[8], captured[1]);
        } finally { Files.deleteIfExists(secret); }
    }

    @Test public void changedConfigurationCannotRegrantAndBlankIdentityIsRejected() {
        Store store = new Store();
        store.value = ADMIN;
        var service = new BootstrapAdministratorService(store,
            () -> new BootstrapConfiguration("replacement", Path.of("/missing/secret")),
            (username, password) -> new PrincipalIdentity("other", "replacement"));
        assertEquals(ID, service.ensureBootstrapAdministrator().identity());
        assertThrows(IllegalArgumentException.class, () -> new PrincipalIdentity(" ", "sub"));
        assertThrows(IllegalArgumentException.class, () -> new PrincipalIdentity("issuer", ""));
        assertNotEquals(ID, new PrincipalIdentity("http://issuer/realms/cubitus/", "stable-id"));
        assertNotEquals(ID, new PrincipalIdentity("http://issuer/realms/cubitus", "Stable-id"));
    }

    private static final class Store implements ServerAdministratorRepository {
        ServerAdministrator value;
        boolean fail;
        public Optional<ServerAdministrator> findBootstrap() { return Optional.ofNullable(value); }
        public boolean isAdministrator(PrincipalIdentity identity) { return value != null && value.identity().equals(identity); }
        public List<ServerAdministrator> list() { return value == null ? List.of() : List.of(value); }
        public ServerAdministrator insertBootstrapIfAbsent(PrincipalIdentity identity) {
            if (fail) throw new IllegalStateException("database unavailable");
            if (value == null) value = new ServerAdministrator(identity, true, Instant.EPOCH, Instant.EPOCH);
            return value;
        }
    }
}
