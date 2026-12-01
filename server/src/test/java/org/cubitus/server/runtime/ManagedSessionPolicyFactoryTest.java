package org.cubitus.server.runtime;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.security.*;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Exercises the actual cube policy and managed connection factory against successive generations. */
public class ManagedSessionPolicyFactoryTest {
    private static final UUID DB = new UUID(0, 100), SOURCE = new UUID(0, 101);
    private static final SecurityContext ACTOR = new SecurityContext("issuer", "subject");
    private final AtomicLong modelVersion = new AtomicLong(1), securityVersion = new AtomicLong(0);
    private final AtomicInteger retired = new AtomicInteger();
    private final AtomicBoolean failOpen = new AtomicBoolean();
    private final AtomicBoolean membership = new AtomicBoolean(true);
    private final AtomicBoolean authorityDown = new AtomicBoolean();
    private final IllegalStateException authorityFailure = new IllegalStateException("authority unavailable");
    private final AtomicInteger roleChecks = new AtomicInteger();
    private final List<Long> opened = new ArrayList<>();
    private final ManagedDataSource source = new ManagedDataSource(SOURCE, DB, "Warehouse", "Warehouse",
        "jdbc:postgresql://localhost/warehouse", "org.postgresql.Driver", Map.of(), 0, true);
    private final ManagedSchemaRegistry registry = new ManagedSchemaRegistry(new ManagedSchemaRegistry.Authority() {
        public Optional<ManagedSchemaRegistry.CurrentState> current(UUID id) {
            long m = modelVersion.get(), s = securityVersion.get();
            return Optional.of(new ManagedSchemaRegistry.CurrentState(new UUID(m, s + 1), DB, "Catalog", m, s, true));
        }
        public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState state) {
            var db = new ManagedDatabase(DB, "Database", "Catalog", state.modelVersion(), 0,
                state.securityVersion(), true, state.generationId());
            var model = new ManagedModel(db, List.of(source), List.of(), List.of(), List.of());
            var compiled = new CompiledModel(DB, "Catalog", state.modelVersion(), Optional.of("<Schema name='Catalog'/>"),
                Set.of(state.modelVersion() == 1 ? "Sales" : "Sales Next"), Set.of(), Optional.of(source));
            return new ManagedGeneration(state.generationId(), model, List.of(), compiled, retired::incrementAndGet);
        }
    });
    private final CatalogRoleResolver roles = new CatalogRoleResolver((identity, db, version) -> {
        roleChecks.incrementAndGet();
        return new CatalogRoleResolver.ResolvedAuthorization(identity, db, version,
            membership.get() ? List.of("Reader") : List.of(), Set.of());
    });
    private final Object sessions = sessions();
    private final ManagedCubeAccessPolicy policy = ManagedCubeAccessPolicy.managed(catalog ->
        Optional.of(select(catalog).compiledModel()));

    private Object sessions() {
        try {
            Class<?> type = Class.forName("org.cubitus.server.runtime.ManagedSessionRegistry");
            return type.getConstructor(ManagedSchemaRegistry.class, java.util.function.Function.class,
                java.util.function.ToLongFunction.class, CatalogRoleResolver.class).newInstance(registry,
                (java.util.function.Function<String, Optional<UUID>>) catalog -> "Catalog".equals(catalog) ? Optional.of(DB) : Optional.empty(),
                (java.util.function.ToLongFunction<UUID>) ignored -> {
                    if (authorityDown.get()) throw authorityFailure;
                    return securityVersion.get();
                }, roles);
        } catch (ClassNotFoundException absent) { return null; }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private Object call(String name, Class<?>[] types, Object... args) {
        try { return sessions.getClass().getMethod(name, types).invoke(sessions, args); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new AssertionError(failure.getCause());
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    private ManagedGeneration select(String catalog) {
        if (sessions != null) return (ManagedGeneration) call("select", new Class<?>[]{String.class}, catalog);
        try (var lease = registry.acquireCurrent(DB)) { return lease.generation(); }
    }
    private AutoCloseable scope(String id) {
        if (sessions == null) return () -> { };
        return (AutoCloseable) call("open", new Class<?>[]{String.class, SecurityContext.class}, id, ACTOR);
    }
    private void begin(String id) {
        if (sessions != null) call("begin", new Class<?>[]{String.class, SecurityContext.class}, id, ACTOR);
    }
    private void end(String id) {
        if (sessions != null) call("end", new Class<?>[]{String.class, SecurityContext.class}, id, ACTOR);
    }
    private ManagedConnectionFactory factory() {
        CredentialCipher cipher = new CredentialCipher() {
            public EncryptedCredential encrypt(char[] value, CredentialIdentity identity) { throw new UnsupportedOperationException(); }
            public char[] decrypt(EncryptedCredential value, CredentialIdentity identity) { return new char[]{'x'}; }
        };
        var credential = new DataSourceCredential(DB, SOURCE, "PASSWORD", new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[]{1}, new byte[12], new byte[16]));
        ManagedConnectionFactory.CatalogResolver catalogs = (info, name) -> Optional.of(DB);
        ManagedConnectionFactory.CredentialLoader loader = (db, source) -> credential;
        ManagedConnectionFactory.ConnectionOpener opener = (compiled, src, password, properties) -> {
            if (failOpen.get()) throw new java.sql.SQLException("opener failed");
            opened.add(compiled.modelVersion());
            var connection = mock(MondrianOlap4jConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
            var nativeConnection = mock(mondrian.rolap.RolapConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
            var schema = mock(mondrian.rolap.RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
            var xml = new mondrian.olap.MondrianDef.Schema(); xml.roles = new mondrian.olap.MondrianDef.Role[0];
            when(connection.getMondrianConnection()).thenReturn(nativeConnection);
            when(nativeConnection.getSchema()).thenReturn(schema); when(schema.getXMLSchema()).thenReturn(xml);
            when(connection.createStatement()).thenThrow(new java.sql.SQLException("stop after actual open"));
            return connection;
        };
        if (sessions == null) return new ManagedConnectionFactory(registry, catalogs, loader, cipher, opener);
        try {
            return ManagedConnectionFactory.class.getConstructor(ManagedSchemaRegistry.class,
                ManagedConnectionFactory.CatalogResolver.class, ManagedConnectionFactory.CredentialLoader.class,
                CredentialCipher.class, ManagedConnectionFactory.ConnectionOpener.class, sessions.getClass())
                .newInstance(registry, catalogs, loader, cipher, opener, sessions);
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    private void query(ManagedConnectionFactory factory, String id, String cube) throws Exception {
        try (AutoCloseable session = scope(id); ManagedConnectionScope.Scope connections = factory.openConnectionScope()) {
            policy.validateStatement("Catalog", "SELECT FROM [" + cube + "]");
            factory.getConnection(null, "Catalog", null, new Properties());
            assertEquals(opened.get(opened.size() - 1).longValue(), connections.publicModel("Catalog").orElseThrow().database().modelVersion());
        }
    }
    @Test public void existingSessionUsesNForPolicyAndFactoryWhileNewSessionUsesNPlusOne() throws Exception {
        var factory = factory(); begin("old"); query(factory, "old", "Sales");
        modelVersion.set(2); begin("new"); query(factory, "new", "Sales Next");
        query(factory, "old", "Sales");
        assertEquals(List.of(1L, 2L, 1L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void xmlaHandlerUsesSamePinnedGenerationForPolicyAndSecuredFactory() throws Exception {
        SecuredXmlaHandler handler = handler();
        begin("old"); execute(handler, "old", "Sales");
        modelVersion.set(2); begin("new"); execute(handler, "new", "Sales Next");
        execute(handler, "old", "Sales");
        assertEquals(List.of(1L, 1L, 2L, 2L, 1L, 1L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    private SecuredXmlaHandler handler() throws Exception {
        var factory = factory();
        var secured = new SecuredConnectionFactory(factory, roles, (info, catalog) -> {
            var generation = select(catalog);
            return new SecuredConnectionFactory.ManagedCatalog(DB, generation.securityVersion());
        });
        java.util.function.Consumer<mondrian.xmla.XmlaRequest> security = request -> select(request.getProperties().get("Catalog"));
        SecuredXmlaHandler handler;
        if (sessions == null) handler = new SecuredXmlaHandler(secured, policy, security);
        else handler = SecuredXmlaHandler.class.getConstructor(mondrian.xmla.XmlaHandler.ConnectionFactory.class,
            ManagedCubeAccessPolicy.class, java.util.function.Consumer.class,
            org.cubitus.server.xmla.ManagedDiscoveryService.class, java.util.function.Function.class, sessions.getClass())
            .newInstance(secured, policy, security, null, null, sessions);
        return handler;
    }
    @Test public void unknownCatalogUsesConnectionFaultWithoutOpeningSource() throws Exception {
        var handler = handler(); begin("old");
        var request = mock(mondrian.xmla.XmlaRequest.class, withSettings().mockMaker(MockMakers.PROXY));
        when(request.getSessionId()).thenReturn("old");
        when(request.getMethod()).thenReturn(org.olap4j.metadata.XmlaConstants.Method.DISCOVER);
        when(request.getRequestType()).thenReturn("MDSCHEMA_PROPERTIES");
        when(request.getProperties()).thenReturn(Map.of("Catalog", "Missing"));
        when(request.getRestrictions()).thenReturn(Map.of("CATALOG_NAME", List.of("Missing")));
        var response = new mondrian.xmla.impl.DefaultXmlaResponse(new java.io.ByteArrayOutputStream(), "UTF-8",
            mondrian.xmla.Enumeration.ResponseMimeType.SOAP);
        try (var identity = RequestSecurityContext.open(ACTOR)) {
            var failure = assertThrows(mondrian.xmla.XmlaException.class, () -> handler.process(request, response));
            assertEquals(mondrian.xmla.XmlaConstants.HSB_CONNECTION_DATA_SOURCE_CODE, failure.getCode());
        }
        assertTrue(opened.isEmpty());
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void providerRowsetIgnoresKnownCatalogWithoutMembership() throws Exception { provider("Catalog"); }
    @Test public void providerRowsetIgnoresUnknownCatalogWithoutMembership() throws Exception { provider("Missing"); }
    private void provider(String catalog) throws Exception {
        var handler = handler(); begin("old"); membership.set(false);
        var parser = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance(); parser.setNamespaceAware(true);
        String xml = "<Discover xmlns='urn:schemas-microsoft-com:xml-analysis'><RequestType>DISCOVER_PROPERTIES</RequestType>"
            + "<Restrictions><RestrictionList/></Restrictions><Properties><PropertyList><Content>Data</Content><Catalog>"
            + catalog + "</Catalog></PropertyList></Properties></Discover>";
        var element = parser.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(
            xml.getBytes(java.nio.charset.StandardCharsets.UTF_8))).getDocumentElement();
        var request = new mondrian.xmla.impl.DefaultXmlaRequest(element, null, null, null, "old");
        var out = new java.io.ByteArrayOutputStream();
        var response = new mondrian.xmla.impl.DefaultXmlaResponse(out, "UTF-8", mondrian.xmla.Enumeration.ResponseMimeType.SOAP);
        try (var identity = RequestSecurityContext.open(ACTOR)) { handler.process(request, response); }
        assertTrue(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains("<row>"));
        assertEquals(0, roleChecks.get()); assertTrue(opened.isEmpty());
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void malformedPreflightRestrictionsFaultBeforeCatalogResolution() throws Exception {
        var handler = handler(); begin("old");
        var request = mock(mondrian.xmla.XmlaRequest.class, withSettings().mockMaker(MockMakers.PROXY));
        when(request.getSessionId()).thenReturn("old");
        when(request.getMethod()).thenReturn(org.olap4j.metadata.XmlaConstants.Method.DISCOVER);
        when(request.getRequestType()).thenReturn("MDSCHEMA_PROPERTIES");
        when(request.getProperties()).thenReturn(Map.of("Catalog", "Missing"));
        var response = new mondrian.xmla.impl.DefaultXmlaResponse(new java.io.ByteArrayOutputStream(), "UTF-8",
            mondrian.xmla.Enumeration.ResponseMimeType.SOAP);
        for (Map<String, Object> restrictions : List.<Map<String, Object>>of(Map.of(),
            Map.of("CATALOG_NAME", List.of("Other")))) {
            when(request.getRestrictions()).thenReturn(restrictions);
            try (var identity = RequestSecurityContext.open(ACTOR)) {
                var failure = assertThrows(mondrian.xmla.XmlaException.class, () -> handler.process(request, response));
                assertEquals(mondrian.xmla.XmlaConstants.HSB_BAD_RESTRICTIONS_CODE, failure.getCode());
            }
        }
        assertTrue(opened.isEmpty());
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    private void execute(SecuredXmlaHandler handler, String id, String cube) throws Exception {
        var parser = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance(); parser.setNamespaceAware(true);
        String xml = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command><Statement>SELECT FROM ["
            + cube + "]</Statement></Command><Properties><PropertyList><Catalog>Catalog</Catalog>"
            + "</PropertyList></Properties></Execute>";
        var element = parser.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(
            xml.getBytes(java.nio.charset.StandardCharsets.UTF_8))).getDocumentElement();
        var request = new mondrian.xmla.impl.DefaultXmlaRequest(element, null, null, null, id);
        var response = new mondrian.xmla.impl.DefaultXmlaResponse(new java.io.ByteArrayOutputStream(), "UTF-8",
            mondrian.xmla.Enumeration.ResponseMimeType.SOAP);
        try (var identity = RequestSecurityContext.open(ACTOR)) {
            assertThrows(Exception.class, () -> handler.process(request, response));
        }
    }
    @Test public void changedSecurityVersionRejectsNextSessionRequestBeforeFactoryOpens() throws Exception {
        var factory = factory(); begin("old"); query(factory, "old", "Sales");
        securityVersion.set(1);
        assertThrows(AccessDeniedException.class, () -> query(factory, "old", "Sales"));
        assertEquals(List.of(1L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void everyRequestRechecksCurrentMembershipEvenWhenVersionIsUnchanged() throws Exception {
        var factory = factory(); begin("old"); query(factory, "old", "Sales"); query(factory, "old", "Sales");
        assertEquals(2, roleChecks.get()); membership.set(false);
        assertThrows(AccessDeniedException.class, () -> query(factory, "old", "Sales"));
        assertEquals(List.of(1L, 1L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void sessionlessRequestsUseCurrentGeneration() throws Exception {
        var factory = factory(); query(factory, null, "Sales");
        modelVersion.set(2); query(factory, null, "Sales Next");
        assertEquals(List.of(1L, 2L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void authorityFailurePropagatesAndInvalidatesPinnedSession() throws Exception {
        var factory = factory(); begin("old"); query(factory, "old", "Sales"); authorityDown.set(true);
        assertSame(authorityFailure, assertThrows(IllegalStateException.class, () -> query(factory, "old", "Sales")));
        assertThrows(AccessDeniedException.class, () -> scope("old"));
        assertEquals(List.of(1L), opened);
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void concurrentEndDefersRetirementUntilInflightConnectionScopeCloses() throws Exception {
        var factory = factory(); begin("old");
        AutoCloseable session = scope("old"); var connectionScope = factory.openConnectionScope();
        policy.validateStatement("Catalog", "SELECT FROM [Sales]");
        factory.getConnection(null, "Catalog", null, new Properties());
        modelVersion.set(2);
        try (var next = registry.acquireCurrent(DB)) { assertEquals(2, next.generation().modelVersion()); }
        var ending = new Thread(() -> end("old")); ending.start(); ending.join();
        assertEquals(0, retired.get());
        connectionScope.close(); session.close();
        assertEquals(1, retired.get());
        assertThrows(AccessDeniedException.class, () -> scope("old"));
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void failedFirstConnectionInvalidatesSessionAndReleasesUnusablePin() throws Exception {
        var factory = factory(); begin("old"); failOpen.set(true);
        assertThrows(java.sql.SQLException.class, () -> query(factory, "old", "Sales"));
        assertThrows(AccessDeniedException.class, () -> scope("old"));
        modelVersion.set(2);
        try (var next = registry.acquireCurrent(DB)) { assertEquals(2, next.generation().modelVersion()); }
        assertEquals(1, retired.get());
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
    }
    @Test public void shutdownDefersRetirementUntilInflightRequestCompletes() throws Exception {
        var factory = factory(); begin("old");
        AutoCloseable session = scope("old"); var connectionScope = factory.openConnectionScope();
        policy.validateStatement("Catalog", "SELECT FROM [Sales]");
        factory.getConnection(null, "Catalog", null, new Properties());
        if (sessions != null) ((AutoCloseable) sessions).close();
        registry.close(); assertEquals(0, retired.get());
        connectionScope.close(); session.close(); assertEquals(1, retired.get());
        if (sessions != null) ((AutoCloseable) sessions).close(); registry.close();
        assertEquals(1, retired.get());
    }
}
