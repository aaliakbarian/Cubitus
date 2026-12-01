package org.cubitus.server.security;

import java.io.ByteArrayOutputStream;
import java.util.*;
import mondrian.xmla.Enumeration.ResponseMimeType;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.impl.DefaultXmlaResponse;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.*;
import org.cubitus.server.runtime.ManagedConnectionScope;
import org.junit.Test;
import org.mockito.MockMakers;
import org.olap4j.OlapConnection;
import org.olap4j.impl.ArrayNamedListImpl;
import org.olap4j.metadata.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.cubitus.server.security.XmlaRequestAuthorizationTest.request;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class ManagedPublicRowsetsTest {
    private static <T> ArrayNamedListImpl<T> names() {
        return new ArrayNamedListImpl<>() { @Override public String getName(Object value) {
            if (value instanceof Catalog catalog) return catalog.getName();
            if (value instanceof Schema schema) return schema.getName();
            return ((MetadataElement) value).getName();
        } };
    }
    @Test public void publicCubeMeasureAndGroupRowsExcludeBackingIdentifiers() throws Exception {
        UUID db = new UUID(0, 1), cubeId = new UUID(0, 2), groupId = new UUID(0, 3),
            source = new UUID(0, 4), view = new UUID(0, 5), table = new UUID(0, 6);
        var measure = new ManagedMeasure(new UUID(0, 7), groupId, "amount", "Amount", table, "amount", "sum", "Numeric", null);
        var group = new ManagedMeasureGroup(groupId, cubeId, "orders", "Orders", source, view, table, "id", 0,
            List.of(measure), List.of());
        var model = new ManagedModel(ManagedDatabase.create(db, "db", "Catalog"), List.of(), List.of(), List.of(),
            List.of(new ManagedCube(cubeId, db, "sales", "Sales", view, 0, List.of(group))));
        // The authoritative store has already advanced, while the XMLA connection is still on N.
        var nextGroup = new ManagedMeasureGroup(groupId, cubeId, "orders", "NewOrders", source, view, table, "id", 0,
            List.of(measure), List.of());
        var nextModel = new ManagedModel(model.database(), List.of(), List.of(), List.of(),
            List.of(new ManagedCube(cubeId, db, "sales", "Sales", view, 0, List.of(nextGroup))));
        var compiled = new CompiledModel(db, "Catalog", 1, Optional.of("<Schema name='Catalog'/>") ,
            Set.of("Sales"), Set.of("__cubitus_mg_private"), Optional.empty());
        var catalog = mock(Catalog.class, withSettings().mockMaker(MockMakers.PROXY));
        var schema = mock(Schema.class, withSettings().mockMaker(MockMakers.PROXY));
        var publicCube = mock(Cube.class, withSettings().mockMaker(MockMakers.PROXY));
        var backing = mock(Cube.class, withSettings().mockMaker(MockMakers.PROXY));
        var publicMeasure = mock(Measure.class, withSettings().mockMaker(MockMakers.PROXY));
        var privateMeasure = mock(Measure.class, withSettings().mockMaker(MockMakers.PROXY));
        when(catalog.getName()).thenReturn("Catalog"); when(schema.getName()).thenReturn("Catalog");
        when(schema.getSharedDimensions()).thenReturn(ManagedPublicRowsetsTest.<Dimension>names());
        when(publicCube.getName()).thenReturn("Sales"); when(publicCube.getCaption()).thenReturn("Sales");
        when(backing.getName()).thenReturn("__cubitus_mg_private"); when(backing.getCaption()).thenReturn("Private");
        when(publicCube.getSchema()).thenReturn(schema); when(backing.getSchema()).thenReturn(schema);
        when(publicMeasure.getName()).thenReturn("Amount"); when(publicMeasure.getCaption()).thenReturn("Amount");
        when(publicMeasure.getUniqueName()).thenReturn("[Measures].[Amount]");
        when(privateMeasure.getName()).thenReturn("Amount"); when(privateMeasure.getCaption()).thenReturn("Amount");
        when(privateMeasure.getUniqueName()).thenReturn("[Measures].[Amount]");
        var publicMeasures = ManagedPublicRowsetsTest.<Measure>names(); publicMeasures.add(publicMeasure);
        var privateMeasures = ManagedPublicRowsetsTest.<Measure>names(); privateMeasures.add(privateMeasure);
        when(publicCube.getMeasures()).thenReturn(publicMeasures); when(backing.getMeasures()).thenReturn(privateMeasures);
        when(publicCube.getDimensions()).thenReturn(ManagedPublicRowsetsTest.<Dimension>names());
        when(backing.getDimensions()).thenReturn(ManagedPublicRowsetsTest.<Dimension>names());
        var cubeList = ManagedPublicRowsetsTest.<Cube>names(); cubeList.add(publicCube); cubeList.add(backing);
        when(schema.getCubes()).thenReturn(cubeList);
        var schemaList = ManagedPublicRowsetsTest.<Schema>names(); schemaList.add(schema); when(catalog.getSchemas()).thenReturn(schemaList);
        var catalogs = ManagedPublicRowsetsTest.<Catalog>names(); catalogs.add(catalog);
        var connection = mock(OlapConnection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(connection.getOlapCatalogs()).thenReturn(catalogs);
        var factory = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY).extraInterfaces(ManagedConnectionScope.class));
        when(factory.getConnection(any(), any(), any(), any())).thenReturn(connection);
        var connectionScope = mock(ManagedConnectionScope.Scope.class, withSettings().mockMaker(MockMakers.PROXY));
        when(((ManagedConnectionScope) factory).openConnectionScope()).thenReturn(connectionScope);
        when(connectionScope.publicModel("Catalog")).thenReturn(Optional.of(model));
        var handler = new SecuredXmlaHandler(factory, new ManagedCubeAccessPolicy(List.of(compiled)), ignored -> { },
            null, catalogName -> Optional.of(nextModel));
        for (String rowset : List.of("MDSCHEMA_CUBES", "MDSCHEMA_MEASURES", "MDSCHEMA_MEASUREGROUPS")) {
            var output = new ByteArrayOutputStream();
            var response = new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP);
            try (var scope = RequestSecurityContext.open(new SecurityContext("issuer", "subject"))) {
                handler.process(request(rowset, Map.of("CATALOG_NAME", List.of("Catalog")),
                    Map.of("Catalog", "Catalog", "Content", "Data")), response);
            }
            String xml = output.toString(UTF_8);
            assertTrue(rowset, xml.contains("Sales")); assertFalse(rowset, xml.contains("__cubitus_mg_private"));
            if (rowset.equals("MDSCHEMA_MEASURES")) assertTrue(xml, xml.contains("Amount"));
            if (rowset.equals("MDSCHEMA_MEASUREGROUPS")) assertTrue(xml, xml.contains(">Orders<"));
            assertFalse(rowset, xml.contains("NewOrders"));
        }
        for (var test : List.of(
            Map.entry("MDSCHEMA_CUBES", Map.<String, Object>of("CATALOG_NAME", List.of("Catalog"), "CUBE_NAME", List.of("__cubitus_mg_private"))),
            Map.entry("MDSCHEMA_MEASUREGROUPS", Map.<String, Object>of("CATALOG_NAME", List.of("Catalog"), "MEASUREGROUP_NAME", List.of("missing"))))) {
            var output = new ByteArrayOutputStream();
            try (var scope = RequestSecurityContext.open(new SecurityContext("issuer", "subject"))) {
                handler.process(request(test.getKey(), test.getValue(), Map.of("Catalog", "Catalog", "Content", "Data")),
                    new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP));
            }
            assertFalse(output.toString(UTF_8).contains("<row>"));
            assertFalse(output.toString(UTF_8).contains("__cubitus_mg_private"));
        }
    }
}
