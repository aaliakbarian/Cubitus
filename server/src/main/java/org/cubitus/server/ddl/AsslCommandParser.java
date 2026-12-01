package org.cubitus.server.ddl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.helpers.DefaultHandler;
import static org.cubitus.server.ddl.AsslParseException.Category.*;

/** Bounded, namespace-aware wire validation, before any authorization or storage access. */
public final class AsslCommandParser {
    public static final String ENGINE_NAMESPACE = "http://schemas.microsoft.com/analysisservices/2003/engine";
    public static final String XMLA_NAMESPACE = "urn:schemas-microsoft-com:xml-analysis";
    public static final int MAX_REQUEST_BYTES = 1_048_576;
    public static final int MAX_DEPTH = 64;
    public static final int MAX_ELEMENTS = 10_000;
    public static final int MAX_SCALAR_LENGTH = 65_536;
    // Add a documented variant here only when a supported client needs it.
    private static final Set<String> ENGINE_NAMESPACES = Set.of(ENGINE_NAMESPACE);
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final String MSDATA = "urn:schemas-microsoft-com:xml-msdata";
    private static final String MSPROP = "urn:schemas-microsoft-com:xml-msprop";
    private static final Map<String, Set<String>> CHILDREN = vocabulary();
    private static final Set<String> COLLECTIONS = words("DataSources DataSourceViews Dimensions Cubes MeasureGroups Measures "
        + "Attributes Hierarchies Levels Roles Members DatabasePermissions CubePermissions DimensionPermissions "
        + "CubeDimensionPermissions AttributePermissions KeyColumns");

    public AsslCommand parse(byte[] request) {
        if (request == null || request.length > MAX_REQUEST_BYTES) throw client("Request byte limit exceeded");
        try {
            // The inherited dependency graph includes a legacy Xerces provider without JAXP access controls.
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return parse(builder.parse(new ByteArrayInputStream(request)).getDocumentElement());
        } catch (AsslParseException failure) {
            throw failure;
        } catch (Exception failure) {
            throw client("Malformed or unsafe XMLA request");
        }
    }

    public AsslCommand parse(Element execute) {
        if (execute == null || execute.getOwnerDocument().getDoctype() != null) throw client("DTD is not supported");
        bound(execute, 1, new long[2]);
        requireName(execute, XMLA_NAMESPACE, "Execute");
        attributes(execute, Set.of());
        List<Element> executeChildren = elements(execute);
        if (executeChildren.size() != 2 || !named(executeChildren.get(0), XMLA_NAMESPACE, "Command")
            || !named(executeChildren.get(1), XMLA_NAMESPACE, "Properties")) throw client("Execute requires Command and Properties");
        Element wrapper = executeChildren.get(0);
        attributes(wrapper, Set.of());
        List<Element> commands = elements(wrapper);
        if (commands.size() != 1) throw client("Exactly one management command is required");
        properties(executeChildren.get(1));
        Element command = commands.get(0);
        String namespace = command.getNamespaceURI();
        if (namespace == null || !ENGINE_NAMESPACES.contains(namespace)) throw unsupported("Unsupported engine namespace");
        String kind = command.getLocalName();
        return switch (kind) {
        case "Create" -> {
            attributes(command, Set.of("AllowOverwrite"));
            Map<String, Element> children = children(command, namespace, Set.of("ParentObject", "ObjectDefinition"));
            Optional<AsslObjectPath> parent = Optional.ofNullable(children.get("ParentObject")).map(e -> path(e, namespace));
            AsslElement definition = definition(required(children, "ObjectDefinition"), namespace);
            AsslObjectType type = definitionType(definition, parent.map(p -> p.last().type()).orElse(null));
            String id = definitionId(definition);
            AsslObjectPath target = parent.map(p -> p.child(type, id)).orElseGet(() ->
                new AsslObjectPath(List.of(new AsslObjectPath.Segment(type, id))));
            if (target.databaseId().isEmpty()) throw unsupported("Server Role creation is unsupported");
            yield new AsslCommand.Create(namespace, target, parent, flag(command, "AllowOverwrite"), definition);
        }
        case "Alter" -> {
            attributes(command, Set.of("AllowCreate", "ObjectExpansion"));
            Map<String, Element> children = children(command, namespace, Set.of("Object", "ObjectDefinition"));
            AsslObjectPath target = path(required(children, "Object"), namespace);
            AsslElement definition = definition(required(children, "ObjectDefinition"), namespace);
            AsslObjectType parent = target.segments().size() == 1 ? null
                : target.segments().get(target.segments().size() - 2).type();
            if (definitionType(definition, parent) != target.last().type()
                || !definitionId(definition).equals(target.last().id())) throw client("Object and definition ID conflict");
            AsslCommand.ObjectExpansion expansion;
            try {
                expansion = command.hasAttribute("ObjectExpansion")
                    ? AsslCommand.ObjectExpansion.valueOf(command.getAttribute("ObjectExpansion"))
                    : AsslCommand.ObjectExpansion.ExpandFull;
            } catch (IllegalArgumentException failure) { throw unsupported("Unsupported ObjectExpansion"); }
            if (expansion == AsslCommand.ObjectExpansion.ObjectProperties) validatePropertiesExpansion(definition);
            boolean allowCreate = flag(command, "AllowCreate");
            if (target.databaseId().isEmpty()) validateServerRole(target, definition, allowCreate);
            yield new AsslCommand.Alter(namespace, target, allowCreate, expansion, definition);
        }
        case "Delete" -> {
            attributes(command, Set.of());
            Map<String, Element> children = children(command, namespace, Set.of("Object"));
            AsslObjectPath target = path(required(children, "Object"), namespace);
            if (target.databaseId().isEmpty()) throw unsupported("Server Role deletion is unsupported");
            yield new AsslCommand.Delete(namespace, target);
        }
        default -> throw unsupported("Unsupported management command");
        };
    }

