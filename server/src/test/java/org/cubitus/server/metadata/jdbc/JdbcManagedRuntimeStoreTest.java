package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.util.*;
import org.cubitus.server.metadata.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.runtime.*;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class JdbcManagedRuntimeStoreTest {
    private static final UUID DB = new UUID(0, 9561), GENERATION = new UUID(0, 9562);
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final JdbcManagedDatabaseRepository databases = mock(JdbcManagedDatabaseRepository.class);
    private final ManagedModelRepository models = mock(
        ManagedModelRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ManagedSecurityRepository security = mock(
        ManagedSecurityRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final MetadataTransactionManager transactions = new MetadataTransactionManager() {
        public <T> T read(SqlWork<T> work) {
            try { return work.execute(connection); }
            catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
        }
        public <T> T write(SqlWork<T> work) { throw new AssertionError("runtime reads must not write"); }
    };

    @Test public void currentStateAndCatalogResolutionComeOnlyFromAuthoritativeDatabaseRows() throws Exception {
        ManagedDatabase database = database("Sales", 7, 3, true);
        when(databases.findById(connection, DB)).thenReturn(Optional.of(database));
        when(databases.findByName(connection, "Sales")).thenReturn(Optional.of(database));
        when(databases.findByName(connection, "OldSales")).thenReturn(Optional.empty());
        when(databases.list(connection)).thenReturn(List.of(database));
        JdbcManagedRuntimeStore store = store();

        assertEquals(List.of(DB), store.databaseIds());
        assertEquals(new ManagedSchemaRegistry.CurrentState(GENERATION, DB, "Sales", 7, 3, true),
            store.current(DB).orElseThrow());
        assertEquals(Optional.of(DB), store.resolveCatalog("Sales"));
        assertEquals(Optional.empty(), store.resolveCatalog("OldSales"));
        assertEquals(3, store.currentSecurityVersion(DB));
        verifyNoInteractions(models, security);
    }

    @Test public void rebuildLoadsOneCoherentModelAndSecuritySnapshotAndRejectsMismatch() throws Exception {
        ManagedDatabase database = database("Sales", 7, 3, true);
        ManagedModel model = new ManagedModel(database, List.of(), List.of(), List.of(), List.of());
        ManagedRole role = new ManagedRole(new UUID(0, 9563), DB, "Readers", "Readers", 0,
            List.of(), Optional.empty(), List.of(), List.of());
        CompiledModel compiled = new CompiledModel(DB, "Sales", 7,
            Optional.of("<!-- model_version=7 --><Schema name='Sales'/>") , Set.of(), Set.of(), Optional.empty());
        when(models.load(connection, DB)).thenReturn(Optional.of(model));
        when(security.load(connection, DB)).thenReturn(List.of(role));
        JdbcManagedRuntimeStore store = new JdbcManagedRuntimeStore(transactions, databases, models, security,
            (value, version, roles) -> { assertSame(model, value); assertEquals(List.of(role), roles); return compiled; });
        ManagedGeneration generation = store.rebuild(
            new ManagedSchemaRegistry.CurrentState(GENERATION, DB, "Sales", 7, 3, true));
        assertEquals(GENERATION, generation.id()); assertEquals(List.of(role), generation.roles());

        assertThrows(ManagedSchemaRegistry.AuthorityRegressionException.class, () -> store.rebuild(
            new ManagedSchemaRegistry.CurrentState(new UUID(0, 9999), DB, "Sales", 8, 3, true)));
    }

    private JdbcManagedRuntimeStore store() {
        return new JdbcManagedRuntimeStore(transactions, databases, models, security,
            (model, version, roles) -> { throw new AssertionError("unexpected compile"); });
    }
    private static ManagedDatabase database(String name, long model, long security, boolean queryable) {
        return new ManagedDatabase(DB, "Database", name, model, 1, security, queryable,
            queryable ? GENERATION : null);
    }
}
