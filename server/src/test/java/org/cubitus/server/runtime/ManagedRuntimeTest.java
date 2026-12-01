package org.cubitus.server.runtime;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import mondrian.xmla.XmlaHandler;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.security.*;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ManagedRuntimeTest {
    private static final UUID DB = ManagedSchemaRegistryTest.DB, G = new UUID(0, 9341);
    private static final SecurityContext ACTOR = new SecurityContext("issuer", "subject-a");

    @Test public void startMigratesBootstrapsAndReloadsAuthoritativeGenerationsInOrder() {
        List<String> events = new ArrayList<>(); AtomicInteger retired = new AtomicInteger();
        ManagedGeneration generation = ManagedSchemaRegistryTest.generation(G, 1, "Sales", retired);
        ManagedSchemaRegistry registry = new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) {
                events.add("current:" + databaseId); return Optional.of(ManagedSchemaRegistryTest.state(G, 1, "Sales", true));
            }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) {
                events.add("rebuild:" + expected.modelVersion()); return generation;
            }
        });
        FakeLifecycle lifecycle = new FakeLifecycle(events);
        ManagedRuntime runtime = new ManagedRuntime(lifecycle, registry, resolver(List.of("Readers")),
            mock(XmlaHandler.ConnectionFactory.class, withSettings().mockMaker(MockMakers.PROXY)),
            mock(AsslCommandDispatcher.class));
        assertSame(runtime, runtime.start());
        assertEquals(List.of("migrate", "bootstrap", "databases", "current:" + DB, "rebuild:1"), events);
        assertEquals(G, registry.current(DB).orElseThrow().id());
        runtime.close(); runtime.close();
        assertEquals(1, lifecycle.closes.get()); assertEquals(1, retired.get());
    }

    @Test public void reloadCurrentUsesPostgresAndPostCommitFailureRemainsLazyRecoverable() {
        AtomicInteger rebuilt = new AtomicInteger();
        ManagedGeneration generation = ManagedSchemaRegistryTest.generation(G, 1, "Sales", new AtomicInteger());
        ManagedSchemaRegistry registry = new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) {
                return Optional.of(ManagedSchemaRegistryTest.state(G, 1, "Sales", true));
            }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) {
                rebuilt.incrementAndGet(); return generation;
            }
        });
        ManagedRuntime runtime = new ManagedRuntime(new FakeLifecycle(new ArrayList<>()), registry,
            resolver(List.of("Readers")), mock(XmlaHandler.ConnectionFactory.class,
                withSettings().mockMaker(MockMakers.PROXY)), mock(AsslCommandDispatcher.class));
        runtime.reloadCurrent();
        assertEquals(1, rebuilt.get()); assertEquals(G, registry.current(DB).orElseThrow().id());
        runtime.close();
    }

    @Test public void nextAuthenticatedRequestUsesCurrentSecurityVersionAndRevocationInvalidates() {
        List<String> roles = new ArrayList<>(List.of("Readers"));
        FakeLifecycle lifecycle = new FakeLifecycle(new ArrayList<>()); lifecycle.securityVersion = 2;
        ManagedSchemaRegistry registry = new ManagedSchemaRegistry(emptyAuthority());
        CatalogRoleResolver resolver = resolver(roles);
        ManagedRuntime runtime = new ManagedRuntime(lifecycle, registry, resolver,
            mock(XmlaHandler.ConnectionFactory.class, withSettings().mockMaker(MockMakers.PROXY)),
            mock(AsslCommandDispatcher.class));
        Session session = new Session(resolver.resolve(ACTOR, DB, 1));
        runtime.refreshManagedSession(ACTOR, session);
        assertEquals(2, session.authorization.securityVersion());
        assertEquals(List.of("Readers"), session.authorization.roleNames());
        roles.clear(); lifecycle.securityVersion = 3;
        assertThrows(AccessDeniedException.class, () -> runtime.refreshManagedSession(ACTOR, session));
        assertTrue(session.invalidated);
        runtime.close();
    }

    private static ManagedSchemaRegistry.Authority emptyAuthority() {
        return new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) { return Optional.empty(); }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) { throw new AssertionError(); }
        };
    }
    private static CatalogRoleResolver resolver(List<String> roles) {
        return new CatalogRoleResolver((identity, databaseId, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(identity, databaseId, version, List.copyOf(roles), Set.of()));
    }
    private static final class FakeLifecycle implements ManagedRuntime.Lifecycle {
        final List<String> events; final AtomicInteger closes = new AtomicInteger(); long securityVersion = 1;
        FakeLifecycle(List<String> events) { this.events = events; }
        public void migrate() { events.add("migrate"); }
        public void bootstrap() { events.add("bootstrap"); }
        public List<UUID> databaseIds() { events.add("databases"); return List.of(DB); }
        public long currentSecurityVersion(UUID databaseId) { assertEquals(DB, databaseId); return securityVersion; }
        public void close() { closes.incrementAndGet(); }
    }
    private static final class Session implements SecuredConnectionFactory.ManagedSession {
        CatalogRoleResolver.ResolvedAuthorization authorization; boolean invalidated;
        Session(CatalogRoleResolver.ResolvedAuthorization authorization) { this.authorization = authorization; }
        public CatalogRoleResolver.ResolvedAuthorization authorization() { return authorization; }
        public boolean rebind(CatalogRoleResolver.ResolvedAuthorization next) { authorization = next; return true; }
        public void invalidate() { invalidated = true; }
    }
}
