package org.cubitus.server.xmla;

import java.io.StringWriter;
import java.util.*;
import javax.xml.stream.*;
import org.cubitus.server.authorization.ServerAdministrator;
import org.cubitus.server.ddl.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.security.*;

/** Serializes public managed metadata as namespace-qualified ASSL. */
public final class AsslMetadataSerializer {
    private static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";

    public String serialize(ManagedModel model, ManagedDiscoveryRequest request) {
        return serialize(model, List.of(), request);
    }
    public String serialize(ManagedModel model, List<ManagedRole> roles, ManagedDiscoveryRequest request) {
        Node root = node("Database", AsslObjectType.DATABASE, model.database().asslId(), model.database().name());
        Map<UUID, Node> dimensions = new HashMap<>(), cubes = new HashMap<>();
        for (ManagedDataSource source : model.sources()) {
            Node dataSource = node("DataSource", AsslObjectType.DATA_SOURCE, source.asslId(), source.name());
            dataSource.xsiType = "RelationalDataSource";
            StringBuilder connection = new StringBuilder("JdbcUrl=").append(source.jdbcUrl())
                .append(";JdbcDriver=").append(source.driverClass());
            new TreeMap<>(source.properties()).forEach((key, value) -> {
                if (!key.equals("user")) connection.append(';').append(key).append('=').append(value);
            });
            dataSource.field("ConnectionString", connection.toString());
            root.add("DataSources", dataSource);
        }
        for (ManagedDataSourceView dsv : model.dataSourceViews()) {
            Node d = node("DataSourceView", AsslObjectType.DATA_SOURCE_VIEW, dsv.asslId(), dsv.name());
            d.field("DataSourceID", model.sources().stream().filter(s -> s.id().equals(dsv.dataSourceId()))
                .map(ManagedDataSource::asslId).findFirst().orElseThrow(AsslMetadataSerializer::missing));
            d.childComplex.add(w -> schema(w, dsv)); root.add("DataSourceViews", d);
        }
        for (ManagedDimension dimension : model.dimensions()) {
            Node d = node("Dimension", AsslObjectType.DIMENSION, dimension.asslId(), dimension.name());
            dimensions.put(dimension.id(), d);
            d.field("DataSourceViewID", view(model, dimension.dataSourceViewId()).asslId());
            for (ManagedDimensionAttribute attribute : dimension.attributes()) {
                Node a = node("Attribute", AsslObjectType.DIMENSION_ATTRIBUTE, attribute.asslId(), attribute.name());
                ManagedDataSourceView dsv = view(model, dimension.dataSourceViewId());
                a.complex.add(w -> {
                    w.writeStartElement("", "KeyColumns", NS); w.writeStartElement("", "KeyColumn", NS);
                    text(w, "DataType", attribute.dataType()); binding(w, dsv, attribute.relationId(), attribute.keyColumn());
                    w.writeEndElement(); w.writeEndElement();
                    if (attribute.nameColumn() != null) {
                        w.writeStartElement("", "NameColumn", NS);
                        if (attribute.nameColumnDataType() != null) text(w, "DataType", attribute.nameColumnDataType());
                        binding(w, dsv, attribute.relationId(), attribute.nameColumn()); w.writeEndElement();
                    }
                });
                d.add("Attributes", a);
            }
            for (ManagedHierarchy hierarchy : dimension.hierarchies()) {
                Node h = node("Hierarchy", AsslObjectType.HIERARCHY, hierarchy.asslId(), hierarchy.name());
                if (hierarchy.hasAll()) h.field("AllMemberName", hierarchy.allMemberName());
                for (ManagedLevel level : hierarchy.levels()) {
                    Node l = node("Level", AsslObjectType.LEVEL, level.asslId(), level.name());
                    l.field("SourceAttributeID", dimension.attributes().stream().filter(a -> a.id().equals(level.attributeId()))
                        .map(ManagedDimensionAttribute::asslId).findFirst().orElseThrow(AsslMetadataSerializer::missing));
                    h.add("Levels", l);
                }
                d.add("Hierarchies", h);
            }
            root.add("Dimensions", d);
        }
        for (ManagedCube cube : model.cubes()) {
            Node c = node("Cube", AsslObjectType.CUBE, cube.asslId(), cube.name());
            cubes.put(cube.id(), c);
            c.field("DataSourceViewID", view(model, cube.dataSourceViewId()).asslId());
            Map<String, ManagedDimensionUsage> usages = new TreeMap<>();
            for (ManagedMeasureGroup group : cube.measureGroups()) for (ManagedDimensionUsage usage : group.dimensionUsages()) {
                ManagedDimensionUsage old = usages.putIfAbsent(usage.asslId(), usage);
                if (old != null && (!old.dimensionId().equals(usage.dimensionId()) || !old.name().equals(usage.name()))) throw missing();
            }
            for (ManagedDimensionUsage usage : usages.values()) {
                ManagedDimension dimension = dimension(model, usage.dimensionId());
                Node d = node("Dimension", AsslObjectType.CUBE_DIMENSION, usage.asslId(), usage.name());
                d.field("DimensionID", dimension.asslId()); c.add("Dimensions", d);
            }
            for (ManagedMeasureGroup group : cube.measureGroups()) {
                Node g = node("MeasureGroup", AsslObjectType.MEASURE_GROUP, group.asslId(), group.name());
                ManagedDataSourceView dsv = view(model, group.dataSourceViewId());
                g.complex.add(w -> {
                    w.writeStartElement("", "Source", NS);
                    bindingType(w, "TableBinding");
                    text(w, "DataSourceID", model.sources().stream().filter(s -> s.id().equals(group.dataSourceId()))
                        .map(ManagedDataSource::asslId).findFirst().orElseThrow(AsslMetadataSerializer::missing));
                    text(w, "DataSourceViewID", dsv.asslId()); text(w, "TableID", relation(dsv, group.factRelationId()).asslId());
                    w.writeEndElement();
                });
                if (!group.dimensionUsages().isEmpty()) g.childComplex.add(w -> {
                    w.writeStartElement("", "Dimensions", NS);
                    for (ManagedDimensionUsage usage : group.dimensionUsages()) {
                        ManagedDimension dim = dimension(model, usage.dimensionId());
                        ManagedDimensionAttribute attribute = dim.attributes().stream()
                            .filter(a -> a.id().equals(usage.attributeId()))
                            .findFirst().orElseThrow(AsslMetadataSerializer::missing);
                        w.writeStartElement("", "Dimension", NS);
                        text(w, "CubeDimensionID", usage.asslId()); w.writeStartElement("", "Attributes", NS);
                        w.writeStartElement("", "Attribute", NS); text(w, "AttributeID", attribute.asslId());
                        w.writeStartElement("", "KeyColumns", NS); w.writeStartElement("", "KeyColumn", NS);
                        binding(w, dsv, group.factRelationId(), usage.foreignKey());
                        w.writeEndElement(); w.writeEndElement(); w.writeEndElement(); w.writeEndElement();
                        w.writeEndElement();
                    }
                    w.writeEndElement();
                });
                for (ManagedMeasure measure : group.measures()) {
                    Node m = node("Measure", AsslObjectType.MEASURE, measure.asslId(), measure.name());
                    m.field("AggregateFunction", switch (measure.aggregator()) {
                        case "sum" -> "Sum"; case "count" -> "Count"; case "min" -> "Min";
                        case "max" -> "Max"; case "avg" -> "Average"; case "distinct-count" -> "DistinctCount";
                        default -> throw new IllegalArgumentException("Unsupported aggregation");
                    });
                    m.field("DataType", measure.dataType());
                    if (measure.formatString() != null) m.field("FormatString", measure.formatString());
                    m.complex.add(w -> binding(w, dsv, measure.relationId(), measure.column()));
                    g.add("Measures", m);
                }
                c.add("MeasureGroups", g);
            }
            root.add("Cubes", c);
        }
        for (ManagedRole role : roles.stream().sorted(Comparator.comparing(ManagedRole::asslId)).toList()) {
            Node r = node("Role", AsslObjectType.ROLE, role.asslId(), role.name());
            if (!role.members().isEmpty()) r.childComplex.add(w -> {
                w.writeStartElement("", "Members", NS);
                for (ManagedRoleMember member : role.members()) {
                    w.writeStartElement("", "Member", NS); text(w, "Name", member.subject()); w.writeEndElement();
                }
                w.writeEndElement();
            });
            root.add("Roles", r);
            role.databasePermission().ifPresent(permission -> {
                Node p = node("DatabasePermission", AsslObjectType.DATABASE_PERMISSION, permission.asslId(), permission.name());
                p.field("RoleID", role.asslId()); p.field("Administer", Boolean.toString(permission.administer()));
                p.field("ReadDefinition", permission.readDefinition() ? "Allowed" : "None");
                p.field("Process", Boolean.toString(permission.process())); root.add("DatabasePermissions", p);
            });
            for (ManagedCubePermission permission : role.cubePermissions()) {
                Node c = Objects.requireNonNull(cubes.get(permission.cubeId()), "Missing cube");
                Node p = node("CubePermission", AsslObjectType.CUBE_PERMISSION, permission.asslId(), permission.name());
                p.field("RoleID", role.asslId()); p.field("Read", read(permission.read()));
                for (ManagedDimensionPermission dim : permission.dimensions())
                    p.add("DimensionPermissions", dimensionPermission(model, role, dim, true));
                c.add("CubePermissions", p);
            }
            for (ManagedDimensionPermission permission : role.dimensionPermissions()) {
                Node d = Objects.requireNonNull(dimensions.get(permission.dimensionId()), "Missing dimension");
                d.add("DimensionPermissions", dimensionPermission(model, role, permission, false));
            }
        }
        Node selected = root;
        var segments = request.target().segments();
        if (!segments.get(0).id().equals(root.id) || segments.get(0).type() != root.type) throw new ManagedDiscoveryClientException();
        for (int i = 1; i < segments.size(); i++) {
            AsslObjectPath.Segment segment = segments.get(i);
            selected = selected.groups.values().stream().flatMap(List::stream)
                .filter(n -> (n.type == segment.type()
                    || n.type == AsslObjectType.CUBE_DIMENSION_PERMISSION && segment.type() == AsslObjectType.DIMENSION_PERMISSION)
                    && n.id.equals(segment.id())).findFirst().orElseThrow(ManagedDiscoveryClientException::new);
        }
        if (request.expansion() == ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY) return reference(segments);
        return document(selected, request.expansion());
    }
    private static String document(Node selected, ManagedDiscoveryRequest.Expansion expansion) {
        int depth = switch (expansion) {
            case REFERENCE_ONLY -> -1; case OBJECT_PROPERTIES -> 0; case EXPAND_OBJECT -> 1; case EXPAND_FULL -> Integer.MAX_VALUE;
        };
        try {
            StringWriter output = new StringWriter();
            XMLStreamWriter writer = XMLOutputFactory.newFactory().createXMLStreamWriter(output);
            try {
                writer.writeStartDocument("UTF-8", "1.0");
                write(writer, selected, depth, true);
                writer.writeEndDocument();
            } finally { writer.close(); }
            return output.toString();
        } catch (XMLStreamException e) { throw new IllegalStateException("Cannot serialize managed metadata", e); }
    }
    public String serializeAdministrators(List<ServerAdministrator> administrators, ManagedDiscoveryRequest request) {
        if (request.target().segments().size() != 1 || request.target().last().type() != AsslObjectType.ROLE
            || !request.target().last().id().equals("Administrators")) throw new ManagedDiscoveryClientException();
        Node role = node("Role", AsslObjectType.ROLE, "Administrators", "Administrators");
        if (!administrators.isEmpty()) role.childComplex.add(w -> {
            w.writeStartElement("", "Members", NS);
            for (ServerAdministrator admin : administrators.stream()
                .sorted(Comparator.comparing((ServerAdministrator a) -> a.identity().issuer())
                    .thenComparing(a -> a.identity().subject())).toList()) {
                w.writeStartElement("", "Member", NS); text(w, "Name", admin.identity().subject()); w.writeEndElement();
            }
            w.writeEndElement();
        });
        if (request.expansion() == ManagedDiscoveryRequest.Expansion.REFERENCE_ONLY) return reference(request.target().segments());
        return document(role, request.expansion());
    }
    private static String reference(List<AsslObjectPath.Segment> path) {
        try {
            StringWriter output = new StringWriter(); XMLStreamWriter w = XMLOutputFactory.newFactory().createXMLStreamWriter(output);
            try {
                w.writeStartDocument("UTF-8", "1.0"); w.writeStartElement("", "Object", NS); w.writeDefaultNamespace(NS);
                for (var segment : path) text(w, segment.type().pathName(), segment.id());
                w.writeEndElement(); w.writeEndDocument();
            } finally { w.close(); }
            return output.toString();
        } catch (XMLStreamException e) { throw new IllegalStateException("Cannot serialize managed metadata", e); }
    }
    private static Node node(String tag, AsslObjectType type, String id, String name) { return new Node(tag, type, id, name); }
    private static Node dimensionPermission(ManagedModel model, ManagedRole role, ManagedDimensionPermission permission, boolean cubeScoped) {
        Node result = node("DimensionPermission", cubeScoped ? AsslObjectType.CUBE_DIMENSION_PERMISSION : AsslObjectType.DIMENSION_PERMISSION,
            permission.asslId(), permission.name());
        if (cubeScoped) {
            result.xsiType = "CubeDimensionPermission";
            String usage = model.cubes().stream().flatMap(c -> c.measureGroups().stream())
                .flatMap(g -> g.dimensionUsages().stream()).filter(u -> u.id().equals(permission.dimensionUsageId()))
                .map(ManagedDimensionUsage::asslId).findFirst().orElseThrow(AsslMetadataSerializer::missing);
            result.field("CubeDimensionID", usage);
        } else result.field("RoleID", role.asslId());
        result.field("Read", read(permission.read()));
        ManagedDimension dimension = dimension(model, permission.dimensionId());
        String sourceName = cubeScoped ? model.cubes().stream().flatMap(c -> c.measureGroups().stream())
            .flatMap(g -> g.dimensionUsages().stream()).filter(u -> u.id().equals(permission.dimensionUsageId()))
            .map(ManagedDimensionUsage::name).findFirst().orElseThrow(AsslMetadataSerializer::missing) : dimension.name();
        for (ManagedAttributePermission attribute : permission.attributes()) {
            Node a = node("AttributePermission", AsslObjectType.ATTRIBUTE_PERMISSION, attribute.asslId(), attribute.name());
            ManagedDimensionAttribute target = dimension.attributes().stream().filter(value -> value.id().equals(attribute.attributeId()))
                .findFirst().orElseThrow(AsslMetadataSerializer::missing);
            a.field("AttributeID", target.asslId());
            a.field("Read", read(attribute.read()));
            attribute.allowedSet().ifPresent(set -> a.field("AllowedSet", "{" + set.stream()
                .map(value -> MondrianSecurityCompiler.publicMember(attribute, sourceName, target.name(), value))
                .collect(java.util.stream.Collectors.joining(",")) + "}"));
            attribute.deniedSet().ifPresent(set -> a.field("DeniedSet", "{" + set.stream()
                .map(value -> MondrianSecurityCompiler.publicMember(attribute, sourceName, target.name(), value))
                .collect(java.util.stream.Collectors.joining(",")) + "}"));
            a.field("VisualTotals", Boolean.toString(attribute.visualTotals()));
            result.add("AttributePermissions", a);
        }
        return result;
    }
    private static String read(ManagedCubePermission.Read read) { return read == ManagedCubePermission.Read.ALLOWED ? "Allowed" : "None"; }
    private static ManagedDataSourceView view(ManagedModel model, UUID id) {
        return model.dataSourceViews().stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow(AsslMetadataSerializer::missing);
    }
    private static ManagedDimension dimension(ManagedModel model, UUID id) {
        return model.dimensions().stream().filter(d -> d.id().equals(id)).findFirst().orElseThrow(AsslMetadataSerializer::missing);
    }
    private static ManagedRelation relation(ManagedDataSourceView view, UUID id) {
        return view.relations().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(AsslMetadataSerializer::missing);
    }
    private static void binding(XMLStreamWriter w, ManagedDataSourceView view, UUID relation, String column) throws XMLStreamException {
        w.writeStartElement("", "Source", NS);
        bindingType(w, "ColumnBinding");
        text(w, "DataSourceViewID", view.asslId()); text(w, "TableID", relation(view, relation).asslId());
        text(w, "ColumnID", column); w.writeEndElement();
    }
    private static void bindingType(XMLStreamWriter w, String type) throws XMLStreamException {
        String xsi = "http://www.w3.org/2001/XMLSchema-instance";
        w.writeNamespace("xsi", xsi); w.writeAttribute("xsi", xsi, "type", type);
    }
    private static void schema(XMLStreamWriter w, ManagedDataSourceView dsv) throws XMLStreamException {
        String xsd = "http://www.w3.org/2001/XMLSchema", msdata = "urn:schemas-microsoft-com:xml-msdata";
        String msprop = "urn:schemas-microsoft-com:xml-msprop";
        w.writeStartElement("", "Schema", NS);
        w.writeStartElement("xsd", "schema", xsd); w.writeNamespace("xsd", xsd);
        w.writeNamespace("msdata", msdata); w.writeNamespace("msprop", msprop);
        w.writeStartElement("xsd", "element", xsd); w.writeAttribute("name", "DataSet");
        w.writeAttribute("msdata", msdata, "IsDataSet", "true");
        w.writeStartElement("xsd", "complexType", xsd); w.writeStartElement("xsd", "choice", xsd);
        w.writeAttribute("minOccurs", "0"); w.writeAttribute("maxOccurs", "unbounded");
        for (ManagedRelation relation : dsv.relations()) {
            w.writeStartElement("xsd", "element", xsd); w.writeAttribute("name", relation.asslId());
            if (relation.schema() != null) w.writeAttribute("msprop", msprop, "DbSchemaName", relation.schema());
            w.writeAttribute("msprop", msprop, "DbTableName", relation.name());
            w.writeAttribute("msprop", msprop, "FriendlyName", relation.alias());
            w.writeAttribute("msprop", msprop, "TableType", relation instanceof PhysicalView ? "View" : "Table");
            w.writeStartElement("xsd", "complexType", xsd); w.writeStartElement("xsd", "sequence", xsd);
            for (String column : new TreeSet<>(relation.columns())) {
                w.writeEmptyElement("xsd", "element", xsd); w.writeAttribute("name", column);
                w.writeAttribute("type", "xsd:" + relation.columnTypes().get(column));
            }
            w.writeEndElement(); w.writeEndElement(); w.writeEndElement();
        }
        w.writeEndElement(); w.writeEndElement();
        for (LogicalPrimaryKey key : dsv.primaryKeys()) {
            w.writeStartElement("xsd", "key", xsd); w.writeAttribute("name", key.asslId());
            w.writeEmptyElement("xsd", "selector", xsd); w.writeAttribute("xpath", ".//" + relation(dsv, key.relationId()).asslId());
            w.writeEmptyElement("xsd", "field", xsd); w.writeAttribute("xpath", key.column()); w.writeEndElement();
        }
        for (InnerRelationship relationship : dsv.relationships()) {
            var key = dsv.primaryKeys().stream().filter(k -> k.relationId().equals(relationship.rightRelationId())
                && k.column().equals(relationship.rightColumn())).findFirst().orElseThrow(AsslMetadataSerializer::missing);
            w.writeStartElement("xsd", "keyref", xsd); w.writeAttribute("name", relationship.asslId());
            w.writeAttribute("refer", key.asslId()); w.writeAttribute("msprop", msprop, "JoinType", "Inner");
            w.writeEmptyElement("xsd", "selector", xsd); w.writeAttribute("xpath", ".//" + relation(dsv, relationship.leftRelationId()).asslId());
            w.writeEmptyElement("xsd", "field", xsd); w.writeAttribute("xpath", relationship.leftColumn()); w.writeEndElement();
        }
        w.writeEndElement(); w.writeEndElement(); w.writeEndElement();
    }
    private static IllegalStateException missing() { return new IllegalStateException("Inconsistent managed metadata"); }
    private static void write(XMLStreamWriter w, Node node, int depth, boolean root) throws XMLStreamException {
        w.writeStartElement("", node.tag, NS);
        if (root) w.writeDefaultNamespace(NS);
        if (node.xsiType != null) {
            String xsi = "http://www.w3.org/2001/XMLSchema-instance";
            w.writeNamespace("xsi", xsi); w.writeAttribute("xsi", xsi, "type", node.xsiType);
        }
        text(w, "ID", node.id);
        if (depth >= 0) {
            text(w, "Name", node.name);
            for (var field : node.fields.entrySet()) text(w, field.getKey(), field.getValue());
            for (var complex : node.complex) complex.write(w);
            if (depth > 0) for (var complex : node.childComplex) complex.write(w);
            if (depth > 0) for (var group : node.groups.entrySet()) {
                if (group.getValue().isEmpty()) continue;
                w.writeStartElement("", group.getKey(), NS);
                for (Node child : group.getValue()) write(w, child, depth - 1, false);
                w.writeEndElement();
            }
        }
        w.writeEndElement();
    }
    private static void text(XMLStreamWriter w, String tag, String value) throws XMLStreamException {
        w.writeStartElement("", tag, NS); w.writeCharacters(value); w.writeEndElement();
    }
    private static final class Node {
        final String tag, id, name; final AsslObjectType type;
        String xsiType;
        final Map<String, String> fields = new LinkedHashMap<>();
        final Map<String, List<Node>> groups = new LinkedHashMap<>();
        final List<Complex> complex = new ArrayList<>();
        final List<Complex> childComplex = new ArrayList<>();
        Node(String tag, AsslObjectType type, String id, String name) {
            this.tag = tag; this.type = type; this.id = id; this.name = name;
        }
        void field(String name, String value) { fields.put(name, value); }
        void add(String group, Node child) { groups.computeIfAbsent(group, ignored -> new ArrayList<>()).add(child); }
    }
    @FunctionalInterface private interface Complex { void write(XMLStreamWriter writer) throws XMLStreamException; }
}
