package org.cubitus.server.xmla;

import java.util.List;
import java.util.UUID;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.cubitus.server.ddl.AsslObjectPath;
import org.cubitus.server.ddl.AsslObjectType;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.ManagedCube;
import org.cubitus.server.model.ManagedMeasureGroup;
import org.cubitus.server.model.ManagedMeasure;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.relational.ManagedDataSourceView;
import org.cubitus.server.model.relational.PhysicalTable;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class AsslMetadataSerializerTest {
    private static final UUID DB = new UUID(0, 1), CUBE = new UUID(0, 2), GROUP = new UUID(0, 3);
    private static final UUID VIEW = new UUID(0, 4), SOURCE = new UUID(0, 5), TABLE = new UUID(0, 6);
    private static final ManagedModel MODEL = new ManagedModel(ManagedDatabase.create(DB, "db", "Database"),
        List.of(new ManagedDataSource(SOURCE, DB, "source", "Source", "jdbc:postgresql://localhost/db",
            "org.postgresql.Driver", Map.of(), 0, true)),
        List.of(new ManagedDataSourceView(VIEW, DB, "view", "View", SOURCE, 0,
            List.of(new PhysicalTable(TABLE, SOURCE, "fact", "public", "fact", "fact", Set.of("id", "amount"))),
            List.of(), List.of(), List.of())), List.of(), List.of(new ManagedCube(CUBE, DB, "sales", "Sales", VIEW, 0,
            List.of(new ManagedMeasureGroup(GROUP, CUBE, "group", "Group", SOURCE, VIEW, TABLE, "id", 0,
                List.of(new ManagedMeasure(new UUID(0, 7), GROUP, "amount", "Amount", TABLE, "amount", "sum", "Numeric", null)), List.of())))));
    private static AsslObjectPath databasePath() {
        return new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "db")));
    }
    private static String serialize(ManagedDiscoveryRequest.Expansion expansion, AsslObjectPath path) {
        return new AsslMetadataSerializer().serialize(MODEL, new ManagedDiscoveryRequest(path, expansion));
    }
    @Test public void expansionDistinguishesReferencePropertiesDirectChildrenAndFullSubtree() {
        String reference = serialize(ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY, databasePath());
        assertTrue(reference.contains("db"));
        assertFalse(reference.contains("Database</Name>"));
        assertFalse(reference.contains("sales"));
        String properties = serialize(ManagedDiscoveryRequest.Expansion.OBJECT_PROPERTIES, databasePath());
        assertTrue(properties.contains("Database</Name>"));
        assertFalse(properties.contains("sales"));
        String direct = serialize(ManagedDiscoveryRequest.Expansion.EXPAND_OBJECT, databasePath());
        assertTrue(direct.contains("sales"));
        assertFalse(direct.contains("group"));
        String full = serialize(ManagedDiscoveryRequest.Expansion.EXPAND_FULL, databasePath());
        assertTrue(full.contains("sales"));
        assertTrue(full.contains("group"));
        assertTrue(full.contains("amount"));
        assertTrue(full, full.contains("xsi:type=\"RelationalDataSource\""));
        assertTrue(full, full.contains("xsi:type=\"TableBinding\""));
        assertTrue(full, full.contains("xsi:type=\"ColumnBinding\""));
        assertFalse(full.contains(CUBE.toString()));
        assertFalse(full.contains("__cubitus_mg_"));
    }
    @Test public void nestedCubeTargetIncludesItsGroupOnlyWhenExpanded() {
        AsslObjectPath cube = databasePath().child(AsslObjectType.CUBE, "sales");
        String reference = serialize(ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY, cube);
        assertTrue(reference.contains("<DatabaseID>db</DatabaseID>"));
        assertTrue(reference.contains("<CubeID>sales</CubeID>"));
        assertFalse(reference.contains("<Name>"));
        String properties = serialize(ManagedDiscoveryRequest.Expansion.OBJECT_PROPERTIES, cube);
        assertTrue(properties.contains("Sales"));
        assertFalse(properties.contains("group"));
        String expanded = serialize(ManagedDiscoveryRequest.Expansion.EXPAND_OBJECT, cube);
        assertTrue(expanded.contains("group"));
        assertFalse(expanded.contains("amount"));
        assertTrue(serialize(ManagedDiscoveryRequest.Expansion.EXPAND_FULL, cube).contains("amount"));
    }
    @Test public void unsupportedOrMissingTargetCannotReturnOtherObjects() {
        assertThrows(RuntimeException.class, () -> serialize(ManagedDiscoveryRequest.Expansion.EXPAND_FULL,
            databasePath().child(AsslObjectType.CUBE, "missing")));
    }
    @Test public void expandedDefinitionParsesThroughSupportedAsslParser() {
        String definition = serialize(ManagedDiscoveryRequest.Expansion.EXPAND_FULL, databasePath());
        definition = definition.substring(definition.indexOf("?>") + 2);
        String execute = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>"
            + "<Create xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'><ObjectDefinition>"
            + definition + "</ObjectDefinition></Create></Command><Properties><PropertyList/></Properties></Execute>";
        assertTrue(new org.cubitus.server.ddl.AsslCommandParser().parse(execute.getBytes(StandardCharsets.UTF_8))
            instanceof org.cubitus.server.ddl.AsslCommand.Create);
    }
    @Test public void emptyDatabaseUsesCanonicalNamespaceAndPublicIdentifiers() throws Exception {
        UUID internal = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        var model = new ManagedModel(ManagedDatabase.create(internal, "public-db", "Public database"),
            List.of(), List.of(), List.of(), List.of());
        var path = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "public-db")));
        String xml = new AsslMetadataSerializer().serialize(model,
            new ManagedDiscoveryRequest(path, ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals("http://schemas.microsoft.com/analysisservices/2003/engine", document.getDocumentElement().getNamespaceURI());
        assertEquals("Database", document.getDocumentElement().getLocalName());
        assertEquals("public-db", document.getElementsByTagNameNS("*", "ID").item(0).getTextContent());
        assertEquals("Public database", document.getElementsByTagNameNS("*", "Name").item(0).getTextContent());
        assertFalse(xml.contains(internal.toString()));
        assertFalse(xml.contains("Version"));
    }
}
