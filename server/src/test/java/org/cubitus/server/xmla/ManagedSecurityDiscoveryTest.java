package org.cubitus.server.xmla;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManagedSecurityDiscoveryTest {
    private static UUID id(long value) { return new UUID(0, value); }
    @Test public void fullDiscoveryIncludesStandardSecurityAndStaticSetsAndParses() {
        var source = new ManagedDataSource(id(2), id(1), "src", "Source", "jdbc:postgresql://localhost/db",
            "org.postgresql.Driver", Map.of("user", "secret-user"), 4, true);
        var relation = new PhysicalTable(id(4), id(2), "T", "public", "customer", "customer", Set.of("id"));
        var view = new ManagedDataSourceView(id(3), id(1), "view", "View", id(2), 5,
            List.of(relation), List.of(), List.of(), List.of());
        var attribute = new ManagedDimensionAttribute(id(6), id(5), "A", "Attribute", id(4), "id", null, "String");
        var dimension = new ManagedDimension(id(5), id(1), "D", "Dimension", id(3), id(4), "id", 7,
            List.of(attribute), List.of());
        var usage = new ManagedDimensionUsage(id(11), id(12), id(5), "Customer", "id", id(6));
        var group = new ManagedMeasureGroup(id(12), id(13), "g", "Group", id(2), id(3), id(4), "id", 0,
            List.of(), List.of(usage));
        var cube = new ManagedCube(id(13), id(1), "c", "Cube", id(3), 0, List.of(group));
        var model = new ManagedModel(ManagedDatabase.create(id(1), "db", "Database"), List.of(source), List.of(view),
            List.of(dimension), List.of(cube));
        var access = new ManagedAttributePermission(id(9), "ap", "Attribute permission", 3, id(6),
            ManagedCubePermission.Read.ALLOWED, Optional.of(List.of("[Customer].[Name].&[A]")), Optional.empty(), true)
            .bind("Customer", "Name");
        var dimensionAccess = new ManagedDimensionPermission(id(8), "dp", "Dimension permission", 2, id(5), null,
            ManagedCubePermission.Read.ALLOWED, List.of(access));
        var dbPermission = new ManagedDatabasePermission(id(10), "dbp", "Database permission", 1, true, true, false);
        var cubeDimensionAccess = new ManagedDimensionPermission(id(14), "cdp", "Cube dimension permission", 0,
            id(5), id(11), ManagedCubePermission.Read.ALLOWED, List.of());
        var cubeAccess = new ManagedCubePermission(id(15), "cp", "Cube permission", 0, id(13),
            ManagedCubePermission.Read.ALLOWED, List.of(cubeDimensionAccess));
        var role = new ManagedRole(id(7), id(1), "role", "Readers", 2,
            List.of(new ManagedRoleMember("issuer", "subject")), Optional.of(dbPermission), List.of(cubeAccess), List.of(dimensionAccess));
        var path = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "db")));
        var serializer = new AsslMetadataSerializer();
        String xml = serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(path, ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
        for (String expected : List.of("<Role>", "<Members>", "<DatabasePermission>", "<DimensionPermission>", "<CubePermission>",
            "xsi:type=\"CubeDimensionPermission\"",
            "<AttributePermission>", "<AllowedSet>{[Dimension].[Attribute].&amp;[A]}</AllowedSet>", "<VisualTotals>true</VisualTotals>"))
            assertTrue(expected, xml.contains(expected));
        assertFalse(xml.contains("secret-user")); assertFalse(xml.contains(id(7).toString()));
        assertFalse(xml.contains("definitionVersion")); assertFalse(xml.contains("__cubitus_mg_"));
        String definition = xml.substring(xml.indexOf("?>") + 2);
        String execute = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>"
            + "<Create xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'><ObjectDefinition>"
            + definition + "</ObjectDefinition></Create></Command><Properties><PropertyList/></Properties></Execute>";
        assertTrue(new AsslCommandParser().parse(execute.getBytes(StandardCharsets.UTF_8)) instanceof AsslCommand.Create);
        var target = path.child(AsslObjectType.DIMENSION, "D").child(AsslObjectType.DIMENSION_PERMISSION, "dp");
        String reference = serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(target, ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY));
        assertTrue(reference.contains("<DatabaseID>db</DatabaseID>"));
        assertTrue(reference.contains("<DimensionID>D</DimensionID>"));
        assertTrue(reference.contains("<DimensionPermissionID>dp</DimensionPermissionID>"));
        String properties = serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(target, ManagedDiscoveryRequest.Expansion.OBJECT_PROPERTIES));
        assertFalse(properties.contains("AttributePermission"));
        String expanded = serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(target, ManagedDiscoveryRequest.Expansion.EXPAND_OBJECT));
        assertTrue(expanded.contains("AttributePermission"));
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(target,
            ManagedDiscoveryRequest.Expansion.EXPAND_FULL)).contains("<VisualTotals>true</VisualTotals>"));
        var rolePath = path.child(AsslObjectType.ROLE, "role");
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(rolePath,
            ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY)).contains("<RoleID>role</RoleID>"));
        assertFalse(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(rolePath,
            ManagedDiscoveryRequest.Expansion.OBJECT_PROPERTIES)).contains("<Members>"));
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(rolePath,
            ManagedDiscoveryRequest.Expansion.EXPAND_OBJECT)).contains("<Members>"));
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(rolePath,
            ManagedDiscoveryRequest.Expansion.EXPAND_FULL)).contains("<Name>subject</Name>"));
        var dimPath = path.child(AsslObjectType.DIMENSION, "D");
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(dimPath,
            ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY)).contains("<DimensionID>D</DimensionID>"));
        assertFalse(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(dimPath,
            ManagedDiscoveryRequest.Expansion.OBJECT_PROPERTIES)).contains("<Attribute>"));
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(dimPath,
            ManagedDiscoveryRequest.Expansion.EXPAND_OBJECT)).contains("<Attribute>"));
        assertTrue(serializer.serialize(model, List.of(role), new ManagedDiscoveryRequest(dimPath,
            ManagedDiscoveryRequest.Expansion.EXPAND_FULL)).contains("<VisualTotals>true</VisualTotals>"));
    }
}
