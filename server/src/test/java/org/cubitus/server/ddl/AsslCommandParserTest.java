package org.cubitus.server.ddl;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;
import org.w3c.dom.Node;
import static org.junit.Assert.*;

public class AsslCommandParserTest {
    @Test public void generatedIncrementalDsvParsesQualifiedSchemaTypes() throws Exception {
        byte[] request = getClass().getResourceAsStream("/managed/incremental-02-DataSourceView.xml").readAllBytes();
        var factory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance(); factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(request));
        var columns = document.getElementsByTagNameNS("http://www.w3.org/2001/XMLSchema", "element");
        boolean found = false;
        for (int i = 0; i < columns.getLength(); i++) {
            var element = (org.w3c.dom.Element) columns.item(i);
            if ("xsd:int".equals(element.getAttribute("type"))) {
                found = true; assertEquals("http://www.w3.org/2001/XMLSchema", element.lookupNamespaceURI("xsd"));
            }
        }
        assertTrue(found);
        var execute = (org.w3c.dom.Element) document.getElementsByTagNameNS(XMLA, "Execute").item(0);
        var command = (AsslCommand.Create) new AsslCommandParser().parse(execute);
        assertEquals(AsslObjectType.DATA_SOURCE_VIEW, command.target().last().type());
        assertEquals("HelloWorldDsv", command.target().last().id());
        String invalid = new String(request, StandardCharsets.UTF_8).replace("type=\"xsd:int\"", "type=\"unbound:int\"");
        var invalidDocument = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(invalid.getBytes(StandardCharsets.UTF_8)));
        var invalidExecute = (org.w3c.dom.Element) invalidDocument.getElementsByTagNameNS(XMLA, "Execute").item(0);
        assertEquals(AsslParseException.Category.CLIENT,
            assertThrows(AsslParseException.class, () -> new AsslCommandParser().parse(invalidExecute)).category());
    }
    static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    static final String XMLA = "urn:schemas-microsoft-com:xml-analysis";
    static byte[] execute(String command) {
        return ("<Execute xmlns='" + XMLA + "'><Command>" + command
            + "</Command><Properties><PropertyList/></Properties></Execute>").getBytes(StandardCharsets.UTF_8);
    }
    static AsslCommand parse(String command) { return new AsslCommandParser().parse(execute(command)); }
    private static org.w3c.dom.Element executeElement(String command) throws Exception {
        var factory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(execute(command))).getDocumentElement();
    }
    @Test public void nullCommandNamespaceIsUnsupportedAtElementAndByteEntries() throws Exception {
        String command = "<Create xmlns=''><ObjectDefinition><Database><ID>D</ID></Database>"
            + "</ObjectDefinition></Create>";
        var parser = new AsslCommandParser();
        var element = executeElement(command);
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> parser.parse(element)).category());
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> parser.parse(execute(command))).category());
    }
    private static String columnSource(String type, String bindings) {
        return create("", "<Database><ID>D</ID><Dimensions><Dimension><ID>Dim</ID><Attributes><Attribute>"
            + "<ID>A</ID><KeyColumns><KeyColumn><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + bindings + " xsi:type='" + type + "'><TableID>T</TableID><ColumnID>C</ColumnID></Source>"
            + "</KeyColumn></KeyColumns></Attribute></Attributes></Dimension></Dimensions></Database>");
    }
    private static AsslElement parsedColumnSource(AsslCommand command) {
        return ((AsslCommand.Create) command).definition().children().get(1).children().get(0)
            .children().get(1).children().get(0).children().get(1).children().get(0).children().get(0);
    }
    @Test public void supportedBindingTypesResolveToAllowlistedEngineTypesOnTheirHosts() {
        var source = parsedColumnSource(parse(columnSource("e:ColumnBinding", "xmlns:e='" + NS + "'")));
        assertEquals("e:ColumnBinding", source.attributes().get(new javax.xml.namespace.QName(
            "http://www.w3.org/2001/XMLSchema-instance", "type")));
        assertEquals(NS, source.attributes().get(new javax.xml.namespace.QName(
            "http://www.w3.org/2000/xmlns/", "e")));
        assertEquals("Source", parsedColumnSource(parse(columnSource("ColumnBinding", ""))).name().getLocalPart());
        assertTrue(parse(create("", "<Database><ID>D</ID><Cubes><Cube><ID>C</ID><MeasureGroups>"
            + "<MeasureGroup><ID>M</ID><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xsi:type='TableBinding'><DataSourceID>S</DataSourceID><TableID>T</TableID></Source>"
            + "</MeasureGroup></MeasureGroups></Cube></Cubes></Database>")) instanceof AsslCommand.Create);
    }
    @Test public void qualifiedRelationalDataSourceTypeRetainsExistingDataSourceDefinition() {
        assertRelationalDataSource("eng:RelationalDataSource", "xmlns:eng='" + NS + "'");
    }
    @Test public void unqualifiedRelationalDataSourceTypeUsesDefaultEngineNamespace() {
        assertRelationalDataSource("RelationalDataSource", "");
    }
    private static void assertRelationalDataSource(String type, String namespaceBinding) {
        var command = (AsslCommand.Create) parse(create("", "<Database><ID>D</ID><DataSources>"
            + "<DataSource xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' " + namespaceBinding
            + " xsi:type='" + type + "'><ID>Warehouse</ID><Name>Warehouse</Name>"
            + "<ConnectionString>Data Source=warehouse</ConnectionString></DataSource></DataSources></Database>"));
        AsslElement source = command.definition().children().get(1).children().get(0);
        assertEquals("DataSource", source.name().getLocalPart());
        assertEquals(NS, source.name().getNamespaceURI());
        assertEquals(type, source.attributes().get(new javax.xml.namespace.QName(
            "http://www.w3.org/2001/XMLSchema-instance", "type")));
        assertEquals(List.of("ID", "Name", "ConnectionString"), source.children().stream()
            .map(e -> e.name().getLocalPart()).toList());
        assertEquals("Data Source=warehouse", source.children().get(2).text());
        if (type.startsWith("eng:")) assertEquals(NS, source.attributes().get(new javax.xml.namespace.QName(
            "http://www.w3.org/2000/xmlns/", "eng")));
    }
    @Test public void relationalDataSourceTypeDoesNotPermitUnknownNamespacesTypesOrHosts() {
        for (String definition : List.of(
            "<Database><ID>D</ID><DataSources><DataSource xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
                + "xmlns:eng='urn:untrusted-type' xsi:type='eng:RelationalDataSource'><ID>S</ID>"
                + "</DataSource></DataSources></Database>",
            "<Database><ID>D</ID><DataSources><DataSource xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
                + "xsi:type='UnknownDataSource'><ID>S</ID></DataSource></DataSources></Database>",
            "<Database><ID>D</ID><Name xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
                + "xsi:type='RelationalDataSource'>Warehouse</Name></Database>")) {
            assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
                assertThrows(AsslParseException.class, () -> parse(create("", definition))).category());
        }
    }
    @Test public void malformedXsiTypeQNamesAreClientFaults() {
        for (String type : List.of("", "e:", ":ColumnBinding", "e:x:ColumnBinding", "bad type", "1Binding",
            "missing:ColumnBinding")) {
            assertEquals(type, AsslParseException.Category.CLIENT,
                assertThrows(AsslParseException.class,
                    () -> parse(columnSource(type, "xmlns:e='" + NS + "'"))).category());
        }
    }
    @Test public void unallowlistedXsiTypeNamespaceAndLocalNameAreUnsupported() {
        for (String[] value : List.of(new String[] {"e:ColumnBinding", "xmlns:e='urn:untrusted-type'"},
            new String[] {"e:UnknownBinding", "xmlns:e='" + NS + "'"},
            new String[] {"xsd:string", "xmlns:xsd='http://www.w3.org/2001/XMLSchema'"})) {
            assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
                assertThrows(AsslParseException.class, () -> parse(columnSource(value[0], value[1]))).category());
        }
    }
    @Test public void knownXsiTypeOnWrongElementOrSourceHostIsUnsupported() {
        for (String definition : List.of("<Database xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xsi:type='ColumnBinding'><ID>D</ID></Database>",
            "<Database><ID>D</ID><Name xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
                + "xsi:type='ColumnBinding'>Name</Name></Database>",
            "<Database><ID>D</ID><Cubes><Cube><ID>C</ID><MeasureGroups><MeasureGroup><ID>M</ID>"
                + "<Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>"
                + "<TableID>T</TableID><ColumnID>C</ColumnID></Source></MeasureGroup></MeasureGroups>"
                + "</Cube></Cubes></Database>")) {
            assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
                assertThrows(AsslParseException.class, () -> parse(create("", definition))).category());
        }
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> parse(columnSource("TableBinding", ""))).category());
    }
    @Test public void namespaceCorrectWireFixturesCoverEveryCommandAndFaultCategory() throws Exception {
        var parser = new AsslCommandParser();
        try (var stream = getClass().getResourceAsStream("/ddl/alter-object-properties.xml")) {
            var alter = (AsslCommand.Alter) parser.parse(stream.readAllBytes());
            assertEquals(AsslCommand.ObjectExpansion.ObjectProperties, alter.objectExpansion());
            assertFalse(alter.allowCreate());
        }
        try (var stream = getClass().getResourceAsStream("/ddl/alter-expand-full.xml")) {
            var alter = (AsslCommand.Alter) parser.parse(stream.readAllBytes());
            assertEquals(AsslCommand.ObjectExpansion.ExpandFull, alter.objectExpansion());
            assertTrue(alter.allowCreate());
        }
        try (var stream = getClass().getResourceAsStream("/ddl/delete.xml")) {
            assertEquals("Time", ((AsslCommand.Delete) parser.parse(stream.readAllBytes())).target().last().id());
        }
        for (String file : List.of("unsupported-process.xml", "malformed-duplicate-id.xml")) {
            try (var stream = getClass().getResourceAsStream("/ddl/" + file)) {
                byte[] bytes = stream.readAllBytes();
                assertEquals(file.startsWith("unsupported") ? AsslParseException.Category.UNSUPPORTED_FEATURE
                    : AsslParseException.Category.CLIENT,
                    assertThrows(AsslParseException.class, () -> parser.parse(bytes)).category());
            }
        }
    }
    static String create(String attributes, String definition) {
        return "<Create xmlns='" + NS + "' " + attributes + "><ObjectDefinition>"
            + definition + "</ObjectDefinition></Create>";
    }
    @Test public void minimalCreateCopiesDefinitionAndDefaultsFlag() throws Exception {
        byte[] fixture = getClass().getResourceAsStream("/ddl/create-database.xml").readAllBytes();
        AsslCommand.Create command = (AsslCommand.Create) new AsslCommandParser().parse(fixture);
        assertEquals(NS, command.namespace());
        assertEquals("Sales", command.target().last().id());
        assertEquals(AsslObjectType.DATABASE, command.target().last().type());
        assertFalse(command.allowOverwrite());
        assertTrue(command.parentObject().isEmpty());
        assertEquals(List.of("ID", "Name"), command.definition().children().stream()
            .map(e -> e.name().getLocalPart()).toList());
        assertThrows(UnsupportedOperationException.class, () -> command.definition().children().clear());
        assertThrows(UnsupportedOperationException.class, () -> command.target().segments().clear());
        for (Class<?> type : List.of(AsslElement.class, AsslObjectPath.class, AsslCommand.Create.class)) {
            for (var field : type.getDeclaredFields()) assertFalse(Node.class.isAssignableFrom(field.getType()));
        }
    }
    @Test public void fullSubtreePreservesOrderedChildrenAndQualifiedAttributes() throws Exception {
        AsslCommand.Create command = (AsslCommand.Create) new AsslCommandParser().parse(
            getClass().getResourceAsStream("/ddl/create-full.xml").readAllBytes());
        assertTrue(command.allowOverwrite());
        assertEquals(List.of("ID", "Name", "DataSources", "Dimensions", "Cubes", "Roles"),
            command.definition().children().stream().map(e -> e.name().getLocalPart()).toList());
        assertEquals(NS, command.definition().name().getNamespaceURI());
    }
    @Test public void incrementalCreateDerivesTargetFromCompleteParentPath() {
        AsslCommand.Create command = (AsslCommand.Create) parse("<Create xmlns='" + NS + "'>"
            + "<ParentObject><DatabaseID>Sales</DatabaseID><CubeID>Cube</CubeID></ParentObject>"
            + "<ObjectDefinition><MeasureGroup><ID>Facts</ID></MeasureGroup></ObjectDefinition></Create>");
        assertEquals(3, command.target().segments().size());
        assertEquals("Facts", command.target().last().id());
        assertEquals("Cube", command.parentObject().orElseThrow().last().id());
    }
    @Test public void measureGroupDimensionAndAttributeReferencesDoNotPretendToBeManagedObjects() {
        String definition = "<Database><ID>D</ID><Cubes><Cube><ID>C</ID><MeasureGroups>"
            + "<MeasureGroup><ID>M</ID><Dimensions><Dimension><CubeDimensionID>Product</CubeDimensionID>"
            + "<Attributes><Attribute><AttributeID>ProductName</AttributeID></Attribute></Attributes>"
            + "</Dimension></Dimensions></MeasureGroup></MeasureGroups></Cube></Cubes></Database>";
        assertTrue(parse(create("", definition)) instanceof AsslCommand.Create);

        for (String invalid : List.of(
            "<Database><ID>D</ID><Dimensions><Dimension><Name>Missing ID</Name></Dimension></Dimensions></Database>",
            "<Database><ID>D</ID><Dimensions><Dimension><ID>Product</ID><Attributes>"
                + "<Attribute><Name>Missing ID</Name></Attribute></Attributes></Dimension></Dimensions></Database>")) {
            assertEquals(AsslParseException.Category.CLIENT,
                assertThrows(AsslParseException.class, () -> parse(create("", invalid))).category());
        }
    }
    @Test public void alterRetainsDistinctFlagsExpansionAndMatchingPath() {
        for (String expansion : List.of("ObjectProperties", "ExpandFull")) {
            AsslCommand.Alter command = (AsslCommand.Alter) parse("<Alter xmlns='" + NS
                + "' AllowCreate='true' ObjectExpansion='" + expansion + "'>"
                + "<Object><DatabaseID>Sales</DatabaseID></Object>"
                + "<ObjectDefinition><Database><ID>Sales</ID><Name>New</Name></Database></ObjectDefinition></Alter>");
            assertTrue(command.allowCreate());
            assertEquals(expansion, command.objectExpansion().name());
        }
        AsslCommand.Delete delete = (AsslCommand.Delete) parse("<Delete xmlns='" + NS + "'>"
            + "<Object><DatabaseID>Sales</DatabaseID><DimensionID>Time</DimensionID></Object></Delete>");
        assertEquals("Time", delete.target().last().id());
    }
    @Test public void unsupportedCommandsNamespacesPropertiesAndObjectsHaveExplicitCategory() {
        for (String command : List.of("<Batch xmlns='" + NS + "'/>", "<Process xmlns='" + NS + "'/>",
            "<Create xmlns='urn:evil'/>", create("", "<Database><ID>D</ID><Unknown>secret</Unknown></Database>"),
            create("", "<Database><ID>D</ID><Partitions/></Database>"),
            create("", "<MiningModel><ID>D</ID></MiningModel>"),
            create("", "<Database><ID>D</ID><Name xmlns='urn:evil'>N</Name></Database>"),
            create("Bogus='1'", "<Database><ID>D</ID></Database>"),
            "<Alter xmlns='" + NS + "' ObjectExpansion='ExpandObject'><Object><DatabaseID>D</DatabaseID>"
                + "</Object><ObjectDefinition><Database><ID>D</ID></Database></ObjectDefinition></Alter>")) {
            assertEquals(command, AsslParseException.Category.UNSUPPORTED_FEATURE,
                assertThrows(AsslParseException.class, () -> parse(command)).category());
        }
    }
    @Test public void malformedShapesIdentifiersAndFlagsAreClientFaults() {
        for (String command : List.of(create("AllowOverwrite='yes'", "<Database><ID>D</ID></Database>"),
            create("", "<Database><ID>D</ID><ID>E</ID></Database>"),
            create("", "<Database><ID>D</ID><Dimensions><Dimension><ID>X</ID></Dimension>"
                + "<Dimension><ID>X</ID></Dimension></Dimensions></Database>"),
            create("", "<Database><Name>D</Name></Database>"),
            "<Delete xmlns='" + NS + "'><Object><CubeID>C</CubeID></Object></Delete>",
            "<Delete xmlns='" + NS + "'><Object><DatabaseID>D</DatabaseID><DatabaseID>E</DatabaseID></Object></Delete>",
            "<Alter xmlns='" + NS + "'><Object><DatabaseID>D</DatabaseID></Object>"
                + "<ObjectDefinition><Database><ID>E</ID></Database></ObjectDefinition></Alter>",
            create("", "<Database><ID>D</ID></Database>") + "<Delete xmlns='" + NS + "'/>",
            "<Create xmlns='" + NS + "'><ParentObject><DatabaseID>D</DatabaseID></ParentObject>"
                + "<ObjectDefinition><Database><ID>D</ID></Database></ObjectDefinition></Create>")) {
            assertEquals(command, AsslParseException.Category.CLIENT,
                assertThrows(AsslParseException.class, () -> parse(command)).category());
        }
    }
    @Test public void boundedSecureParsingRejectsDtdEntitiesAndOversizedTrees() {
        AsslCommandParser parser = new AsslCommandParser();
        assertThrows(AsslParseException.class, () -> parser.parse(("<!DOCTYPE Execute [<!ENTITY x SYSTEM "
            + "'file:///etc/passwd'>]>" + new String(execute(create("", "<Database><ID>&x;</ID></Database>")),
                StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8)));
        assertThrows(AsslParseException.class, () -> parser.parse(new byte[AsslCommandParser.MAX_REQUEST_BYTES + 1]));
        assertThrows(AsslParseException.class, () -> parse(create("", "<Database><ID>D</ID><Name>"
            + "x".repeat(AsslCommandParser.MAX_SCALAR_LENGTH + 1) + "</Name></Database>")));
        assertThrows(AsslParseException.class, () -> parse(create("", "<Database><ID>D</ID>"
            + "<Dimensions>".repeat(AsslCommandParser.MAX_DEPTH + 1)
            + "</Dimensions>".repeat(AsslCommandParser.MAX_DEPTH + 1) + "</Database>")));
        assertThrows(AsslParseException.class, () -> parse(create("", "<Database><ID>D</ID>"
            + "<Name/>".repeat(AsslCommandParser.MAX_ELEMENTS + 1) + "</Database>")));
    }
    @Test public void scalarIdentityValuesAreCopiedExactlyWithoutTrimming() {
        AsslCommand.Create command = (AsslCommand.Create) parse(create("", "<Database><ID>D</ID><Roles>"
            + "<Role><ID>R</ID><Name>Readers</Name><Members><Member><Name> subject </Name></Member>"
            + "</Members></Role></Roles></Database>"));
        AsslElement role = command.definition().children().get(1).children().get(0);
        assertEquals(" subject ", role.children().get(2).children().get(0).children().get(0).text());
    }
    @Test public void collectionScalarTextIsRejected() {
        assertEquals(AsslParseException.Category.CLIENT, assertThrows(AsslParseException.class,
            () -> parse(create("", "<Database><ID>D</ID><Cubes>discarded</Cubes></Database>"))).category());
    }
    @Test public void unsupportedObjectPropertiesSubtreeExpansionIsRejected() {
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE, assertThrows(AsslParseException.class,
            () -> parse("<Alter xmlns='" + NS + "' ObjectExpansion='ObjectProperties'>"
                + "<Object><DatabaseID>D</DatabaseID></Object><ObjectDefinition><Database><ID>D</ID>"
                + "<Dimensions><Dimension><ID>X</ID></Dimension></Dimensions></Database>"
                + "</ObjectDefinition></Alter>")).category());
    }
    @Test public void elementEntryCountsCommentsAndCopiesRequestWithoutRetainingItsLifecycle() throws Exception {
        var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(
            execute(create("", "<Database><ID>D</ID><Name>Original</Name></Database>"))));
        var parser = new AsslCommandParser();
        var command = (AsslCommand.Create) parser.parse(document.getDocumentElement());
        document.getElementsByTagNameNS(NS, "Name").item(0).setTextContent("Mutated");
        assertEquals("Original", command.definition().children().get(1).text());
        document.getDocumentElement().appendChild(document.createComment("x".repeat(AsslCommandParser.MAX_REQUEST_BYTES)));
        assertThrows(AsslParseException.class, () -> parser.parse(document.getDocumentElement()));
    }
    @Test public void serverAdministratorRoleHasOnlyFixedMembershipReplacementShape() {
        String object = "<Object><RoleID>Administrators</RoleID></Object>";
        String definition = "<ObjectDefinition><Role><ID>Administrators</ID><Name>Administrators</Name>"
            + "<Members><Member><Name>subject</Name></Member></Members></Role></ObjectDefinition>";
        assertTrue(parse("<Alter xmlns='" + NS + "'>" + object + definition + "</Alter>") instanceof AsslCommand.Alter);
        assertThrows(AsslParseException.class, () -> parse("<Alter xmlns='" + NS + "' AllowCreate='true'>"
            + object + definition + "</Alter>"));
        assertThrows(AsslParseException.class, () -> parse("<Alter xmlns='" + NS + "'>"
            + object + definition.replace("<Members>", "<Description>fixed</Description><Members>") + "</Alter>"));
    }
}
