package org.cubitus.server.security;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import mondrian.olap.MondrianDef;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.rolap.RolapConnection;
import mondrian.rolap.RolapSchema;
import mondrian.xmla.XmlaHandler;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockMakers;
import org.olap4j.OlapConnection;
import org.olap4j.OlapException;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class SecuredConnectionFactoryTest {
    private final SecurityContext context = new SecurityContext("https://issuer.example", "Subject-A");
    private final XmlaHandler.ConnectionFactory delegate = mock(XmlaHandler.ConnectionFactory.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final RoleResolver resolver = mock(RoleResolver.class, withSettings().mockMaker(MockMakers.PROXY));
    private final MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class,
        withSettings().mockMaker(MockMakers.SUBCLASS));
    private final RolapConnection rolap = mock(RolapConnection.class,
        withSettings().mockMaker(MockMakers.SUBCLASS));
    private final RolapSchema schema = mock(RolapSchema.class,
        withSettings().mockMaker(MockMakers.SUBCLASS));
    private final MondrianDef.Schema xml = CatalogRoleResolverTest.schema(
        CatalogRoleResolverTest.role("WidgetAccess", "Subject-A"));
    private final SecuredConnectionFactory factory = new SecuredConnectionFactory(delegate, resolver);

    @Before public void configureConnection() throws Exception {
        when(delegate.getConnection(eq("catalog"), eq("schema"), isNull(), any(Properties.class)))
            .thenReturn(connection);
        when(connection.getMondrianConnection()).thenReturn(rolap);
        when(rolap.getSchema()).thenReturn(schema);
        when(schema.getXMLSchema()).thenReturn(xml);
        when(resolver.resolve(context, xml)).thenReturn(List.of("WidgetAccess"));
    }

    @Test public void missingRequestScopeDeniesBeforeDelegate() {
        assertThrows(SecurityException.class, () -> factory.getConnection("catalog", "schema", null, new Properties()));
        verifyNoInteractions(delegate);
    }

    @Test public void nonNullClientRoleIsRejectedBeforeDelegate() {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            for (String role : List.of("WidgetAccess", "", " ")) {
                assertThrows(AccessDeniedException.class,
                    () -> factory.getConnection("catalog", "schema", role, new Properties()));
            }
        }
        verifyNoInteractions(delegate);
    }

    @Test public void jdbcUserOrPasswordPropertyIsRejectedBeforeDelegate() {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            // XmlaHandler translates SOAP credentials to user/password; reject both naming forms.
            for (String key : List.of("JdbcUser", "JdbcPassword", "user", "password")) {
                Properties properties = new Properties();
                properties.setProperty(key, "sensitive-value");
                assertThrows(AccessDeniedException.class,
                    () -> factory.getConnection("catalog", "schema", null, properties));
            }
        }
        verifyNoInteractions(delegate);
    }

    @Test public void credentialsInPropertyDefaultsAreRejectedBeforeDelegate() {
        Properties defaults = new Properties();
        defaults.setProperty("JdbcPassword", "sensitive-value");
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            assertThrows(AccessDeniedException.class,
                () -> factory.getConnection("catalog", "schema", null, new Properties(defaults)));
        }
        verifyNoInteractions(delegate);
    }

    @Test public void oneRoleIsAppliedBeforeConnectionReturns() throws Exception {
        assertSame(connection, open(factory, new Properties()));
        InOrder order = inOrder(delegate, connection, rolap, schema, resolver);
        order.verify(delegate).getConnection(eq("catalog"), eq("schema"), isNull(), any(Properties.class));
        order.verify(connection).getMondrianConnection();
        order.verify(rolap).getSchema();
        order.verify(schema).getXMLSchema();
        order.verify(resolver).resolve(context, xml);
        order.verify(connection).setRoleNames(List.of("WidgetAccess"));
        verify(connection, never()).close();
    }

    @Test public void multipleRolesArePassedTogetherInCatalogOrder() throws Exception {
        xml.roles = new MondrianDef.Role[] {
            CatalogRoleResolverTest.role("WidgetAccess", "Subject-A"),
            CatalogRoleResolverTest.role("GadgetAccess", "Subject-A")};
        assertSame(connection, open(new SecuredConnectionFactory(delegate, new CatalogRoleResolver()), new Properties()));
        verify(connection, times(1)).setRoleNames(List.of("WidgetAccess", "GadgetAccess"));
        verify(connection, never()).setRoleName(any());
        verify(connection, never()).close();
    }

    @Test public void propertiesAreCopiedIncludingDefaultsBeforeDelegation() throws Exception {
        Properties defaults = new Properties();
        defaults.setProperty("default-setting", "original-default");
        Properties incoming = new Properties(defaults);
        incoming.setProperty("setting", "original");
        assertSame(connection, open(factory, incoming));
        ArgumentCaptor<Properties> captured = ArgumentCaptor.forClass(Properties.class);
        verify(delegate).getConnection(eq("catalog"), eq("schema"), isNull(), captured.capture());
        Properties copied = captured.getValue();
        assertNotSame(incoming, copied);
        copied.setProperty("setting", "changed");
        defaults.setProperty("default-setting", "changed-default");
        assertEquals("original", incoming.getProperty("setting"));
        assertEquals("original-default", copied.getProperty("default-setting"));
    }

    @Test public void zeroRolesClosesIntermediateConnection() throws Exception {
        when(resolver.resolve(context, xml)).thenReturn(List.of());
        assertThrows(AccessDeniedException.class, () -> open(factory, new Properties()));
        verify(connection, times(1)).close();
        verify(connection, never()).setRoleNames(anyList());
    }

    @Test public void catalogDenialClosesIntermediateConnection() throws Exception {
        xml.roles = new MondrianDef.Role[0];
        assertThrows(AccessDeniedException.class, () -> open(
            new SecuredConnectionFactory(delegate, new CatalogRoleResolver()), new Properties()));
        verify(connection, times(1)).close();
        verify(connection, never()).setRoleNames(anyList());
    }

    @Test public void resolverFailureClosesIntermediateConnection() throws Exception {
        IllegalStateException failure = new IllegalStateException("resolver failed");
        when(resolver.resolve(context, xml)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> open(factory, new Properties())));
        verify(connection, times(1)).close();
    }

    @Test public void setRoleNamesFailureClosesIntermediateConnection() throws Exception {
        OlapException failure = new OlapException("role application failed");
        doThrow(failure).when(connection).setRoleNames(List.of("WidgetAccess"));
        assertSame(failure, assertThrows(OlapException.class, () -> open(factory, new Properties())));
        verify(connection, times(1)).close();
    }

    @Test public void schemaExtractionFailureClosesIntermediateConnection() throws Exception {
        OlapException failure = new OlapException("schema extraction failed");
        when(connection.getMondrianConnection()).thenThrow(failure);
        assertSame(failure, assertThrows(OlapException.class, () -> open(factory, new Properties())));
        verify(connection, times(1)).close();
        verifyNoInteractions(resolver);
    }

    @Test public void unwrapFailureClosesIntermediateConnection() throws Exception {
        OlapConnection wrapper = mock(OlapConnection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(delegate.getConnection(any(), any(), isNull(), any())).thenReturn(wrapper);
        SQLException failure = new SQLException("unwrap failed");
        when(wrapper.unwrap(MondrianOlap4jConnection.class)).thenThrow(failure);
        assertSame(failure, assertThrows(SQLException.class, () -> open(factory, new Properties())));
        verify(wrapper, times(1)).close();
        verifyNoInteractions(resolver);
    }

    @Test public void wrappedConnectionReturnsOnlyAfterUnderlyingRolesAreInstalled() throws Exception {
        OlapConnection wrapper = mock(OlapConnection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(delegate.getConnection(any(), any(), isNull(), any())).thenReturn(wrapper);
        when(wrapper.unwrap(MondrianOlap4jConnection.class)).thenReturn(connection);
        assertSame(wrapper, open(factory, new Properties()));
        verify(connection).setRoleNames(List.of("WidgetAccess"));
        verify(wrapper, never()).close();
        verify(connection, never()).close();
    }

    @Test public void wrappedConnectionFailureClosesOnlyOwnedIntermediateConnection() throws Exception {
        OlapConnection wrapper = mock(OlapConnection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(delegate.getConnection(any(), any(), isNull(), any())).thenReturn(wrapper);
        when(wrapper.unwrap(MondrianOlap4jConnection.class)).thenReturn(connection);
        doThrow(new OlapException("role application failed")).when(connection).setRoleNames(anyList());
        assertThrows(OlapException.class, () -> open(factory, new Properties()));
        verify(wrapper, times(1)).close();
        verify(connection, never()).close();
    }

    @Test public void closeFailureIsSuppressedWithoutRetryOrMaskingDenial() throws Exception {
        AccessDeniedException failure = new AccessDeniedException("denied");
        when(resolver.resolve(context, xml)).thenThrow(failure);
        SQLException closeFailure = new SQLException("close failed");
        doThrow(closeFailure).when(connection).close();
        assertSame(failure, assertThrows(AccessDeniedException.class, () -> open(factory, new Properties())));
        assertArrayEquals(new Throwable[] {closeFailure}, failure.getSuppressed());
        verify(connection, times(1)).close();
    }

    @Test public void errorAfterOpenClosesIntermediateConnection() throws Exception {
        AssertionError failure = new AssertionError("unexpected failure");
        when(resolver.resolve(context, xml)).thenThrow(failure);
        assertSame(failure, assertThrows(AssertionError.class, () -> open(factory, new Properties())));
        verify(connection, times(1)).close();
    }

    @Test public void delegateSqlFailurePropagatesWithoutLeakedConnection() throws Exception {
        SQLException failure = new SQLException("delegate failed");
        when(delegate.getConnection(any(), any(), isNull(), any())).thenThrow(failure);
        assertSame(failure, assertThrows(SQLException.class, () -> open(factory, new Properties())));
        verifyNoInteractions(connection, resolver);
    }

    @Test public void preconfiguredDatasourceResponseDelegatesUnchanged() {
        Map<String, Object> response = Map.of("DataSourceName", "configured");
        when(delegate.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(response);
        assertSame(response, factory.getPreConfiguredDiscoverDatasourcesResponse());
        when(delegate.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(null);
        assertNull(factory.getPreConfiguredDiscoverDatasourcesResponse());
        verifyNoInteractions(connection, resolver);
    }

    @Test public void managedCatalogUsesIssuerQualifiedCurrentDatabaseAuthorizationBeforeDelegate() throws Exception {
        var database = new java.util.UUID(0, 41);
        var managedResolver = new CatalogRoleResolver((identity, db, version) -> {
            assertEquals(new org.cubitus.server.authorization.PrincipalIdentity("https://issuer.example", "Subject-A"), identity);
            assertEquals(database, db); assertEquals(7, version);
            verifyNoInteractions(delegate);
            return new CatalogRoleResolver.ResolvedAuthorization(identity, db, version,
                List.of("Readers", "Auditors"), java.util.Set.of());
        });
        var managed = new SecuredConnectionFactory(delegate, managedResolver,
            (catalog, schemaName) -> new SecuredConnectionFactory.ManagedCatalog(database, 7));
        assertSame(connection, open(managed, new Properties()));
        verify(connection).setRoleNames(List.of("Readers", "Auditors"));
        verify(connection).getMondrianConnection();
    }

    @Test public void managedUnknownCatalogAndZeroRolesDenyBeforeDelegate() {
        var database = new java.util.UUID(0, 41);
        var managedResolver = new CatalogRoleResolver((identity, db, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(identity, db, version, List.of(), java.util.Set.of()));
        assertThrows(AccessDeniedException.class, () -> open(new SecuredConnectionFactory(delegate, managedResolver,
            (catalog, schemaName) -> null), new Properties()));
        assertThrows(AccessDeniedException.class, () -> open(new SecuredConnectionFactory(delegate, managedResolver,
            (catalog, schemaName) -> new SecuredConnectionFactory.ManagedCatalog(database, 7)), new Properties()));
        verifyNoInteractions(delegate);
    }

    private OlapConnection open(SecuredConnectionFactory secured, Properties properties) throws SQLException {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            return secured.getConnection("catalog", "schema", null, properties);
        }
    }
}
