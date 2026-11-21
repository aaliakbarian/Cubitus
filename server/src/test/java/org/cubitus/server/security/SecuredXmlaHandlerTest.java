package org.cubitus.server.security;

import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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
