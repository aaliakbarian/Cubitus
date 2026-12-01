package org.cubitus.server.runtime;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.CompiledModel;
import org.cubitus.server.model.ManagedModel;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManagedSchemaRegistryTest {
    static final UUID DB = new UUID(0, 9301), G1 = new UUID(0, 9302), G2 = new UUID(0, 9303);

    @Test public void authoritativeAdvanceLazyRebuildsAndNeverLeasesStaleCurrent() {
        FakeAuthority authority = new FakeAuthority(state(G1, 1, "Sales", true));
        authority.rebuilt = generation(G1, 1, "Sales", new AtomicInteger());
        try (ManagedSchemaRegistry registry = new ManagedSchemaRegistry(authority)) {
            try (ManagedSchemaRegistry.GenerationLease lease = registry.acquireCurrent(DB)) {
                assertEquals(1, lease.generation().modelVersion());
            }
            assertEquals(1, authority.rebuilds.get());
            authority.current = state(G2, 2, "Sales", true);
            authority.rebuilt = generation(G2, 2, "Sales", new AtomicInteger());
            try (ManagedSchemaRegistry.GenerationLease lease = registry.acquireCurrent(DB)) {
                assertEquals(G2, lease.generation().id());
            }
            authority.current = state(G1, 1, "Sales", true);
            assertThrows(ManagedSchemaRegistry.AuthorityRegressionException.class,
                () -> registry.acquireCurrent(DB));
        }
    }

    @Test public void outOfOrderPublishCannotRegressAndLeaseRetainsOldGeneration() {
        AtomicInteger retiredOne = new AtomicInteger(), retiredTwo = new AtomicInteger();
        FakeAuthority authority = new FakeAuthority(state(G1, 1, "Sales", true));
        try (ManagedSchemaRegistry registry = new ManagedSchemaRegistry(authority)) {
            registry.publish(generation(G1, 1, "Sales", retiredOne));
            ManagedSchemaRegistry.GenerationLease old = registry.acquireCurrent(DB);
            authority.current = state(G2, 2, "Sales", true);
            registry.publish(generation(G2, 2, "Sales", retiredTwo));
            registry.publish(generation(G1, 1, "Sales", new AtomicInteger()));
            assertEquals(G2, registry.current(DB).orElseThrow().id());
            assertEquals(0, retiredOne.get());
            old.close(); old.close();
            assertEquals(1, retiredOne.get());
        }
        assertEquals(1, retiredTwo.get());
    }

    @Test public void restartRenameDeleteNonQueryableAndRebuildFailureFollowAuthority() {
        FakeAuthority authority = new FakeAuthority(state(G2, 2, "Renamed", true));
        authority.rebuilt = generation(G2, 2, "Renamed", new AtomicInteger());
        try (ManagedSchemaRegistry registry = new ManagedSchemaRegistry(authority)) {
            try (ManagedSchemaRegistry.GenerationLease lease = registry.acquireCurrent(DB)) {
                assertEquals("Renamed", lease.generation().catalogName());
            }
            authority.current = new ManagedSchemaRegistry.CurrentState(null, DB, "Renamed", 3, 0, false);
            assertThrows(ManagedSchemaRegistry.NotQueryableException.class, () -> registry.acquireCurrent(DB));
            assertTrue(registry.current(DB).isEmpty());
            authority.current = null;
            assertThrows(ManagedSchemaRegistry.UnknownDatabaseException.class, () -> registry.acquireCurrent(DB));
            authority.current = state(G2, 4, "Renamed", true);
            authority.failure = new IllegalStateException("rebuild failed");
            assertSame(authority.failure, assertThrows(IllegalStateException.class,
                () -> registry.acquireCurrent(DB)));
            assertTrue(registry.current(DB).isEmpty());
        }
    }

    static ManagedSchemaRegistry.CurrentState state(UUID id, long version, String name, boolean queryable) {
        return new ManagedSchemaRegistry.CurrentState(id, DB, name, version, 0, queryable);
    }
    static ManagedGeneration generation(UUID id, long version, String name, AtomicInteger retired) {
        ManagedDatabase database = new ManagedDatabase(DB, "Database", name, version, 1, 0, true, id);
        ManagedModel model = new ManagedModel(database, List.of(), List.of(), List.of(), List.of());
        CompiledModel compiled = new CompiledModel(DB, name, version,
            Optional.of("<!-- model_version=" + version + " --><Schema name='" + name + "'/>") ,
            Set.of("Sales"), Set.of(), Optional.empty());
        return new ManagedGeneration(id, model, List.of(), compiled, retired::incrementAndGet);
    }

    private static final class FakeAuthority implements ManagedSchemaRegistry.Authority {
        volatile ManagedSchemaRegistry.CurrentState current;
        volatile ManagedGeneration rebuilt;
        volatile RuntimeException failure;
        final AtomicInteger rebuilds = new AtomicInteger();
        FakeAuthority(ManagedSchemaRegistry.CurrentState current) { this.current = current; }
        public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) {
            assertEquals(DB, databaseId); return Optional.ofNullable(current);
        }
        public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) {
            rebuilds.incrementAndGet(); if (failure != null) throw failure; return rebuilt;
        }
    }
}
