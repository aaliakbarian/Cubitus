package org.cubitus.server.model.relational;

import java.util.*;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.AsslElement;
import org.cubitus.server.metadata.source.ManagedDataSource;

final class RelationalFixtures {
    static final UUID DB = new UUID(0, 1), SOURCE = new UUID(0, 2), DSV = new UUID(0, 3);
    static final UUID SALES = new UUID(0, 4), CUSTOMER = new UUID(0, 5), COUNTRY = new UUID(0, 6);
    static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    static final String XSD = "http://www.w3.org/2001/XMLSchema";
    static final String MSDATA = "urn:schemas-microsoft-com:xml-msdata";
    static final String MSPROP = "urn:schemas-microsoft-com:xml-msprop";
    static final String XMLNS = "http://www.w3.org/2000/xmlns/";
    static ManagedDataSource source(boolean executable) {
        return new ManagedDataSource(SOURCE, DB, "Warehouse", "Warehouse", "jdbc:postgresql://offline.invalid/warehouse",
            "org.postgresql.Driver", Map.of(), 0, executable);
    }
    static ManagedRelation sales() {
        return new PhysicalTable(SALES, SOURCE, "Sales", "public", "sales", "s", Set.of("id", "customer_id", "amount"));
    }
    static ManagedRelation customer() {
        return new PhysicalView(CUSTOMER, SOURCE, "Customer", "public", "customer_view", "c", Set.of("id", "country_id", "name"));
    }
    static ManagedRelation country() {
        return new PhysicalTable(COUNTRY, SOURCE, "Country", "public", "country", "n", Set.of("id", "name"));
    }
    static ManagedDataSourceView view(List<ManagedRelation> relations, List<InnerRelationship> joins, List<ColumnBinding> bindings) {
        return new ManagedDataSourceView(DSV, DB, "SalesDsv", "Sales DSV", SOURCE, 0, relations,
            List.of(new LogicalPrimaryKey(new UUID(0, 7), "CustomerPk", CUSTOMER, "id")), joins, bindings);
    }
    static InnerRelationship join() {
        return new InnerRelationship(new UUID(0, 8), "SalesCustomer", SALES, "customer_id", CUSTOMER, "id");
    }
    static ManagedDataSourceView valid() {
        return view(List.of(sales(), customer()), List.of(join()), List.of(
            new ColumnBinding(new UUID(0, 9), "SalesFact", ColumnBinding.Usage.FACT, SALES, null),
            new ColumnBinding(new UUID(0, 10), "Revenue", ColumnBinding.Usage.MEASURE, SALES, "amount"),
            new ColumnBinding(new UUID(0, 11), "CustomerName", ColumnBinding.Usage.LEVEL, CUSTOMER, "name")));
    }
    static AsslElement e(String ns, String name, Map<QName, String> attrs, String text, AsslElement... children) {
        return new AsslElement(new QName(ns, name), attrs, text, List.of(children));
    }
    static AsslElement x(String name, Map<QName, String> attrs, AsslElement... children) {
        return e(XSD, name, attrs, "", children);
    }
    static QName a(String name) { return new QName(name); }
    static AsslElement field(String name, String text) { return e(NS, name, Map.of(), text); }
    static AsslElement table(String id, String physical, String alias, String type) {
        return x("element", Map.of(a("name"), id, new QName(MSPROP, "DbSchemaName"), "public",
            new QName(MSPROP, "DbTableName"), physical, new QName(MSPROP, "FriendlyName"), alias,
            new QName(MSPROP, "TableType"), type),
            x("complexType", Map.of(), x("sequence", Map.of(),
                x("element", Map.of(a("name"), "id", a("type"), "xs:int", new QName(XMLNS, "xs"), XSD)),
                x("element", Map.of(a("name"), "customer_id", a("type"), "xs:int", new QName(XMLNS, "xs"), XSD)),
                x("element", Map.of(a("name"), "amount", a("type"), "xs:decimal", new QName(XMLNS, "xs"), XSD)))));
    }
    static AsslElement definition(AsslElement... tables) {
        return definitionWithKeys(tables, new AsslElement[0]);
    }
    static AsslElement definitionWithKeys(AsslElement[] tables, AsslElement... keys) {
        List<AsslElement> dataset = new ArrayList<>();
        dataset.add(x("complexType", Map.of(), x("choice", Map.of(a("minOccurs"), "0", a("maxOccurs"), "unbounded"), tables)));
        dataset.addAll(List.of(keys));
        var data = x("element", Map.of(a("name"), "Dataset", new QName(MSDATA, "IsDataSet"), "true"), dataset.toArray(AsslElement[]::new));
        var schema = x("schema", Map.of(a("id"), "Dataset", a("targetNamespace"), "urn:sales", new QName(XMLNS, "tns"), "urn:sales"), data);
        return e(NS, "DataSourceView", Map.of(), "", field("ID", "SalesDsv"), field("Name", "Sales DSV"),
            field("DataSourceID", "Warehouse"), e(NS, "Schema", Map.of(), "", schema));
    }
    static AsslElement pk(String... columns) {
        List<AsslElement> children = new ArrayList<>();
        children.add(x("selector", Map.of(a("xpath"), ".//tns:Customer", new QName(XMLNS, "tns"), "urn:sales")));
        for (String column : columns) children.add(x("field", Map.of(a("xpath"), "tns:" + column, new QName(XMLNS, "tns"), "urn:sales")));
        return x("unique", Map.of(a("name"), "CustomerPk", new QName(MSDATA, "PrimaryKey"), "true"), children.toArray(AsslElement[]::new));
    }
    static AsslElement keyref(String joinType) {
        var attrs = new HashMap<QName, String>();
        attrs.put(a("name"), "SalesCustomer"); attrs.put(a("refer"), "tns:CustomerPk"); attrs.put(new QName(XMLNS, "tns"), "urn:sales");
        if (joinType != null) attrs.put(new QName(MSPROP, "JoinType"), joinType);
        return x("keyref", attrs,
            x("selector", Map.of(a("xpath"), ".//tns:Sales", new QName(XMLNS, "tns"), "urn:sales")),
            x("field", Map.of(a("xpath"), "tns:customer_id", new QName(XMLNS, "tns"), "urn:sales")));
    }
}
