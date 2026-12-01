package org.cubitus.server.runtime;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.sql.DataSource;
import mondrian.xmla.*;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.metadata.*;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;
import org.cubitus.server.model.ManagedCubeAccessPolicy;
import org.cubitus.server.security.CatalogRoleResolver;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ManagedRuntimeAssemblerTest {
    private static final MetadataConfiguration CONFIG = new MetadataConfiguration(MetadataMode.MANAGED,
        "jdbc:postgresql://metadata/cubitus", "cubitus", Path.of("/run/secrets/metadata-password"));

    @Test public void assemblesManagedRuntimeInDependencyOrderAndPreservesSecurityHooks() {
        List<String> events = new ArrayList<>(); AtomicInteger requestChecks = new AtomicInteger();
        FakeComponents components = new FakeComponents(events, requestChecks);
        ManagedRuntime runtime = new ManagedRuntimeAssembler(components).assemble(CONFIG);

        assertEquals(List.of("datasource", "transactions", "foundation", "registry", "roles",
            "connections", "secured-connections", "dispatcher", "cube-policy", "request-security"), events);
        assertSame(components.secured, runtime.connectionFactory());
        assertSame(components.dispatcher, runtime.commandDispatcher());
        assertSame(components.cubes, runtime.cubeAccessPolicy());
        runtime.validateRequest(mock(XmlaRequest.class, withSettings().mockMaker(MockMakers.PROXY)));
        assertEquals(1, requestChecks.get());
        runtime.close();
        assertEquals(1, components.lifecycle.closes.get());
    }

    @Test public void assemblyFailureClosesEveryConstructedOwnerAndNeverReturnsPartialRuntime() {
        FakeComponents components = new FakeComponents(new ArrayList<>(), new AtomicInteger());
        components.failureAt = "dispatcher";
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> new ManagedRuntimeAssembler(components).assemble(CONFIG));
        assertEquals("dispatcher failed", failure.getMessage());
        assertEquals(1, components.lifecycle.closes.get());
        assertEquals(IllegalStateException.class, assertThrows(IllegalStateException.class,
            () -> components.registry.acquireCurrent(UUID.randomUUID())).getClass());
    }

    private static final class FakeComponents implements ManagedRuntimeAssembler.Components {
        final List<String> events; final AtomicInteger requestChecks; final FakeLifecycle lifecycle;
        final DataSource dataSource = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        final MetadataTransactionManager transactions = mock(MetadataTransactionManager.class);
        final ManagedRuntimeAssembler.Foundation foundation = mock(ManagedRuntimeAssembler.Foundation.class);
        final ManagedSchemaRegistry registry = new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
            public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) { return Optional.empty(); }
            public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) { throw new AssertionError(); }
        });
        final CatalogRoleResolver roles = new CatalogRoleResolver((identity, databaseId, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(identity, databaseId, version, List.of("Readers"), Set.of()));
        final XmlaHandler.ConnectionFactory connections = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        final XmlaHandler.ConnectionFactory secured = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        final AsslCommandDispatcher dispatcher = mock(AsslCommandDispatcher.class);
        final ManagedCubeAccessPolicy cubes = new ManagedCubeAccessPolicy(List.of());
        String failureAt;
        FakeComponents(List<String> events, AtomicInteger requestChecks) {
            this.events = events; this.requestChecks = requestChecks; lifecycle = new FakeLifecycle();
        }
        private void event(String name) { events.add(name); if (name.equals(failureAt)) throw new IllegalStateException(name + " failed"); }
        public DataSource metadataDataSource(MetadataConfiguration config) { assertSame(CONFIG, config); event("datasource"); return dataSource; }
        public MetadataTransactionManager transactions(DataSource source) { assertSame(dataSource, source); event("transactions"); return transactions; }
        public ManagedRuntimeAssembler.Foundation foundation(DataSource source, MetadataTransactionManager tx) {
            assertSame(dataSource, source); assertSame(transactions, tx); event("foundation"); return foundation;
        }
        public ManagedRuntime.Lifecycle lifecycle(ManagedRuntimeAssembler.Foundation value) {
            assertSame(foundation, value); return lifecycle;
        }
        public ManagedSchemaRegistry registry(ManagedRuntimeAssembler.Foundation value) { event("registry"); return registry; }
        public CatalogRoleResolver roles(ManagedRuntimeAssembler.Foundation value) { event("roles"); return roles; }
        public XmlaHandler.ConnectionFactory connections(ManagedRuntimeAssembler.Foundation value,
            ManagedSchemaRegistry valueRegistry) { assertSame(registry, valueRegistry); event("connections"); return connections; }
        public XmlaHandler.ConnectionFactory secure(XmlaHandler.ConnectionFactory value, CatalogRoleResolver resolver,
            ManagedRuntimeAssembler.Foundation managed) { assertSame(connections, value); event("secured-connections"); return secured; }
        public AsslCommandDispatcher dispatcher(ManagedRuntimeAssembler.Foundation value, ManagedSchemaRegistry valueRegistry) {
            event("dispatcher"); return dispatcher;
        }
        public ManagedCubeAccessPolicy cubePolicy(ManagedSchemaRegistry value) { event("cube-policy"); return cubes; }
        public Consumer<XmlaRequest> requestSecurity(ManagedRuntimeAssembler.Foundation value,
            ManagedSchemaRegistry valueRegistry, CatalogRoleResolver resolver) {
            event("request-security"); return request -> requestChecks.incrementAndGet();
        }
        private final class FakeLifecycle implements ManagedRuntime.Lifecycle {
            final AtomicInteger closes = new AtomicInteger();
            public void migrate() { }
            public void bootstrap() { }
            public List<UUID> databaseIds() { return List.of(); }
            public long currentSecurityVersion(UUID databaseId) { return 0; }
            public void close() { closes.incrementAndGet(); }
        }
    }
}
