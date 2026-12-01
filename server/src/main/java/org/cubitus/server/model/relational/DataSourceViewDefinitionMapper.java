package org.cubitus.server.model.relational;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.AsslElement;
import org.cubitus.server.metadata.source.ManagedDataSource;

/** Strict physical DataSet XSD subset. No schema compilation, warehouse I/O, or SQL-expression parsing. */
public final class DataSourceViewDefinitionMapper {
    private static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final String MSDATA = "urn:schemas-microsoft-com:xml-msdata";
    private static final String MSPROP = "urn:schemas-microsoft-com:xml-msprop";
    private static final String XMLNS = XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
    private static final QName TYPE = new QName(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type");

    public ManagedDataSourceView map(UUID databaseId, UUID viewId, AsslElement definition, long version, List<ManagedDataSource> sources) {
        var fields = fields(definition, NS, "DataSourceView", Set.of("ID", "Name", "Description", "DataSourceID", "Schema"), Set.of());
        String sourceId = text(fields, "DataSourceID");
        List<ManagedDataSource> matching = sources.stream().filter(s -> databaseId.equals(s.databaseId()) && sourceId.equals(s.asslId())).toList();
        if (matching.size() != 1) throw invalid();
        UUID source = matching.get(0).id();
        AsslElement wrapper = required(fields.get("Schema"));
        shape(wrapper, NS, "Schema", Set.of());
        if (wrapper.children().size() != 1) throw invalid();
        AsslElement schema = wrapper.children().get(0);
        shape(schema, XSD, "schema", attrs("id targetNamespace elementFormDefault attributeFormDefault"));
        String targetNamespace = schema.attributes().getOrDefault(new QName("targetNamespace"), "");
        if (schema.children().size() != 1) throw invalid();
        AsslElement dataset = schema.children().get(0);
        shape(dataset, XSD, "element", union(attrs("name"), Set.of(new QName(MSDATA, "IsDataSet"), new QName(MSDATA, "UseCurrentLocale"))));
        if (!"true".equals(dataset.attributes().get(new QName(MSDATA, "IsDataSet")))) throw invalid();
        List<ManagedRelation> relations = new ArrayList<>();
        List<AsslElement> keyDefinitions = new ArrayList<>(), relationshipDefinitions = new ArrayList<>();
        boolean hasType = false;
        for (AsslElement child : dataset.children()) {
            if (!XSD.equals(child.name().getNamespaceURI())) throw invalid();
            switch (child.name().getLocalPart()) {
            case "complexType" -> {
                if (hasType) throw invalid(); hasType = true;
                shape(child, XSD, "complexType", Set.of());
                if (child.children().size() != 1) throw invalid();
                AsslElement collection = child.children().get(0);
                if (!Set.of("choice", "sequence").contains(collection.name().getLocalPart())) throw invalid();
                shape(collection, XSD, collection.name().getLocalPart(), attrs("minOccurs maxOccurs"));
                occurrence(collection, true);
                for (AsslElement table : collection.children()) relations.add(relation(viewId, source, table));
            }
            case "key", "unique" -> keyDefinitions.add(child);
            case "keyref" -> relationshipDefinitions.add(child);
            default -> throw invalid();
            }
        }
        if (!hasType) throw invalid();
        Map<String, ManagedRelation> byAsslId = new HashMap<>();
        for (ManagedRelation relation : relations) if (byAsslId.put(relation.asslId(), relation) != null) throw invalid();
        List<LogicalPrimaryKey> keys = new ArrayList<>(); Map<String, LogicalPrimaryKey> byKey = new HashMap<>();
        for (AsslElement element : keyDefinitions) {
            shape(element, XSD, element.name().getLocalPart(), union(attrs("name"), Set.of(new QName(MSDATA, "PrimaryKey"))));
            if (element.name().getLocalPart().equals("unique") && !"true".equals(element.attributes().get(new QName(MSDATA, "PrimaryKey")))) throw invalid();
            String name = attribute(element, "name");
            String[] selected = selection(element, targetNamespace);
            ManagedRelation relation = byAsslId.get(selected[0]); if (relation == null) throw invalid();
            var key = new LogicalPrimaryKey(stable(viewId, "key", name), name, relation.id(), selected[1]);
            if (byKey.put(name, key) != null) throw invalid(); keys.add(key);
        }
        List<InnerRelationship> relationships = new ArrayList<>();
        for (AsslElement element : relationshipDefinitions) {
            shape(element, XSD, "keyref", union(attrs("name refer"), Set.of(new QName(MSPROP, "JoinType"))));
            String kind = element.attributes().get(new QName(MSPROP, "JoinType"));
            if (kind != null && !kind.equals("Inner")) throw invalid();
            String name = attribute(element, "name");
            String keyName = reference(attribute(element, "refer"), element, targetNamespace);
            LogicalPrimaryKey key = byKey.get(keyName); if (key == null) throw invalid();
            String[] selected = selection(element, targetNamespace);
            ManagedRelation relation = byAsslId.get(selected[0]); if (relation == null) throw invalid();
            relationships.add(new InnerRelationship(stable(viewId, "relationship", name), name, relation.id(), selected[1], key.relationId(), key.column()));
        }
        var view = new ManagedDataSourceView(viewId, databaseId, text(fields, "ID"), text(fields, "Name"), source, version,
            relations, keys, relationships, List.of());
        new DataSourceViewValidator().validate(view, db -> sources).requireValid();
        return view;
    }

    /** Model adapters use this for fact/level/measure/key Sources before publication. */
    public ColumnBinding mapBinding(UUID id, String objectId, ColumnBinding.Usage usage, AsslElement source, ManagedDataSourceView view) {
        var fields = fields(source, NS, "Source", Set.of("DataSourceID", "DataSourceViewID", "TableID", "ColumnID"), Set.of(TYPE));
        String type = source.attributes().get(TYPE);
        if (type != null) {
            String expected = usage == ColumnBinding.Usage.FACT ? "TableBinding" : "ColumnBinding";
            if (!expected.equals(localQName(type))) throw invalid();
            int colon = type.indexOf(':');
            if (colon >= 0 && !NS.equals(source.attributes().get(new QName(XMLNS, type.substring(0, colon))))) throw invalid();
        }
        if (fields.containsKey("DataSourceID")) throw invalid(); // Direct-source bindings are outside the DSV subset.
        if (fields.containsKey("DataSourceViewID") && !view.asslId().equals(text(fields, "DataSourceViewID"))) throw invalid();
        String table = text(fields, "TableID");
        ManagedRelation relation = view.relations().stream().filter(r -> table.equals(r.asslId())).findFirst().orElseThrow(DataSourceViewDefinitionMapper::invalid);
        String column = usage == ColumnBinding.Usage.FACT ? null : text(fields, "ColumnID");
        if ((usage == ColumnBinding.Usage.FACT && fields.containsKey("ColumnID"))
            || (column != null && !relation.columns().contains(column))) throw invalid();
        return new ColumnBinding(id, objectId, usage, relation.id(), column);
    }

    private ManagedRelation relation(UUID view, UUID source, AsslElement element) {
        Set<QName> allowed = union(attrs("name minOccurs maxOccurs"), Set.of(new QName(MSPROP, "DbSchemaName"),
            new QName(MSPROP, "DbTableName"), new QName(MSPROP, "FriendlyName"), new QName(MSPROP, "TableType")));
        shape(element, XSD, "element", allowed); occurrence(element, true);
        String id = attribute(element, "name"), name = value(element.attributes().get(new QName(MSPROP, "DbTableName")));
        String schema = element.attributes().get(new QName(MSPROP, "DbSchemaName"));
        String alias = element.attributes().getOrDefault(new QName(MSPROP, "FriendlyName"), id);
        String type = element.attributes().getOrDefault(new QName(MSPROP, "TableType"), "Table");
        if (element.children().size() != 1) throw invalid();
        AsslElement complex = element.children().get(0); shape(complex, XSD, "complexType", Set.of());
        if (complex.children().size() != 1) throw invalid();
        AsslElement sequence = complex.children().get(0); shape(sequence, XSD, "sequence", Set.of());
        Set<String> columns = new HashSet<>();
        Map<String, String> columnTypes = new HashMap<>();
        for (AsslElement column : sequence.children()) {
            shape(column, XSD, "element", attrs("name type minOccurs maxOccurs nillable")); occurrence(column, false);
            if (!column.children().isEmpty() || !columns.add(attribute(column, "name"))) throw invalid();
            columnTypes.put(attribute(column, "name"), "string");
            String columnType = column.attributes().get(new QName("type"));
            if (columnType != null) {
                String local = localQName(columnType);
                int colon = columnType.indexOf(':');
                if (colon >= 0 && !XSD.equals(column.attributes().get(new QName(XMLNS, columnType.substring(0, colon))))) throw invalid();
                if (!Set.of("string", "boolean", "byte", "short", "int", "integer", "long", "unsignedByte", "unsignedShort", "unsignedInt",
                    "unsignedLong", "decimal", "float", "double", "date", "dateTime", "time", "duration", "base64Binary", "hexBinary").contains(local)) throw invalid();
                columnTypes.put(attribute(column, "name"), local);
            }
            String nillable = column.attributes().get(new QName("nillable"));
            if (nillable != null && !Set.of("true", "false", "0", "1").contains(nillable)) throw invalid();
        }
        UUID stable = stable(view, "relation", id);
        return switch (type) {
        case "Table" -> new PhysicalTable(stable, source, id, schema, name, alias, columns, columnTypes);
        case "View" -> new PhysicalView(stable, source, id, schema, name, alias, columns, columnTypes);
        default -> throw invalid();
        };
    }
    private static String[] selection(AsslElement key, String targetNamespace) {
        if (key.children().size() != 2) throw invalid(); // Explicitly rejects composite keys/relationships.
        AsslElement selector = key.children().get(0), field = key.children().get(1);
        shape(selector, XSD, "selector", attrs("xpath")); shape(field, XSD, "field", attrs("xpath"));
        if (!selector.children().isEmpty() || !field.children().isEmpty()) throw invalid();
        String path = attribute(selector, "xpath");
        if (path.startsWith(".//")) path = path.substring(3);
        return new String[] {reference(path, selector, targetNamespace), reference(attribute(field, "xpath"), field, targetNamespace)};
    }
    private static String reference(String value, AsslElement element, String targetNamespace) {
        String local = localQName(value);
        int colon = value.indexOf(':');
        if (colon >= 0 && !targetNamespace.equals(element.attributes().get(new QName(XMLNS, value.substring(0, colon))))) throw invalid();
        return local;
    }
    private static String localQName(String value) {
        if (!value.matches("[\\p{L}_][\\p{L}\\p{N}_.-]*(?::[\\p{L}_][\\p{L}\\p{N}_.-]*)?")) throw invalid();
        return value.substring(value.indexOf(':') + 1);
    }
    private static void occurrence(AsslElement element, boolean repeated) {
        String min = element.attributes().get(new QName("minOccurs")), max = element.attributes().get(new QName("maxOccurs"));
        if ((min != null && !Set.of("0", "1").contains(min))
            || (max != null && !max.equals("1") && !(repeated && max.equals("unbounded")))) throw invalid();
    }
    private static Map<String, AsslElement> fields(AsslElement element, String ns, String name, Set<String> allowed, Set<QName> attributes) {
        shape(element, ns, name, attributes); Map<String, AsslElement> fields = new HashMap<>();
        for (AsslElement child : element.children()) {
            String local = child.name().getLocalPart();
            if (!ns.equals(child.name().getNamespaceURI()) || !allowed.contains(local) || fields.put(local, child) != null) throw invalid();
            if (!local.equals("Schema")) {
                if (!child.attributes().isEmpty() || !child.children().isEmpty()) throw invalid();
            }
        }
        return fields;
    }
    private static void shape(AsslElement element, String ns, String name, Set<QName> attributes) {
        if (!ns.equals(element.name().getNamespaceURI()) || !name.equals(element.name().getLocalPart()) || !element.text().isBlank()
            || element.attributes().keySet().stream().anyMatch(a -> !XMLNS.equals(a.getNamespaceURI()) && !attributes.contains(a))) throw invalid();
    }
    private static Set<QName> attrs(String names) {
        Set<QName> result = new HashSet<>(); if (!names.isEmpty()) for (String name : names.split(" ")) result.add(new QName(name)); return result;
    }
    private static Set<QName> union(Set<QName> first, Set<QName> second) { Set<QName> result = new HashSet<>(first); result.addAll(second); return result; }
    private static String attribute(AsslElement element, String name) { return value(element.attributes().get(new QName(name))); }
    private static String text(Map<String, AsslElement> fields, String name) { return value(required(fields.get(name)).text()); }
    private static AsslElement required(AsslElement value) { if (value == null) throw invalid(); return value; }
    private static String value(String value) { if (value == null || value.isBlank()) throw invalid(); return value; }
    private static UUID stable(UUID view, String kind, String id) {
        return UUID.nameUUIDFromBytes((view + ":" + kind + ":" + id).getBytes(StandardCharsets.UTF_8));
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid or unsupported physical DataSourceView definition or binding");
    }
}