    private static void properties(Element properties) {
        attributes(properties, Set.of());
        List<Element> lists = elements(properties);
        if (lists.size() != 1) throw client("Properties requires one PropertyList");
        requireName(lists.get(0), XMLA_NAMESPACE, "PropertyList");
        attributes(lists.get(0), Set.of());
        Map<String, Element> fields = children(lists.get(0), XMLA_NAMESPACE,
            Set.of("Catalog", "LocaleIdentifier", "Content", "Format", "ResponseMimeType"));
        for (Element field : fields.values()) { attributes(field, Set.of()); scalar(field); }
        if (fields.containsKey("ResponseMimeType") && !"text/xml".equals(scalar(fields.get("ResponseMimeType"))))
            throw unsupported("Management responses require SOAP");
    }

    private static AsslObjectPath path(Element wrapper, String namespace) {
        attributes(wrapper, Set.of());
        List<AsslObjectPath.Segment> segments = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element field : elements(wrapper)) {
            if (!namespace.equals(field.getNamespaceURI())) throw unsupported("Unsupported Object namespace");
            attributes(field, Set.of());
            if (!seen.add(field.getLocalName())) throw client("Duplicate Object identifier");
            AsslObjectType type = null;
            for (AsslObjectType candidate : AsslObjectType.values())
                if (candidate.pathName().equals(field.getLocalName())) type = candidate;
            if (type == null) throw unsupported("Unsupported Object identifier");
            if (type == AsslObjectType.CUBE_DIMENSION_PERMISSION)
                throw unsupported("Cube dimension permissions require standard DimensionPermissionID");
            String id = scalar(field);
            segments.add(new AsslObjectPath.Segment(type, id));
        }
        return new AsslObjectPath(segments);
    }

    private static AsslElement definition(Element wrapper, String namespace) {
        attributes(wrapper, Set.of());
        List<Element> roots = elements(wrapper);
        if (roots.size() != 1) throw client("ObjectDefinition requires exactly one object");
        return copy(roots.get(0), namespace, false);
    }

    private static AsslElement copy(Element element, String namespace, boolean schema) {
        String local = element.getLocalName();
        boolean xsd = schema && XSD.equals(element.getNamespaceURI());
        if (!namespace.equals(element.getNamespaceURI()) && !xsd) throw unsupported("Unsupported definition namespace");
        Set<String> allowed = CHILDREN.get((xsd ? "xsd:" : "") + local);
        if (allowed == null) throw unsupported("Unsupported definition property or object");
        Map<QName, String> attrs = definitionAttributes(element, xsd);
        List<AsslElement> children = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> identities = new HashSet<>();
        for (Element child : elements(element)) {
            String name = child.getLocalName();
            if (!allowed.contains(name)) throw unsupported("Unsupported child definition property");
            if (!xsd && !COLLECTIONS.contains(local) && !seen.add(name)) throw client("Duplicate definition property or ID");
            AsslElement copied = copy(child, namespace, schema || "Schema".equals(local));
            if (COLLECTIONS.contains(local)) {
                Optional<String> id = copied.children().stream().filter(e -> "ID".equals(e.name().getLocalPart()))
                    .map(AsslElement::text).findFirst();
                if (id.isPresent() && !identities.add(name + "\u0000" + id.get())) throw client("Duplicate child ID");
            }
            children.add(copied);
        }
        String text = directText(element);
        if (!allowed.isEmpty()) {
            if (!text.isBlank()) throw client("Container cannot contain scalar text");
            text = "";
        }
        AsslElement result = new AsslElement(new QName(element.getNamespaceURI(), local), attrs, text, children);
        if (isObject(local) && !xsd && !isMeasureGroupReference(element)) definitionId(result);
        return result;
    }

    private static boolean isMeasureGroupReference(Element element) {
        return "Dimension".equals(element.getLocalName())
                && ancestors(element, "Dimensions", "MeasureGroup")
            || "Attribute".equals(element.getLocalName())
                && ancestors(element, "Attributes", "Dimension", "Dimensions", "MeasureGroup");
    }

    private static boolean ancestors(Element element, String... names) {
        Node current = element.getParentNode();
        for (String name : names) {
            if (!(current instanceof Element ancestor) || !name.equals(ancestor.getLocalName())) return false;
            current = current.getParentNode();
        }
        return true;
    }

    private static Map<QName, String> definitionAttributes(Element element, boolean xsd) {
        Map<QName, String> result = new LinkedHashMap<>();
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Node attr = element.getAttributes().item(i);
            String ns = attr.getNamespaceURI() == null ? "" : attr.getNamespaceURI();
            String local = attr.getLocalName() == null ? attr.getNodeName() : attr.getLocalName();
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(ns)) {
                result.put(new QName(ns, local), attr.getNodeValue());
                continue;
            }
            boolean type = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI.equals(ns) && "type".equals(local);
            if (!type && !(xsd && ((ns.isEmpty() && words("id name type ref minOccurs maxOccurs nillable "
                + "use default fixed targetNamespace elementFormDefault attributeFormDefault refer xpath "
                + "namespace processContents").contains(local)) || MSDATA.equals(ns) || MSPROP.equals(ns))))
                throw unsupported("Unsupported definition attribute");
            result.put(new QName(ns, local), attr.getNodeValue());
            if (type) {
                QName resolved = supportedBindingType(element, attr.getNodeValue());
                if (!resolved.getPrefix().isEmpty()) {
                    result.put(new QName(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, resolved.getPrefix()),
                        resolved.getNamespaceURI());
                }
            } else if (xsd && ns.isEmpty() && Set.of("type", "ref", "refer", "xpath").contains(local)) {
                String value = attr.getNodeValue();
                if (local.equals("xpath") && value.startsWith(".//")) value = value.substring(3);
                int colon = value.indexOf(':');
                if (colon > 0) {
                    String prefix = value.substring(0, colon);
                    String uri = element.lookupNamespaceURI(prefix);
                    if (uri == null) throw client("Unbound qualified attribute value");
                    result.put(new QName(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, prefix), uri);
                }
            }
        }
        return result;
    }

    private static QName supportedBindingType(Element element, String lexical) {
        String value = lexical.trim();
        int colon = value.indexOf(':');
        if (colon == 0 || colon == value.length() - 1 || colon != value.lastIndexOf(':'))
            throw client("Malformed xsi:type QName");
        String prefix = colon < 0 ? "" : value.substring(0, colon);
        String namespace = element.lookupNamespaceURI(prefix.isEmpty() ? null : prefix);
        if (!prefix.isEmpty() && namespace == null) throw client("Unbound xsi:type prefix");
        try {
            // DOM validates XML NCNames (including Unicode). The temporary node is never attached or retained.
            element.getOwnerDocument().createElementNS(namespace, value);
        } catch (org.w3c.dom.DOMException invalid) {
            throw client("Malformed xsi:type QName");
        }
        String local = colon < 0 ? value : value.substring(colon + 1);
        if (namespace == null || !ENGINE_NAMESPACES.contains(namespace)) throw unsupported("Unsupported xsi:type namespace");
        if ("DataSource".equals(element.getLocalName()) && namespace.equals(element.getNamespaceURI())
            && "RelationalDataSource".equals(local)) {
            return new QName(namespace, local, prefix);
        }
        // A standalone permission definition is checked against its typed ParentObject/Object below.
        if ("DimensionPermission".equals(element.getLocalName()) && namespace.equals(element.getNamespaceURI())
            && ("DimensionPermission".equals(local) || "CubeDimensionPermission".equals(local))
            && element.getParentNode() instanceof Element wrapper && "ObjectDefinition".equals(wrapper.getLocalName())
            && namespace.equals(wrapper.getNamespaceURI())) {
            return new QName(namespace, local, prefix);
        }
        if ("DimensionPermission".equals(element.getLocalName()) && namespace.equals(element.getNamespaceURI())
            && ("DimensionPermission".equals(local) || "CubeDimensionPermission".equals(local))
            && element.getParentNode() instanceof Element collection
            && "DimensionPermissions".equals(collection.getLocalName()) && namespace.equals(collection.getNamespaceURI())
            && collection.getParentNode() instanceof Element owner && namespace.equals(owner.getNamespaceURI())
            && ("DimensionPermission".equals(local) && "Dimension".equals(owner.getLocalName())
                || "CubeDimensionPermission".equals(local) && "CubePermission".equals(owner.getLocalName()))) {
            return new QName(namespace, local, prefix);
        }
        if (!"Source".equals(element.getLocalName()) || !namespace.equals(element.getNamespaceURI())
            || !(element.getParentNode() instanceof Element host) || !namespace.equals(host.getNamespaceURI()))
            throw unsupported("Unsupported xsi:type host");
        String supported = switch (host.getLocalName()) {
        case "KeyColumn", "NameColumn", "ValueColumn", "Measure" -> "ColumnBinding";
        case "MeasureGroup" -> "TableBinding";
        default -> "";
        };
        if (!local.equals(supported)) throw unsupported("Unsupported xsi:type binding or applicability");
        return new QName(namespace, local, prefix);
    }

    private static boolean isObject(String name) {
        for (AsslObjectType type : AsslObjectType.values()) if (type.elementName().equals(name)) return true;
        return false;
    }
    private static AsslObjectType definitionType(AsslElement definition, AsslObjectType parent) {
        if ("DimensionPermission".equals(definition.name().getLocalPart())) {
            String type = definition.attributes().get(new QName(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type"));
            String lexical = type == null ? "" : type.trim();
            boolean cubeType = lexical.substring(lexical.indexOf(':') + 1).equals("CubeDimensionPermission");
            if (cubeType != (parent == AsslObjectType.CUBE_PERMISSION))
                throw unsupported("Dimension permission type does not match its parent");
        }
        for (AsslObjectType type : AsslObjectType.values())
            if (type.elementName().equals(definition.name().getLocalPart()) && type.acceptsParent(parent)) return type;
        if (isObject(definition.name().getLocalPart())) throw client("Invalid ParentObject for definition");
        throw unsupported("Unsupported ObjectDefinition type");
    }
    private static String definitionId(AsslElement definition) {
        String id = definition.children().stream().filter(e -> "ID".equals(e.name().getLocalPart()))
            .map(AsslElement::text).findFirst().orElse("");
        if (id.isBlank()) throw client("Definition ID is required");
        return id;
    }
    private static void validateServerRole(AsslObjectPath target, AsslElement definition, boolean allowCreate) {
        if (target.last().type() != AsslObjectType.ROLE || !"Administrators".equals(target.last().id()) || allowCreate)
            throw unsupported("Only existing fixed server Role membership can be altered");
        for (AsslElement child : definition.children()) {
            if (!Set.of("ID", "Name", "Members").contains(child.name().getLocalPart()))
                throw unsupported("Fixed server Role properties are immutable");
            if ("Name".equals(child.name().getLocalPart()) && !"Administrators".equals(child.text()))
                throw client("Fixed server Role Name is immutable");
        }
        if (definition.children().stream().noneMatch(e -> "Name".equals(e.name().getLocalPart())))
            throw client("Fixed server Role Name is required");
        if (definition.children().stream().noneMatch(e -> "Members".equals(e.name().getLocalPart())))
            throw client("Fixed server Role Members are required");
    }
    private static void validatePropertiesExpansion(AsslElement definition) {
        // ObjectProperties includes minor objects; it cannot replace subordinate major objects.
        Set<String> majorCollections = switch (definition.name().getLocalPart()) {
        case "Database" -> Set.of("DataSources", "DataSourceViews", "Dimensions", "Cubes", "Roles");
        case "Cube" -> Set.of("MeasureGroups");
        default -> Set.of();
        };
        if (definition.children().stream().anyMatch(child -> majorCollections.contains(child.name().getLocalPart())))
            throw unsupported("ObjectProperties cannot contain subordinate major objects");
    }

    private static void bound(Element element, int depth, long[] budget) {
        if (depth > MAX_DEPTH || ++budget[0] > MAX_ELEMENTS) throw client("XML tree limit exceeded");
        budget[1] += element.getTagName().length() * 2L + 5;
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Node attribute = element.getAttributes().item(i);
            addBytes(attribute.getNodeName(), budget);
            addBytes(attribute.getNodeValue(), budget);
        }
        int textLength = 0;
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) bound(child, depth + 1, budget);
            else if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                textLength += node.getNodeValue().length();
                if (textLength > MAX_SCALAR_LENGTH) throw client("Scalar length limit exceeded");
                addBytes(node.getNodeValue(), budget);
            } else if (node.getNodeType() == Node.COMMENT_NODE) {
                addBytes(node.getNodeValue(), budget);
            } else if (node.getNodeType() == Node.ENTITY_REFERENCE_NODE || node.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE)
                throw client("Entities and processing instructions are unsupported");
        }
        if (budget[1] > MAX_REQUEST_BYTES) throw client("Request byte limit exceeded");
    }
    private static void addBytes(String value, long[] budget) {
        if (value.length() > MAX_SCALAR_LENGTH) throw client("Scalar length limit exceeded");
        budget[1] += value.getBytes(StandardCharsets.UTF_8).length;
        if (budget[1] > MAX_REQUEST_BYTES) throw client("Request byte limit exceeded");
    }
    private static List<Element> elements(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) result.add(element);
            else if ((node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE)
                && !node.getNodeValue().isBlank()) {
                // A scalar may contain text; container validation below rejects it when children are expected.
                if (hasElementChild(parent)) throw client("Mixed XMLA content is unsupported");
            }
        }
        return result;
    }
    private static boolean hasElementChild(Element parent) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) if (node instanceof Element) return true;
        return false;
    }
    private static String directText(Element element) {
        StringBuilder result = new StringBuilder();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) result.append(node.getNodeValue());
        return result.toString();
    }
    private static String scalar(Element element) {
        if (!elements(element).isEmpty()) throw client("Scalar property has child elements");
        return directText(element);
    }
    private static Map<String, Element> children(Element parent, String namespace, Set<String> allowed) {
        Map<String, Element> result = new HashMap<>();
        if (!directText(parent).isBlank()) throw client("Container cannot contain scalar text");
        for (Element child : elements(parent)) {
            if (!namespace.equals(child.getNamespaceURI()) || !allowed.contains(child.getLocalName()))
                throw unsupported("Unsupported child element or namespace");
            if (result.put(child.getLocalName(), child) != null) throw client("Duplicate command child");
        }
        return result;
    }
    private static Element required(Map<String, Element> fields, String name) {
        Element field = fields.get(name);
        if (field == null) throw client("Required " + name + " is missing");
        return field;
    }
    private static void attributes(Element element, Set<String> allowed) {
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Node attr = element.getAttributes().item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) continue;
            if (attr.getNamespaceURI() != null || !allowed.contains(attr.getNodeName())) throw unsupported("Unsupported command attribute");
        }
    }
    private static boolean flag(Element command, String name) {
        if (!command.hasAttribute(name)) return false;
        return switch (command.getAttribute(name)) {
        case "true", "1" -> true;
        case "false", "0" -> false;
        default -> throw client("Invalid boolean flag");
        };
    }
    private static void requireName(Element element, String namespace, String local) {
        if (!named(element, namespace, local)) throw client("Expected namespace-qualified " + local);
    }
    private static boolean named(Element element, String namespace, String local) {
        return namespace.equals(element.getNamespaceURI()) && local.equals(element.getLocalName());
    }
    private static AsslParseException client(String message) { return new AsslParseException(CLIENT, message); }
    private static AsslParseException unsupported(String message) { return new AsslParseException(UNSUPPORTED_FEATURE, message); }
    private static Set<String> words(String value) { return value.isEmpty() ? Set.of() : Set.of(value.split(" ")); }
    private static Map<String, Set<String>> vocabulary() {
        Map<String, Set<String>> result = new HashMap<>();
        String[][] rules = {
            {"Database", "ID Name Description DataSources DataSourceViews Dimensions Cubes Roles DatabasePermissions"},
            {"DataSources", "DataSource"}, {"DataSource", "ID Name Description ConnectionString ImpersonationInfo Timeout"},
            {"ImpersonationInfo", "ImpersonationMode Account Password"},
            {"DataSourceViews", "DataSourceView"}, {"DataSourceView", "ID Name Description DataSourceID Schema"},
            {"Schema", "schema"},
            {"Dimensions", "Dimension"}, {"Dimension", "ID Name Description Type DataSourceViewID DimensionID CubeDimensionID Attributes Hierarchies DimensionPermissions"},
            {"Attributes", "Attribute"}, {"Attribute", "ID Name Description Type Usage AttributeID KeyColumns NameColumn ValueColumn OrderBy OrderByAttributeID AttributeHierarchyEnabled AttributeHierarchyVisible"},
            {"Hierarchies", "Hierarchy"}, {"Hierarchy", "ID Name Description Levels AllMemberName"},
            {"Levels", "Level"}, {"Level", "ID Name Description SourceAttributeID HideMemberIf"},
            {"KeyColumns", "KeyColumn"}, {"KeyColumn", "DataType DataSize Source NullProcessing"},
            {"NameColumn", "DataType DataSize Source NullProcessing"}, {"ValueColumn", "DataType DataSize Source NullProcessing"},
            {"Source", "DataSourceID DataSourceViewID TableID ColumnID"},
            {"Cubes", "Cube"}, {"Cube", "ID Name Description DataSourceViewID Dimensions MeasureGroups CubePermissions"},
            {"MeasureGroups", "MeasureGroup"}, {"MeasureGroup", "ID Name Description Measures Dimensions StorageMode DataSourceID DataSourceViewID Source"},
            {"Measures", "Measure"}, {"Measure", "ID Name Description AggregateFunction DataType Source FormatString Visible"},
            {"Roles", "Role"}, {"Role", "ID Name Description Members"}, {"Members", "Member"}, {"Member", "Name"},
            {"DatabasePermissions", "DatabasePermission"}, {"DatabasePermission", "ID Name RoleID Administer ReadDefinition Process"},
            {"CubePermissions", "CubePermission"}, {"CubePermission", "ID Name RoleID Read ReadDefinition Process CubeDimensionPermissions DimensionPermissions"},
            {"DimensionPermissions", "DimensionPermission"}, {"DimensionPermission", "ID Name RoleID CubeDimensionID Read ReadDefinition Process AttributePermissions"},
            {"CubeDimensionPermissions", "CubeDimensionPermission"}, {"CubeDimensionPermission", "ID Name CubeDimensionID Read AttributePermissions"},
            {"AttributePermissions", "AttributePermission"}, {"AttributePermission", "ID Name AttributeID Read AllowedSet DeniedSet VisualTotals"},
            {"xsd:schema", "element annotation"}, {"xsd:element", "complexType annotation key keyref unique"},
            {"xsd:complexType", "sequence choice attribute annotation"}, {"xsd:sequence", "element choice"},
            {"xsd:choice", "element"}, {"xsd:attribute", "annotation"}, {"xsd:key", "selector field"},
            {"xsd:keyref", "selector field"}, {"xsd:unique", "selector field"}, {"xsd:selector", ""},
            {"xsd:field", ""}, {"xsd:annotation", "appinfo documentation"}, {"xsd:appinfo", ""}, {"xsd:documentation", ""}
        };
        for (String[] rule : rules) result.put(rule[0], words(rule[1]));
        for (String leaf : words("ID Name Description ConnectionString Timeout ImpersonationMode Account Password DataSourceID "
            + "DataSourceViewID DimensionID Type Usage DataType DataSize NullProcessing OrderBy OrderByAttributeID "
            + "AttributeHierarchyEnabled AttributeHierarchyVisible AllMemberName SourceAttributeID HideMemberIf TableID "
            + "ColumnID StorageMode AggregateFunction FormatString Visible RoleID Administer ReadDefinition Process "
            + "Read CubeDimensionID AttributeID AllowedSet DeniedSet VisualTotals")) result.put(leaf, Set.of());
        return Map.copyOf(result);
    }
}
