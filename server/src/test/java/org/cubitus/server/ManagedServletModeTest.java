package org.cubitus.server;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.servlet.ServletConfig;
import mondrian.xmla.XmlaHandler;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.metadata.*;
import org.cubitus.server.runtime.ManagedRuntime;
import org.cubitus.server.runtime.ManagedRuntimeAssembler;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ManagedServletModeTest {
    @Test public void managedModeStartsWithoutDatasourcesXmlAndRoutesDdlToManagedRuntime() throws Exception {
        AtomicInteger datasourceReads = new AtomicInteger();
        DatasourceConfigResolver resolver = new DatasourceConfigResolver(() -> {
            datasourceReads.incrementAndGet(); return null;
        }, () -> null, Path.of("unused.xml"), path -> false);
        ManagedRuntime runtime = mock(ManagedRuntime.class);
        XmlaHandler.ConnectionFactory managedFactory = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        AsslCommandDispatcher dispatcher = mock(AsslCommandDispatcher.class);
        when(runtime.start()).thenReturn(runtime);
        when(runtime.connectionFactory()).thenReturn(managedFactory);
        when(runtime.commandDispatcher()).thenReturn(dispatcher);
        ModeServlet servlet = new ModeServlet(resolver, managed(), runtime);

        assertSame(managedFactory, servlet.factory(config()));
        assertSame(dispatcher, servlet.dispatcher());
        assertTrue(servlet.isConfigured());
        assertEquals(0, datasourceReads.get());
        verify(runtime).start();
        servlet.destroy();
        verify(runtime).close();
    }

    @Test public void externalModePreservesConfiguredAndDegradedPathsAndNeverStartsManagedRuntime() throws Exception {
        ManagedRuntime runtime = mock(ManagedRuntime.class);
        XmlaHandler.ConnectionFactory external = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        ModeServlet configured = new ModeServlet(new DatasourceConfigResolver(() -> "datasources.xml", () -> null,
            Path.of("unused.xml"), path -> true), external(), runtime);
        configured.externalFactory = external;
        assertNotSame(external, configured.factory(config()));
        assertTrue(configured.isConfigured());
        verifyNoInteractions(runtime);

        ModeServlet degraded = new ModeServlet(new DatasourceConfigResolver(() -> null, () -> null,
            Path.of("missing.xml"), path -> false), external(), runtime);
        assertNotNull(degraded.factory(config()));
        assertFalse(degraded.isConfigured());
        verifyNoInteractions(runtime);
    }

    @Test public void managedStartupFailureLeavesXmlaUnconfiguredAndClosesPartialRuntime() throws Exception {
        ManagedRuntime runtime = mock(ManagedRuntime.class);
        when(runtime.start()).thenThrow(new IllegalStateException("metadata unavailable"));
        ModeServlet servlet = new ModeServlet(new DatasourceConfigResolver(() -> null, () -> null,
            Path.of("unused.xml"), path -> false), managed(), runtime);
        assertThrows(Exception.class, () -> servlet.factory(config()));
        assertFalse(servlet.isConfigured());
        verify(runtime).close();
    }

    @Test public void baseManagedRuntimeConstructionDelegatesToProductionAssemblerSeam() throws Exception {
        ManagedRuntime runtime = mock(ManagedRuntime.class);
        XmlaHandler.ConnectionFactory factory = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        ManagedRuntimeAssembler assembler = mock(ManagedRuntimeAssembler.class);
        MetadataConfiguration metadata = managed();
        when(assembler.assemble(metadata)).thenReturn(runtime);
        when(runtime.start()).thenReturn(runtime);
        when(runtime.connectionFactory()).thenReturn(factory);
        AssembledServlet servlet = new AssembledServlet(metadata, assembler);
        ServletConfig config = config();
        assertSame(factory, servlet.factory(config));
        verify(assembler).assemble(metadata);
        verify(runtime).start();
        servlet.destroy();
        verify(runtime).close();
    }

    private static MetadataConfiguration managed() {
        return new MetadataConfiguration(MetadataMode.MANAGED, "jdbc:postgresql://metadata/cubitus", "cubitus",
            Path.of("/run/secrets/metadata-password"));
    }
    private static MetadataConfiguration external() {
        return new MetadataConfiguration(MetadataMode.EXTERNAL, null, null, null);
    }
    private static ServletConfig config() {
        ServletConfig config = mock(ServletConfig.class, withSettings().mockMaker(MockMakers.PROXY));
        when(config.getInitParameterNames()).thenReturn(Collections.emptyEnumeration()); return config;
    }
    private static final class ModeServlet extends GuardedMondrianXmlaServlet {
        final MetadataConfiguration metadata; final ManagedRuntime runtime;
        XmlaHandler.ConnectionFactory externalFactory;
        ModeServlet(DatasourceConfigResolver resolver, MetadataConfiguration metadata, ManagedRuntime runtime) {
            super(resolver); this.metadata = metadata; this.runtime = runtime;
        }
        @Override protected MetadataConfiguration metadataConfiguration() { return metadata; }
        @Override protected ManagedRuntime createManagedRuntime(ServletConfig config) { return runtime; }
        @Override protected XmlaHandler.ConnectionFactory createConfiguredConnectionFactory(ServletConfig config) {
            return externalFactory;
        }
        XmlaHandler.ConnectionFactory factory(ServletConfig config) throws Exception { return createConnectionFactory(config); }
        AsslCommandDispatcher dispatcher() { return createAsslCommandDispatcher(); }
    }
    private static final class AssembledServlet extends GuardedMondrianXmlaServlet {
        private final MetadataConfiguration metadata; private final ManagedRuntimeAssembler assembler;
        AssembledServlet(MetadataConfiguration metadata, ManagedRuntimeAssembler assembler) {
            this.metadata = metadata; this.assembler = assembler;
        }
        @Override protected MetadataConfiguration metadataConfiguration() { return metadata; }
        @Override protected ManagedRuntimeAssembler createManagedRuntimeAssembler() { return assembler; }
        XmlaHandler.ConnectionFactory factory(ServletConfig config) throws Exception { return createConnectionFactory(config); }
    }
}
