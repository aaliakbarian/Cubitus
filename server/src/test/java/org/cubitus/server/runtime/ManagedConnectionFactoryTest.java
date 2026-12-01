package org.cubitus.server.runtime;

import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import mondrian.olap4j.MondrianOlap4jConnection;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.source.*;
import org.junit.Test;
import org.mockito.MockMakers;
import org.olap4j.OlapConnection;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ManagedConnectionFactoryTest {
    private static final UUID DB = ManagedSchemaRegistryTest.DB, SOURCE = new UUID(0, 9311), G = new UUID(0, 9312);

    @Test public void exactCurrentCatalogDecryptsOnlyForOpenAndLeaseClosesWithConnection() throws Exception {
        AtomicInteger decrypts = new AtomicInteger(), opens = new AtomicInteger(), retired = new AtomicInteger();
        char[] plaintext = "disposable-password".toCharArray();
        ManagedSchemaRegistry registry = registry(retired, true);
        MondrianOlap4jConnection actual = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        ManagedConnectionFactory factory = new ManagedConnectionFactory(registry,
            (dataSourceInfo, catalog) -> "Sales".equals(catalog) ? Optional.of(DB) : Optional.empty(),
            (databaseId, sourceId) -> credential(), cipher(plaintext, decrypts),
            (compiled, source, password, request) -> {
                opens.incrementAndGet(); assertEquals(2, compiled.modelVersion());
                assertTrue(compiled.catalogContent().orElseThrow().contains("model_version=2"));
                assertArrayEquals("disposable-password".toCharArray(), password);
                assertEquals("caller-value", request.getProperty("caller"));
                return actual;
            });
        assertEquals(0, decrypts.get());
        Properties request = new Properties(); request.setProperty("caller", "caller-value");
        try (ManagedConnectionScope.Scope scope = factory.openConnectionScope()) {
            assertTrue(scope.publicModel("Sales").isEmpty());
            OlapConnection connection = factory.getConnection("datasource", "Sales", null, request);
            assertSame(actual, connection);
            var leasedModel = scope.publicModel("Sales").orElseThrow();
            assertEquals(2, leasedModel.database().modelVersion());
            registry.publish(ManagedSchemaRegistryTest.generation(new UUID(0, 9999), 3, "Sales", new AtomicInteger()));
            assertSame("publishing N+1 must not change the N connection's model", leasedModel,
                scope.publicModel("Sales").orElseThrow());
            assertEquals(1, decrypts.get()); assertEquals(1, opens.get()); assertEquals(0, retired.get());
            assertArrayEquals(new char[plaintext.length], plaintext);
        }
        verify(actual).close();
        registry.close(); assertEquals(1, retired.get());
    }

    @Test public void oneRequestScopeClosesEveryOpenedConnectionAndGenerationLease() throws Exception {
        AtomicInteger decrypts = new AtomicInteger(), retired = new AtomicInteger(), next = new AtomicInteger();
        ManagedSchemaRegistry registry = registry(retired, true);
        MondrianOlap4jConnection first = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        MondrianOlap4jConnection second = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        List<MondrianOlap4jConnection> opened = List.of(first, second);
        ManagedConnectionFactory factory = new ManagedConnectionFactory(registry,
            (dataSourceInfo, catalog) -> Optional.of(DB),
            (databaseId, sourceId) -> credential(),
            cipher("request-secret".toCharArray(), decrypts),
            (compiled, source, password, properties) -> opened.get(next.getAndIncrement()));

        try (ManagedConnectionScope.Scope ignored = factory.openConnectionScope()) {
            assertSame(first, factory.getConnection("datasource", "Sales", null, new Properties()));
            assertSame(second, factory.getConnection("datasource", "Sales", null, new Properties()));
            assertEquals(0, retired.get());
        }

        verify(first).close();
        verify(second).close();
        assertEquals(2, decrypts.get());
        registry.close();
        assertEquals("both leases must be released before retirement", 1, retired.get());
    }

    @Test public void managedConnectionAcquisitionOutsideRequestScopeFailsBeforeDecryption() {
        AtomicInteger decrypts = new AtomicInteger();
        ManagedSchemaRegistry registry = registry(new AtomicInteger(), true);
        ManagedConnectionFactory factory = factory(registry, decrypts, "Sales");

        assertThrows(IllegalStateException.class,
            () -> factory.getConnection("datasource", "Sales", null, new Properties()));
        assertEquals(0, decrypts.get());
        registry.close();
    }

    @Test public void oldNameUnknownAndNonQueryableRejectBeforeDecryption() throws Exception {
        AtomicInteger decrypts = new AtomicInteger();
        ManagedSchemaRegistry registry = registry(new AtomicInteger(), true);
        ManagedConnectionFactory factory = factory(registry, decrypts, "Renamed");
        try (ManagedConnectionScope.Scope ignored = factory.openConnectionScope()) {
            assertThrows(ManagedConnectionFactory.UnknownCatalogException.class,
                () -> factory.getConnection("datasource", "Sales", null, new Properties()));
            assertThrows(ManagedConnectionFactory.UnknownCatalogException.class,
                () -> factory.getConnection("datasource", "__cubitus_mg_internal", null, new Properties()));
        }
        assertEquals(0, decrypts.get()); registry.close();

        ManagedSchemaRegistry unavailable = registry(new AtomicInteger(), false);
        ManagedConnectionFactory unavailableFactory = factory(unavailable, decrypts, "Renamed");
        try (ManagedConnectionScope.Scope ignored = unavailableFactory.openConnectionScope()) {
            assertThrows(ManagedSchemaRegistry.NotQueryableException.class,
                () -> unavailableFactory.getConnection("datasource", "Renamed", null, new Properties()));
        }
        assertEquals(0, decrypts.get()); unavailable.close();
    }

    @Test public void openerFailureClearsPlaintextAndReleasesLease() throws Exception {
        AtomicInteger decrypts = new AtomicInteger(), retired = new AtomicInteger();
        char[] plaintext = "temporary".toCharArray();
        ManagedSchemaRegistry registry = registry(retired, true);
        SQLException failure = new SQLException("open failed");
        ManagedConnectionFactory factory = new ManagedConnectionFactory(registry,
            (dataSourceInfo, catalog) -> Optional.of(DB), (databaseId, sourceId) -> credential(),
            cipher(plaintext, decrypts), (compiled, source, password, properties) -> { throw failure; });
        try (ManagedConnectionScope.Scope ignored = factory.openConnectionScope()) {
            assertSame(failure, assertThrows(SQLException.class,
                () -> factory.getConnection("datasource", "Sales", null, new Properties())));
        }
        assertArrayEquals(new char[plaintext.length], plaintext);
        registry.close(); assertEquals(1, retired.get());
    }

    private static ManagedConnectionFactory factory(ManagedSchemaRegistry registry, AtomicInteger decrypts, String name) {
        return new ManagedConnectionFactory(registry,
            (dataSourceInfo, catalog) -> name.equals(catalog) || "__cubitus_mg_internal".equals(catalog)
                ? Optional.of(DB) : Optional.empty(),
            (databaseId, sourceId) -> credential(), cipher("secret".toCharArray(), decrypts),
            (compiled, source, password, properties) -> mock(OlapConnection.class, withSettings().mockMaker(MockMakers.PROXY)));
    }
    private static ManagedSchemaRegistry registry(AtomicInteger retired, boolean queryable) {
        if (!queryable) return new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) {
                return Optional.of(new ManagedSchemaRegistry.CurrentState(null, DB, "Renamed", 3, 0, false));
            }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) { throw new AssertionError(); }
        });
        var database = new org.cubitus.server.metadata.ManagedDatabase(DB, "Database", "Sales", 2, 1, 5, true, G);
        var model = new org.cubitus.server.model.ManagedModel(database, List.of(source()), List.of(), List.of(), List.of());
        var compiled = new org.cubitus.server.model.CompiledModel(DB, "Sales", 2,
            Optional.of("<!-- model_version=2 --><Schema name='Sales'/>") , Set.of("Sales"),
            Set.of("__cubitus_mg_internal"), Optional.of(source()));
        ManagedGeneration generation = new ManagedGeneration(G, model, List.of(), compiled, retired::incrementAndGet);
        ManagedSchemaRegistry.CurrentState state = new ManagedSchemaRegistry.CurrentState(G, DB, "Sales", 2, 5, true);
        ManagedSchemaRegistry registry = new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) { return Optional.of(state); }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) { return generation; }
        });
        registry.publish(generation); return registry;
    }
    private static ManagedDataSource source() {
        return new ManagedDataSource(SOURCE, DB, "Warehouse", "Warehouse", "jdbc:postgresql://warehouse/sales",
            "org.postgresql.Driver", Map.of("user", "cubitus"), 1, true);
    }
    private static DataSourceCredential credential() {
        return new DataSourceCredential(DB, SOURCE, "PASSWORD", new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[]{1}, new byte[12], new byte[16]));
    }
    private static CredentialCipher cipher(char[] plaintext, AtomicInteger decrypts) {
        return new CredentialCipher() {
            public EncryptedCredential encrypt(char[] value, CredentialIdentity id) { throw new UnsupportedOperationException(); }
            public char[] decrypt(EncryptedCredential value, CredentialIdentity id) {
                decrypts.incrementAndGet(); return plaintext;
            }
        };
    }
}
