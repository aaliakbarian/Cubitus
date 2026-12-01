package org.cubitus.server.security;

import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import mondrian.olap.MondrianDef;
import mondrian.olap.MondrianException;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.rolap.RolapConnection;
import mondrian.rolap.RolapSchema;
import mondrian.xmla.Enumeration.ResponseMimeType;
import mondrian.xmla.XmlaException;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import mondrian.xmla.impl.DefaultXmlaResponse;
import mondrian.xmla.impl.DefaultXmlaRequest;
import org.cubitus.server.runtime.ManagedConnectionScope;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockMakers;
import org.olap4j.impl.ArrayNamedListImpl;
import org.olap4j.metadata.Catalog;
import static java.nio.charset.StandardCharsets.UTF_8;
import static mondrian.xmla.XmlaConstants.*;
import static org.cubitus.server.security.XmlaRequestAuthorizationTest.request;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class SecuredXmlaHandlerTest {
    @Test public void externalMetadataDiscoveryStillUsesInheritedConnectionPath() throws Exception {
        var external = mock(XmlaHandler.ConnectionFactory.class, withSettings().mockMaker(MockMakers.PROXY));
        when(external.getConnection(any(), any(), any(), any())).thenThrow(new SQLException("external marker"));
        var delegated = new SecuredXmlaHandler(external);
        try (var scope = RequestSecurityContext.open(identity)) {
            XmlaException failure = assertThrows(XmlaException.class, () -> delegated.process(
                request("DISCOVER_XML_METADATA", Map.of("DatabaseID", List.of("db")), Map.of("Content", "Data")), response()));
            assertTrue(failure.getCause() instanceof SQLException);
            assertEquals("external marker", failure.getCause().getMessage());
        }
        verify(external).getConnection(any(), any(), any(), any());
    }
    @Test public void managedDefinitionDiscoveryUsesOperationalAuthorizationWithoutQueryGate() {
        var db = new java.util.UUID(0, 1);
        var model = new org.cubitus.server.model.ManagedModel(
            org.cubitus.server.metadata.ManagedDatabase.create(db, "db", "Empty"),
            List.of(), List.of(), List.of(), List.of());
        var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var permissions = mock(org.cubitus.server.authorization.OperationalPermissionRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        when(permissions.permissionsFor(new org.cubitus.server.authorization.PrincipalIdentity("issuer", "Subject-A"), db))
            .thenReturn(java.util.Set.of(org.cubitus.server.authorization.OperationalPermission.READ_DEFINITION));
        var service = new org.cubitus.server.xmla.ManagedDiscoveryService(
            new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions),
            id -> "db".equals(id) ? java.util.Optional.of(
                new org.cubitus.server.xmla.ManagedDiscoveryService.Snapshot(model, List.of())) : java.util.Optional.empty());
        var gateCalls = new AtomicInteger();
        var guarded = new SecuredXmlaHandler(delegate,
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), request -> {
                gateCalls.incrementAndGet(); throw new AccessDeniedException("query gate");
            }, service);
        try (var scope = RequestSecurityContext.open(identity)) {
            guarded.process(request("DISCOVER_XML_METADATA", Map.of("DatabaseID", List.of("db")),
                Map.of("Content", "Data")), response());
            assertEquals(0, gateCalls.get());
            assertTrue(output.toString(UTF_8).contains("METADATA"));
            assertTrue(output.toString(UTF_8).contains("Empty"));
            assertThrows(XmlaException.class, () -> guarded.process(
                request("DISCOVER_PROPERTIES", Map.of(), Map.of()), response()));
            assertEquals(1, gateCalls.get());
        }
        verifyNoInteractions(delegate);
    }
    @Test public void managedMetadataRejectsMalformedRestrictionBeforeOutputOrQueryGate() {
        var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var permissions = mock(org.cubitus.server.authorization.OperationalPermissionRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var service = new org.cubitus.server.xmla.ManagedDiscoveryService(
            new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions),
            id -> { throw new AssertionError("invalid restrictions must not load metadata"); });
        var calls = new AtomicInteger();
        var guarded = new SecuredXmlaHandler(delegate,
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), request -> calls.incrementAndGet(), service);
        for (Map<String, Object> restrictions : List.<Map<String, Object>>of(Map.of(),
            Map.of("DatabaseID", List.of("a", "b")), Map.of("DatabaseID", List.of("")),
            Map.of("DatabaseID", List.of("a"), "ObjectExpansion", List.of("Unknown")))) {
            try (var scope = RequestSecurityContext.open(identity)) {
                assertThrows(XmlaException.class, () -> guarded.process(
                    request("DISCOVER_XML_METADATA", restrictions, Map.of("Content", "Data")), response()));
            }
        }
        assertEquals(0, calls.get()); assertEquals(0, output.size());
        verifyNoInteractions(administrators, permissions, delegate);
    }
    @Test public void managedMetadataRejectsClientCredentialsAndRoleSelection() {
        var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var permissions = mock(org.cubitus.server.authorization.OperationalPermissionRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var service = new org.cubitus.server.xmla.ManagedDiscoveryService(
            new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions),
            id -> { throw new AssertionError("client credentials must not load metadata"); });
        var guarded = new SecuredXmlaHandler(delegate,
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), request -> { }, service);
        for (String field : List.of("role", "user", "password")) {
            var input = request("DISCOVER_XML_METADATA", Map.of("DatabaseID", List.of("db")), Map.of("Content", "Data"));
            if (field.equals("role")) when(input.getRoleName()).thenReturn("admin");
            if (field.equals("user")) when(input.getUsername()).thenReturn("user");
            if (field.equals("password")) when(input.getPassword()).thenReturn("secret");
            try (var scope = RequestSecurityContext.open(identity)) {
                assertThrows(XmlaException.class, () -> guarded.process(input, response()));
            }
        }
        assertEquals(0, output.size()); verifyNoInteractions(administrators, permissions, delegate);
    }
    @Test public void managedDiscoverySeparatesClientTargetFaultsFromInvalidStoredModel() {
        var db = new java.util.UUID(0, 1);
        var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var permissions = mock(org.cubitus.server.authorization.OperationalPermissionRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        when(permissions.permissionsFor(new org.cubitus.server.authorization.PrincipalIdentity("issuer", "Subject-A"), db))
            .thenReturn(java.util.Set.of(org.cubitus.server.authorization.OperationalPermission.READ_DEFINITION));
        var empty = new org.cubitus.server.model.ManagedModel(org.cubitus.server.metadata.ManagedDatabase.create(db, "db", "Empty"),
            List.of(), List.of(), List.of(), List.of());
        var badCube = new org.cubitus.server.model.ManagedCube(new java.util.UUID(0, 2), db, "cube", "Cube",
            new java.util.UUID(0, 3), 0, List.of());
        var inconsistent = new org.cubitus.server.model.ManagedModel(empty.database(), List.of(), List.of(), List.of(), List.of(badCube));
        var auth = new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions);
        var goodService = new org.cubitus.server.xmla.ManagedDiscoveryService(auth, id -> "db".equals(id)
            ? java.util.Optional.of(new org.cubitus.server.xmla.ManagedDiscoveryService.Snapshot(empty, List.of())) : java.util.Optional.empty());
        var badService = new org.cubitus.server.xmla.ManagedDiscoveryService(auth, id -> java.util.Optional.of(
            new org.cubitus.server.xmla.ManagedDiscoveryService.Snapshot(inconsistent, List.of())));
        var good = new SecuredXmlaHandler(delegate, new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), ignored -> { }, goodService);
        var bad = new SecuredXmlaHandler(delegate, new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), ignored -> { }, badService);
        try (var scope = RequestSecurityContext.open(identity)) {
            for (Map<String, Object> restrictions : List.<Map<String, Object>>of(
                Map.of("DatabaseID", List.of("db"), "MeasureGroupID", List.of("orphan")),
                Map.of("DatabaseID", List.of("db"), "UnsupportedID", List.of("x")),
                Map.of("DatabaseID", List.of("missing")),
                Map.of("DatabaseID", List.of("db"), "CubeID", List.of("missing")))) {
                var fault = assertThrows(XmlaException.class, () -> good.process(
                    request("DISCOVER_XML_METADATA", restrictions, Map.of("Content", "Data")), response()));
                assertEquals(HSB_BAD_RESTRICTIONS_CODE, fault.getCode());
            }
            var internal = assertThrows(XmlaException.class, () -> bad.process(
                request("DISCOVER_XML_METADATA", Map.of("DatabaseID", List.of("db")), Map.of("Content", "Data")), response()));
            assertEquals(HSB_PROCESS_CODE, internal.getCode());
            assertEquals(0, output.size());
        }
    }
    @Test public void managedScopeClosesAroundInheritedDiscoverExecuteAndCancelFailures() throws Exception {
        ScopedFailingFactory managed = new ScopedFailingFactory();
        SecuredXmlaHandler scoped = new SecuredXmlaHandler(
            new SecuredConnectionFactory(managed, new CatalogRoleResolver()));
        List<XmlaRequest> requests = List.of(
            request("DBSCHEMA_CATALOGS", Map.of(), Map.of("Catalog", "Catalog", "Content", "Data")),
            execute("<Statement/>", "Catalog"),
            execute("<Cancel/>", "Catalog"));

        int completed = 0;
        for (XmlaRequest request : requests) {
            try (var identityScope = RequestSecurityContext.open(identity)) {
                XmlaException failure = assertThrows(XmlaException.class,
                    () -> scoped.process(request, response()));
                assertTrue(failure.getCause() instanceof SQLException);
                assertEquals("managed inherited connection marker", failure.getCause().getMessage());
            }
            completed++;
            assertEquals(completed, managed.opened.get());
            assertEquals(completed, managed.closed.get());
        }
    }

    @Test public void managedInheritedDiscoverReceivesConcreteMondrianConnectionAndClosesScope() throws Exception {
        MondrianOlap4jConnection actual = connection();
        ScopedActualFactory managed = new ScopedActualFactory(actual);
        SecuredXmlaHandler scoped = new SecuredXmlaHandler(
            new SecuredConnectionFactory(managed, new CatalogRoleResolver()));

        try (var identityScope = RequestSecurityContext.open(identity)) {
            scoped.process(request("DBSCHEMA_CATALOGS", Map.of(),
                Map.of("Catalog", "Catalog", "Content", "Data")), response());
        }

        assertSingleResponse();
        verify(actual).setRoleNames(List.of("Reader"));
        assertEquals(1, managed.opened.get());
        assertEquals(1, managed.closed.get());
    }

    @Test public void managedRequestSecurityGateRunsBeforeInheritedExecutionEvenWithoutConnectionAcquisition() {
        var called = new java.util.concurrent.atomic.AtomicInteger();
        var guarded = new SecuredXmlaHandler(delegate,
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), request -> {
                called.incrementAndGet(); assertEquals("Subject-A", RequestSecurityContext.require().subject());
                throw new AccessDeniedException("Revoked current security generation");
            });
        try (var scope = RequestSecurityContext.open(identity)) {
            var failure = assertThrows(XmlaException.class, () -> guarded.process(
                request("DISCOVER_PROPERTIES", Map.of(), Map.of()), response()));
            assertTrue(failure.getCause() instanceof AccessDeniedException);
        }
        assertEquals(1, called.get()); verifyNoInteractions(delegate);
    }

    @Test public void sameXmlaSessionIdRechecksCurrentSecurityOnEveryRequestAndRevocationWins() throws Exception {
        var revoked = new java.util.concurrent.atomic.AtomicBoolean();
        var managed = new SecuredXmlaHandler(
            new SecuredConnectionFactory(delegate, new CatalogRoleResolver()),
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of()), request -> {
                assertEquals("session-1", request.getSessionId());
                if (revoked.get()) throw new AccessDeniedException("Revoked current security generation");
            });
        XmlaRequest request = properties("2");
        when(request.getSessionId()).thenReturn("session-1");

        try (var scope = RequestSecurityContext.open(identity)) {
            managed.process(request, response());
        }
        revoked.set(true);
        try (var scope = RequestSecurityContext.open(identity)) {
            XmlaException failure = assertThrows(XmlaException.class,
                () -> managed.process(request, response()));
            assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
            assertTrue(failure.getCause() instanceof AccessDeniedException);
        }

        verify(delegate, times(1)).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
    }
    private final SecurityContext identity = new SecurityContext("issuer", "Subject-A");
    private final XmlaHandler.ConnectionFactory delegate = mock(XmlaHandler.ConnectionFactory.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final MondrianDef.Schema xml = CatalogRoleResolverTest.schema(
        CatalogRoleResolverTest.role("Reader", "Subject-A"));
    private final MondrianOlap4jConnection first = connection();
    private final MondrianOlap4jConnection second = connection();
    private final SecuredXmlaHandler handler = new SecuredXmlaHandler(
        new SecuredConnectionFactory(delegate, new CatalogRoleResolver()));
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    @Before public void configureFactory() throws Exception {
        when(delegate.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(null);
        when(delegate.getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class)))
            .thenReturn(first, second);
    }

    @Test public void providerRequestsDelegateOnceWithoutCatalogMembershipOrConnection() throws Exception {
        xml.roles = new MondrianDef.Role[0];
        for (String type : List.of("DISCOVER_PROPERTIES", "DBSCHEMA_PROVIDER_TYPES")) {
            output.reset();
            process(request(type, Map.of(), Map.of("Content", "Data")));
            assertSingleResponse();
            assertTrue(output.toString(UTF_8).contains("<row>"));
        }
        verifyNoInteractions(delegate);
    }

    @Test public void providerRequestsRequireAnAuthenticatedScope() {
        assertThrows(SecurityException.class, () -> handler.process(
            request("DISCOVER_PROPERTIES", Map.of(), Map.of()), response()));
        assertEquals(0, output.size());
    }

    @Test public void cellPropertiesAuthorizeAndCloseOneConnectionBeforeDelegating() throws Exception {
        process(properties("2"));
        verify(delegate, times(1)).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
        var order = inOrder(first);
        order.verify(first).setRoleNames(List.of("Reader"));
        order.verify(first).close();
        assertSingleResponse();
    }

    @Test public void memberPropertiesPreflightClosesBeforeInheritedConnectionOpens() throws Exception {
        process(properties("1"));
        var order = inOrder(delegate, first, second);
        order.verify(delegate).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
        order.verify(first).setRoleNames(List.of("Reader"));
        order.verify(first).close();
        order.verify(delegate).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
        order.verify(second).setRoleNames(List.of("Reader"));
        order.verify(second).getOlapCatalogs();
        assertSingleResponse();
    }

    @Test public void exactCatalogAndDatasourceAreUsedForPreflight() throws Exception {
        when(delegate.getConnection(eq("Source"), eq(" Catalog "), isNull(), any(Properties.class)))
            .thenReturn(first);
        process(request("MDSCHEMA_PROPERTIES",
            Map.of("CATALOG_NAME", List.of(" Catalog "), "PROPERTY_TYPE", List.of("2")),
            Map.of("DataSourceInfo", "Source", "Catalog", " Catalog ", "Content", "Data")));
        verify(delegate).getConnection(eq("Source"), eq(" Catalog "), isNull(), any(Properties.class));
        verify(first).close();
    }

    @Test public void zeroMembershipDeniesBothPropertyBranchesBeforeOutput() throws Exception {
        xml.roles = new MondrianDef.Role[0];
        for (String type : List.of("1", "2")) {
            XmlaException failure = assertThrows(XmlaException.class, () -> process(properties(type)));
            assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
            assertTrue(failure.getCause() instanceof AccessDeniedException);
        }
        verify(first).close();
        verify(second).close();
        assertEquals(0, output.size());
    }

    @Test public void unknownCatalogRetainsConnectionProtocolFault() throws Exception {
        when(delegate.getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class)))
            .thenThrow(new MondrianException("Unknown catalog"));
        XmlaException failure = assertThrows(XmlaException.class, () -> process(properties("2")));
        assertEquals(HSB_CONNECTION_DATA_SOURCE_CODE, failure.getCode());
        assertTrue(failure.getCause() instanceof MondrianException);
        assertEquals(0, output.size());
    }

    @Test public void invalidCatalogRestrictionsFaultBeforeAnyConnection() {
        XmlaException failure = assertThrows(XmlaException.class, () -> process(
            request("MDSCHEMA_PROPERTIES", Map.of(), Map.of())));
        assertEquals(HSB_BAD_RESTRICTIONS_CODE, failure.getCode());
        verifyNoInteractions(delegate);
        assertEquals(0, output.size());
    }

    @Test public void preflightCloseFailureRetainsConnectionProtocolFaultAndStopsDelegation() throws Exception {
        doThrow(new SQLException("Close failed")).when(first).close();
        XmlaException failure = assertThrows(XmlaException.class, () -> process(properties("2")));
        assertEquals(HSB_CONNECTION_DATA_SOURCE_CODE, failure.getCode());
        verify(first, times(1)).close();
        assertEquals(0, output.size());
    }

    @Test public void preconfiguredDatasourceResponseIsDeniedBeforeDisclosure() {
        when(delegate.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(Map.of("DataSourceName", "private"));
        XmlaException failure = assertThrows(XmlaException.class,
            () -> process(request("DISCOVER_DATASOURCES", Map.of(), Map.of("Content", "Data"))));
        assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
        assertTrue(failure.getCause() instanceof AccessDeniedException);
        assertEquals(0, output.size());
    }

    @Test public void activeDatasourcesAndCatalogDiscoveryReachSecuredFactory() throws Exception {
        xml.roles = new MondrianDef.Role[0];
        for (String type : List.of("DISCOVER_DATASOURCES", "DBSCHEMA_CATALOGS")) {
            XmlaException failure = assertThrows(XmlaException.class, () -> process(
                request(type, Map.of(), Map.of("Catalog", "Catalog", "Content", "Data"))));
            assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
            assertTrue(failure.getCause() instanceof AccessDeniedException);
        }
        verify(delegate, times(2)).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
    }

    @Test public void clientRoleAndCredentialsCannotReachPreflightDelegate() {
        XmlaRequest role = properties("2");
        when(role.getRoleName()).thenReturn("Root");
        XmlaRequest credentials = properties("2");
        when(credentials.getUsername()).thenReturn("client");
        when(credentials.getPassword()).thenReturn("secret");
        for (var request : List.of(role, credentials)) {
            XmlaException failure = assertThrows(XmlaException.class, () -> process(request));
            assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
        }
        verifyNoInteractions(delegate);
    }

    @Test public void unknownRequestTypeRetainsInheritedFailure() {
        assertThrows(IllegalArgumentException.class,
            () -> process(request("UNKNOWN_ROWSET", Map.of(), Map.of())));
        verifyNoInteractions(delegate);
    }

    @Test public void managedStatementValidatorRejectsBackingTargetBeforeInheritedExecution() throws Exception {
        var id = new java.util.UUID(0, 1);
        var compiled = new org.cubitus.server.model.CompiledModel(id, "Catalog", 1,
            java.util.Optional.of("<Schema name=\"Catalog\"/>"), java.util.Set.of("Sales"),
            java.util.Set.of("__cubitus_mg_private"), java.util.Optional.empty());
        var managed = new SecuredXmlaHandler(new SecuredConnectionFactory(delegate, new CatalogRoleResolver()),
            new org.cubitus.server.model.ManagedCubeAccessPolicy(List.of(compiled)));
        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
        var dom = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream((
            "<Execute xmlns=\"urn:schemas-microsoft-com:xml-analysis\"><Command><Statement>"
            + "SELECT {} ON 0 FROM [__cubitus_mg_private]</Statement></Command><Properties><PropertyList>"
            + "<Catalog>Catalog</Catalog></PropertyList></Properties></Execute>").getBytes(UTF_8)));
        var request = new mondrian.xmla.impl.DefaultXmlaRequest(dom.getDocumentElement(), null, null, null, null);
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(identity)) {
            XmlaException failure = assertThrows(XmlaException.class, () -> managed.process(request, response()));
            assertEquals(HSB_ACCESS_DENIED_CODE, failure.getCode());
            assertFalse(failure.getCause().getMessage().contains("__cubitus"));
        }
        verifyNoInteractions(delegate); assertEquals(0, output.size());
    }

    private MondrianOlap4jConnection connection() {
        try {
            MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class,
                withSettings().mockMaker(MockMakers.SUBCLASS));
            RolapConnection rolap = mock(RolapConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
            RolapSchema schema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
            when(connection.getMondrianConnection()).thenReturn(rolap);
            when(rolap.getSchema()).thenReturn(schema);
            when(schema.getXMLSchema()).thenReturn(xml);
            when(connection.getOlapCatalogs()).thenReturn(new ArrayNamedListImpl<Catalog>() {
                @Override public String getName(Object catalog) { return ((Catalog) catalog).getName(); }
            });
            return connection;
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private XmlaRequest properties(String type) {
        return request("MDSCHEMA_PROPERTIES",
            Map.of("CATALOG_NAME", List.of("Catalog"), "PROPERTY_TYPE", List.of(type)),
            Map.of("Content", "Data"));
    }

    private DefaultXmlaResponse response() {
        return new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP);
    }

    private static DefaultXmlaRequest execute(String command, String catalog) throws Exception {
        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var xml = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>" + command
            + "</Command><Properties><PropertyList><Catalog>" + catalog
            + "</Catalog></PropertyList></Properties></Execute>";
        var document = factory.newDocumentBuilder().parse(
            new java.io.ByteArrayInputStream(xml.getBytes(UTF_8)));
        return new DefaultXmlaRequest(document.getDocumentElement(), null, null, null, null);
    }

    private static final class ScopedFailingFactory
        implements XmlaHandler.ConnectionFactory, ManagedConnectionScope {
        private final AtomicInteger opened = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        @Override public Scope openConnectionScope() {
            opened.incrementAndGet();
            return closed::incrementAndGet;
        }

        @Override public org.olap4j.OlapConnection getConnection(String dataSourceInfo, String catalog,
            String roleName, Properties properties) throws SQLException {
            throw new SQLException("managed inherited connection marker");
        }

        @Override public Map<String, Object> getPreConfiguredDiscoverDatasourcesResponse() {
            return null;
        }
    }

    private static final class ScopedActualFactory
        implements XmlaHandler.ConnectionFactory, ManagedConnectionScope {
        private final MondrianOlap4jConnection connection;
        private final AtomicInteger opened = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        private ScopedActualFactory(MondrianOlap4jConnection connection) {
            this.connection = connection;
        }

        @Override public Scope openConnectionScope() {
            opened.incrementAndGet();
            return closed::incrementAndGet;
        }

        @Override public org.olap4j.OlapConnection getConnection(String dataSourceInfo, String catalog,
            String roleName, Properties properties) {
            return connection;
        }

        @Override public Map<String, Object> getPreConfiguredDiscoverDatasourcesResponse() {
            return null;
        }
    }

    private void process(XmlaRequest request) {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(identity)) {
            handler.process(request, response());
        }
    }

    private void assertSingleResponse() {
        String xml = output.toString(UTF_8);
        assertTrue(xml, xml.contains("<DiscoverResponse"));
        assertEquals(xml, xml.indexOf("<DiscoverResponse"), xml.lastIndexOf("<DiscoverResponse"));
        assertTrue(xml, xml.contains("</DiscoverResponse>"));
    }
}
