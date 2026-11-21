package org.cubitus.server.security;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import mondrian.xmla.RowsetDefinition;
import mondrian.xmla.XmlaException;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import org.junit.Test;
import org.mockito.MockMakers;
import org.olap4j.metadata.XmlaConstants.Method;
import static mondrian.xmla.RowsetDefinition.*;
import static mondrian.xmla.XmlaConstants.CLIENT_FAULT_FC;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class XmlaRequestAuthorizationTest {
    private final XmlaHandler.ConnectionFactory factory = mock(XmlaHandler.ConnectionFactory.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final XmlaRequestAuthorization policy = new XmlaRequestAuthorization(factory);

    @Test public void discoverPropertiesAndProviderTypesAreProviderLevel() {
        for (RowsetDefinition rowset : List.of(DISCOVER_PROPERTIES, DBSCHEMA_PROVIDER_TYPES)) {
            assertEquals(XmlaRequestAuthorization.Level.PROVIDER_LEVEL,
                policy.classify(request(rowset.name(), Map.of(), Map.of())).level());
        }
        verifyNoInteractions(factory);
    }

    @Test public void mdschemaPropertiesRequiresExactlyOneCatalogRestriction() {
        var requirement = policy.classify(request("MDSCHEMA_PROPERTIES",
            Map.of("CATALOG_NAME", List.of("Exact Catalog")), Map.of()));
        assertEquals(XmlaRequestAuthorization.Level.CATALOG_PREFLIGHT, requirement.level());
        assertEquals("Exact Catalog", requirement.catalog());
    }

    @Test public void catalogPropertyMustBeAbsentOrEqualRestrictionWithoutNormalization() {
        for (Map<String, String> properties : List.of(Map.<String, String>of(),
            Map.of("Catalog", " Exact Catalog "))) {
            assertEquals(" Exact Catalog ", policy.classify(request("MDSCHEMA_PROPERTIES",
                Map.of("CATALOG_NAME", List.of(" Exact Catalog ")), properties)).catalog());
        }
        protocolFault(Map.of("CATALOG_NAME", List.of("Exact Catalog")), Map.of("Catalog", "Other"));
        protocolFault(Map.of("CATALOG_NAME", List.of("Exact Catalog")), Map.of("Catalog", " Exact Catalog "));
        protocolFault(Map.of("CATALOG_NAME", List.of("Exact Catalog")), Map.of("Catalog", ""));
    }

    @Test public void missingMultipleBlankAndMalformedCatalogAreProtocolFaults() {
        protocolFault(Map.of(), Map.of());
        for (Object value : List.of(List.of(), List.of("A", "B"), List.of(""), List.of(" \t"),
            "A", 1, List.of(1), Arrays.asList((String) null))) {
            protocolFault(Map.of("CATALOG_NAME", value), Map.of());
        }
    }

    @Test public void allCurrentRowsetsAreExplicitlyClassified() {
        EnumSet<RowsetDefinition> provider = EnumSet.of(DISCOVER_PROPERTIES, DBSCHEMA_PROVIDER_TYPES);
        EnumSet<RowsetDefinition> catalog = EnumSet.of(MDSCHEMA_PROPERTIES);
        EnumSet<RowsetDefinition> conditional = EnumSet.of(DISCOVER_DATASOURCES);
        EnumSet<RowsetDefinition> connection = EnumSet.of(
            DISCOVER_SCHEMA_ROWSETS, DISCOVER_ENUMERATORS, DISCOVER_KEYWORDS, DISCOVER_LITERALS,
            DBSCHEMA_CATALOGS, DBSCHEMA_COLUMNS, DBSCHEMA_SCHEMATA, DBSCHEMA_TABLES,
            DBSCHEMA_TABLES_INFO, MDSCHEMA_ACTIONS, MDSCHEMA_CUBES, MDSCHEMA_DIMENSIONS,
            MDSCHEMA_FUNCTIONS, MDSCHEMA_HIERARCHIES, MDSCHEMA_LEVELS, MDSCHEMA_MEASURES,
            MDSCHEMA_MEMBERS, MDSCHEMA_SETS, MDSCHEMA_KPIS, MDSCHEMA_MEASUREGROUPS,
            DISCOVER_XML_METADATA, DBSCHEMA_SOURCE_TABLES, MDSCHEMA_MEASUREGROUP_DIMENSIONS);
        EnumSet<RowsetDefinition> classified = EnumSet.noneOf(RowsetDefinition.class);
        for (var group : List.of(provider, catalog, conditional, connection)) {
            for (var rowset : group) {
                assertTrue("Duplicate classification: " + rowset, classified.add(rowset));
            }
        }
        assertEquals(EnumSet.allOf(RowsetDefinition.class), classified);
        for (var rowset : connection) {
            assertEquals(rowset.name(), XmlaRequestAuthorization.Level.CONNECTION_BACKED,
                policy.classify(request(rowset.name(), Map.of(), Map.of())).level());
        }
    }

    @Test public void discoverDatasourcesRequiresNullPreconfiguredResponse() {
        XmlaRequest request = request("DISCOVER_DATASOURCES", Map.of(), Map.of());
        when(factory.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(null);
        assertEquals(XmlaRequestAuthorization.Level.CONNECTION_BACKED, policy.classify(request).level());
        when(factory.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(Map.of());
        assertThrows(AccessDeniedException.class, () -> policy.classify(request));
    }

    @Test public void unclassifiedEntryFailsClosed() {
        // A missing table entry (including a future enum value) must not default to connection-backed.
        assertThrows(AccessDeniedException.class, () -> XmlaRequestAuthorization.classifyRowset(null));
    }

    @Test public void unknownRequestTypeIsLeftToInheritedProtocolHandling() {
        assertEquals(XmlaRequestAuthorization.Level.CONNECTION_BACKED,
            policy.classify(request("FUTURE_UNKNOWN_ROWSET", Map.of(), Map.of())).level());
        verifyNoInteractions(factory);
    }

    @Test public void executeRemainsConnectionBacked() {
        XmlaRequest request = request(null, Map.of(), Map.of());
        when(request.getMethod()).thenReturn(Method.EXECUTE);
        assertEquals(XmlaRequestAuthorization.Level.CONNECTION_BACKED, policy.classify(request).level());
    }

    private void protocolFault(Map<String, Object> restrictions, Map<String, String> properties) {
        XmlaException failure = assertThrows(XmlaException.class,
            () -> policy.classify(request("MDSCHEMA_PROPERTIES", restrictions, properties)));
        assertEquals(CLIENT_FAULT_FC, failure.getFaultCode());
        assertFalse(failure.getCause() instanceof AccessDeniedException);
    }

    static XmlaRequest request(String type, Map<String, Object> restrictions, Map<String, String> properties) {
        XmlaRequest request = mock(XmlaRequest.class, withSettings().mockMaker(MockMakers.PROXY));
        when(request.getMethod()).thenReturn(Method.DISCOVER);
        when(request.getRequestType()).thenReturn(type);
        when(request.getRestrictions()).thenReturn(restrictions);
        when(request.getProperties()).thenReturn(properties);
        return request;
    }
}
