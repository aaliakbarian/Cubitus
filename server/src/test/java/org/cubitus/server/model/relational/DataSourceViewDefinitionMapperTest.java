package org.cubitus.server.model.relational;

import java.util.*;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.AsslElement;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.cubitus.server.model.relational.RelationalFixtures.*;

public class DataSourceViewDefinitionMapperTest {
    private final DataSourceViewDefinitionMapper mapper = new DataSourceViewDefinitionMapper();
    private ManagedDataSourceView map(AsslElement definition) {
        return mapper.map(DB, DSV, definition, 0, List.of(source(true)));
    }
    @Test public void mapsPhysicalTablesViewsAliasesKeysAndSingleInnerRelationshipWithStableIds() {
        var input = definitionWithKeys(new AsslElement[] {table("Sales", "sales", "s", "Table"),
            table("Customer", "customer_view", "c", "View")}, pk("id"), keyref(null));
        var first = map(input);
        assertEquals(SOURCE, first.dataSourceId());
        assertEquals(2, first.relations().size());
        assertTrue(first.relations().stream().anyMatch(r -> r instanceof PhysicalView && r.name().equals("customer_view") && r.alias().equals("c")));
        assertTrue(first.relations().stream().anyMatch(r -> r instanceof PhysicalTable && r.schema().equals("public")));
        assertEquals("customer_id", first.relationships().get(0).leftColumn());
        assertEquals("id", first.primaryKeys().get(0).column());
        assertEquals(first, map(input));
        var renamed = mapper.map(DB, DSV, new AsslElement(input.name(), input.attributes(), input.text(),
            input.children().stream().map(c -> c.name().getLocalPart().equals("Name") ? field("Name", "Renamed") : c).toList()), 1, List.of(source(true)));
        assertEquals(first.relations().get(0).id(), renamed.relations().get(0).id());
        assertEquals("Renamed", renamed.name());
        assertThrows(UnsupportedOperationException.class, () -> first.relations().clear());
    }
    @Test public void rejectsCompositeKeysOuterJoinsNamedQueriesAndExpressionsWithoutLeakingSql() {
        var tables = new AsslElement[] {table("Sales", "sales", "s", "Table"), table("Customer", "customer", "c", "Table")};
        assertThrows(IllegalArgumentException.class, () -> map(definitionWithKeys(tables, pk("id", "amount"))));
        assertThrows(IllegalArgumentException.class, () -> map(definitionWithKeys(tables, pk("id"), keyref("LeftOuter"))));
        var namedQuery = table("Sales", "sales", "s", "Table");
        var attrs = new HashMap<>(namedQuery.attributes());
        attrs.put(new QName(MSPROP, "QueryDefinition"), "SELECT secret_payload FROM hidden");
        var error = assertThrows(IllegalArgumentException.class, () -> map(definition(new AsslElement(
            namedQuery.name(), attrs, "", namedQuery.children()))));
        assertFalse(error.toString().contains("secret_payload"));
        var expression = x("element", Map.of(a("name"), "amount", new QName(MSDATA, "Expression"), "secret_payload + 1"));
        var calculated = x("element", namedQuery.attributes(), x("complexType", Map.of(), x("sequence", Map.of(), expression)));
        assertFalse(assertThrows(IllegalArgumentException.class, () -> map(definition(calculated))).toString().contains("secret_payload"));
        assertThrows(IllegalArgumentException.class, () -> map(definition(table("Sales", "sales", "s", "NamedQuery"))));
    }
    @Test public void rejectsUnknownAndDuplicateAsslOrXsdPropertiesAndCrossSourceOverrides() {
        var def = definition(table("Sales", "sales", "s", "Table"));
        var children = new ArrayList<>(def.children()); children.add(field("ID", "Other"));
        assertThrows(IllegalArgumentException.class, () -> map(new AsslElement(def.name(), Map.of(), "", children)));
        children.remove(children.size() - 1); children.add(field("Unexpected", "value"));
        assertThrows(IllegalArgumentException.class, () -> map(new AsslElement(def.name(), Map.of(), "", children)));
        var table = table("Sales", "sales", "s", "Table");
        var attrs = new HashMap<>(table.attributes()); attrs.put(new QName(MSPROP, "DataSourceID"), "Other");
        assertThrows(IllegalArgumentException.class, () -> map(definition(new AsslElement(table.name(), attrs, "", table.children()))));
        assertThrows(IllegalArgumentException.class, () -> mapper.map(DB, DSV, def, 0, List.of()));
    }
    @Test public void mapsOnlyResolvedColumnAndTableBindingsAndRejectsFreeFormSource() {
        var view = map(definition(table("Sales", "sales", "s", "Table")));
        var binding = e(NS, "Source", Map.of(new QName("http://www.w3.org/2001/XMLSchema-instance", "type"), "ColumnBinding"), "",
            field("TableID", "Sales"), field("ColumnID", "amount"));
        var mapped = mapper.mapBinding(new UUID(0, 20), "Revenue", ColumnBinding.Usage.MEASURE, binding, view);
        assertEquals("amount", mapped.column());
        assertEquals(view.relations().get(0).id(), mapped.relationId());
        assertThrows(IllegalArgumentException.class, () -> mapper.mapBinding(new UUID(0, 20), "Revenue", ColumnBinding.Usage.MEASURE,
            e(NS, "Source", Map.of(), "", field("TableID", "Sales"), field("ColumnID", "missing")), view));
        assertThrows(IllegalArgumentException.class, () -> mapper.mapBinding(new UUID(0, 20), "Revenue", ColumnBinding.Usage.MEASURE,
            e(NS, "Source", Map.of(), "", field("TableID", "Sales"), field("Expression", "secret_payload + 1")), view));
    }
    @Test public void rejectsKeyReferencesFromAnotherNamespaceRatherThanMatchingOnlyLocalNames() {
        var reference = keyref(null);
        var attributes = new HashMap<>(reference.attributes());
        attributes.put(new QName(XMLNS, "tns"), "urn:other-dataset");
        var foreign = new AsslElement(reference.name(), attributes, "", reference.children());
        assertThrows(IllegalArgumentException.class, () -> map(definitionWithKeys(new AsslElement[] {
            table("Sales", "sales", "s", "Table"), table("Customer", "customer", "c", "Table")}, pk("id"), foreign)));
    }
    @Test public void mapsTheDefinitionProducedByTheActualXmlaParser() {
        String body = """
            <Execute xmlns="urn:schemas-microsoft-com:xml-analysis"><Command>
            <Create xmlns="http://schemas.microsoft.com/analysisservices/2003/engine"><ParentObject><DatabaseID>Db</DatabaseID></ParentObject>
            <ObjectDefinition><DataSourceView><ID>SalesDsv</ID><Name>Sales DSV</Name><DataSourceID>Warehouse</DataSourceID><Schema>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:msdata="urn:schemas-microsoft-com:xml-msdata"
                xmlns:msprop="urn:schemas-microsoft-com:xml-msprop" id="Dataset">
            <xs:element name="Dataset" msdata:IsDataSet="true"><xs:complexType><xs:choice minOccurs="0" maxOccurs="unbounded">
            <xs:element name="Sales" msprop:DbSchemaName="public" msprop:DbTableName="sales" msprop:FriendlyName="s">
            <xs:complexType><xs:sequence><xs:element name="id" type="xs:int"/></xs:sequence></xs:complexType>
            </xs:element></xs:choice></xs:complexType></xs:element></xs:schema>
            </Schema></DataSourceView></ObjectDefinition></Create></Command><Properties><PropertyList/></Properties></Execute>
            """;
        var command = (org.cubitus.server.ddl.AsslCommand.Create) new org.cubitus.server.ddl.AsslCommandParser()
            .parse(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var mapped = map(command.definition());
        assertEquals("sales", mapped.relations().get(0).name());
        assertEquals(Set.of("id"), mapped.relations().get(0).columns());
    }
    @Test public void rejectsForeignSelectorAndFieldNamespacesAndPreservesTheirWireBindings() {
        for (int index : List.of(0, 1)) {
            var key = pk("id");
            var parts = new ArrayList<>(key.children());
            var child = parts.get(index);
            var attrs = new HashMap<>(child.attributes()); attrs.put(new QName(XMLNS, "tns"), "urn:other-dataset");
            parts.set(index, new AsslElement(child.name(), attrs, "", child.children()));
            var foreign = new AsslElement(key.name(), key.attributes(), "", parts);
            assertThrows(IllegalArgumentException.class, () -> map(definitionWithKeys(new AsslElement[] {
                table("Customer", "customer", "c", "Table")}, foreign)));
        }
        String body = """
            <Execute xmlns="urn:schemas-microsoft-com:xml-analysis"><Command>
            <Create xmlns="http://schemas.microsoft.com/analysisservices/2003/engine"><ParentObject><DatabaseID>Db</DatabaseID></ParentObject>
            <ObjectDefinition><DataSourceView><ID>SalesDsv</ID><Name>Sales DSV</Name><DataSourceID>Warehouse</DataSourceID><Schema>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:tns="urn:sales" xmlns:msdata="urn:schemas-microsoft-com:xml-msdata"
                xmlns:msprop="urn:schemas-microsoft-com:xml-msprop" id="Dataset" targetNamespace="urn:sales">
            <xs:element name="Dataset" msdata:IsDataSet="true"><xs:complexType><xs:choice minOccurs="0" maxOccurs="unbounded">
            <xs:element name="Customer" msprop:DbSchemaName="public" msprop:DbTableName="customer" msprop:FriendlyName="c">
            <xs:complexType><xs:sequence><xs:element name="id" type="xs:int"/></xs:sequence></xs:complexType>
            </xs:element></xs:choice></xs:complexType><xs:unique name="CustomerPk" msdata:PrimaryKey="true">
            <xs:selector xpath=".//tns:Customer"/><xs:field xpath="tns:id"/></xs:unique>
            </xs:element></xs:schema></Schema></DataSourceView></ObjectDefinition></Create>
            </Command><Properties><PropertyList/></Properties></Execute>
            """;
        var command = (org.cubitus.server.ddl.AsslCommand.Create) new org.cubitus.server.ddl.AsslCommandParser()
            .parse(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        AsslElement dataset = command.definition().children().get(3).children().get(0).children().get(0);
        AsslElement selector = dataset.children().get(1).children().get(0);
        assertEquals("urn:sales", selector.attributes().get(new QName(XMLNS, "tns")));
        assertEquals("id", map(command.definition()).primaryKeys().get(0).column());
    }
}
