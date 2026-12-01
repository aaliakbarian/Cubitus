package org.cubitus.server.model.security;

import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.*;
import static org.cubitus.server.model.security.ManagedCubePermission.Read;

/** Strict standard ASSL security definitions. Stable-ID resolution and persistence belong to Task 9. */
public final class AsslSecurityMapper {
    private final String issuer;
    public AsslSecurityMapper(String trustedIssuer) { new ManagedRoleMember(trustedIssuer, "validation"); issuer = trustedIssuer; }
    public sealed interface SecurityDefinition extends AsslCommandDispatcher.Definition permits RoleDefinition,
        DatabasePermissionDefinition, CubePermissionDefinition, DimensionPermissionDefinition, AttributePermissionDefinition {
        String id(); String name();
    }
    public record RoleDefinition(String id, String name, List<ManagedRoleMember> members) implements SecurityDefinition {
        public RoleDefinition { members = List.copyOf(members); }
    }
    public record DatabasePermissionDefinition(String id, String name, String roleId, boolean administer,
        boolean readDefinition, boolean process) implements SecurityDefinition { }
    public record CubePermissionDefinition(String id, String name, String roleId, Read read,
        List<DimensionPermissionDefinition> dimensions) implements SecurityDefinition {
        public CubePermissionDefinition { dimensions = List.copyOf(dimensions); }
    }
    public record DimensionPermissionDefinition(String id, String name, String roleId, String dimensionId,
        boolean cubeScoped, Read read, List<AttributePermissionDefinition> attributes) implements SecurityDefinition {
        public DimensionPermissionDefinition { attributes = List.copyOf(attributes); }
    }
    public record AttributePermissionDefinition(String id, String name, String attributeId, Read read,
        Optional<List<String>> allowedSet, Optional<List<String>> deniedSet, boolean visualTotals) implements SecurityDefinition {
        public AttributePermissionDefinition {
            allowedSet = allowedSet.map(List::copyOf); deniedSet = deniedSet.map(List::copyOf);
        }
    }
    public Map<AsslObjectType,AsslCommandDispatcher.DefinitionMapper> mappers() {
        Map<AsslObjectType,AsslCommandDispatcher.DefinitionMapper> result = new EnumMap<>(AsslObjectType.class);
        for (var type : List.of(AsslObjectType.ROLE, AsslObjectType.DATABASE_PERMISSION, AsslObjectType.CUBE_PERMISSION,
            AsslObjectType.DIMENSION_PERMISSION, AsslObjectType.CUBE_DIMENSION_PERMISSION, AsslObjectType.ATTRIBUTE_PERMISSION)) result.put(type, this::map);
        return Map.copyOf(result);
    }
    public SecurityDefinition map(AsslObjectType type, AsslElement element) {
        return switch (type) {
        case ROLE -> role(element);
        case DATABASE_PERMISSION -> database(element);
        case CUBE_PERMISSION -> cube(element);
        case DIMENSION_PERMISSION, CUBE_DIMENSION_PERMISSION -> dimension(element);
        case ATTRIBUTE_PERMISSION -> attribute(element);
        default -> throw ManagedRole.invalid();
        };
    }
    private RoleDefinition role(AsslElement element) {
        var fields = fields(element, "Role", "ID Name Members"); var members = new ArrayList<ManagedRoleMember>();
        for (var member : collection(fields, "Members", "Member")) {
            var values = fields(member, "Member", "Name"); members.add(new ManagedRoleMember(issuer, required(values, "Name")));
        }
        if (new HashSet<>(members).size() != members.size()) throw ManagedRole.invalid();
        String id = required(fields, "ID"); return new RoleDefinition(id, name(fields, id), members);
    }
    private DatabasePermissionDefinition database(AsslElement element) {
        var fields = fields(element, "DatabasePermission", "ID Name RoleID Administer ReadDefinition Process");
        String id = required(fields, "ID"); return new DatabasePermissionDefinition(id, name(fields, id), required(fields, "RoleID"),
            bool(fields, "Administer"), definition(fields), bool(fields, "Process"));
    }
    private CubePermissionDefinition cube(AsslElement element) {
        var fields = fields(element, "CubePermission", "ID Name RoleID Read ReadDefinition Process DimensionPermissions");
        rejectOperational(fields); List<DimensionPermissionDefinition> dimensions = new ArrayList<>();
        for (var child : collection(fields, "DimensionPermissions", "DimensionPermission")) {
            var dimension = dimension(child); if (!dimension.cubeScoped()) throw ManagedRole.invalid(); dimensions.add(dimension);
        }
        String id = required(fields, "ID"); return new CubePermissionDefinition(id, name(fields, id), required(fields, "RoleID"),
            read(fields, Read.NONE), dimensions);
    }
    private DimensionPermissionDefinition dimension(AsslElement element) {
        boolean cubeScoped = type(element).equals("CubeDimensionPermission");
        var fields = fields(element, "DimensionPermission", cubeScoped ? "ID Name CubeDimensionID Read AttributePermissions"
            : "ID Name RoleID Read ReadDefinition Process AttributePermissions");
        rejectOperational(fields); List<AttributePermissionDefinition> attributes = new ArrayList<>();
        for (var child : collection(fields, "AttributePermissions", "AttributePermission")) attributes.add(attribute(child));
        Read read = read(fields, Read.ALLOWED); if (read == Read.NONE && !attributes.isEmpty()) throw ManagedRole.invalid();
        String id = required(fields, "ID"); return new DimensionPermissionDefinition(id, name(fields, id),
            cubeScoped ? "" : required(fields, "RoleID"), cubeScoped ? required(fields, "CubeDimensionID") : "",
            cubeScoped, read, attributes);
    }
    private AttributePermissionDefinition attribute(AsslElement element) {
        var fields = fields(element, "AttributePermission", "ID Name AttributeID Read AllowedSet DeniedSet VisualTotals");
        var allowed = expression(fields, "AllowedSet"); var denied = expression(fields, "DeniedSet");
        Read read = read(fields, Read.ALLOWED); boolean totals = bool(fields, "VisualTotals");
        if (allowed.isPresent() && denied.isPresent() || read == Read.NONE && (allowed.isPresent() || denied.isPresent() || totals)) throw ManagedRole.invalid();
        String id = required(fields, "ID"); return new AttributePermissionDefinition(id, name(fields, id), required(fields, "AttributeID"), read, allowed, denied, totals);
    }
    private static Optional<List<String>> expression(Map<String,AsslElement> fields, String key) {
        return Optional.ofNullable(fields.get(key)).map(value -> StaticMemberSetParser.parse(scalar(value)));
    }
    private static Map<String,AsslElement> fields(AsslElement element, String local, String allowed) {
        check(element, local); if (!element.text().isBlank()) throw ManagedRole.invalid();
        Set<String> names = Set.of(allowed.split(" ")); Map<String,AsslElement> result = new HashMap<>();
        for (var child : element.children()) {
            String name = child.name().getLocalPart(); check(child, name);
            if (!names.contains(name) || result.put(name, child) != null) throw ManagedRole.invalid();
        }
        return result;
    }
    private static void check(AsslElement element, String local) {
        if (!AsslCommandParser.ENGINE_NAMESPACE.equals(element.name().getNamespaceURI()) || !local.equals(element.name().getLocalPart())) throw ManagedRole.invalid();
        for (var entry : element.attributes().entrySet()) {
            QName attribute = entry.getKey();
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attribute.getNamespaceURI())) continue;
            if (!attribute.equals(new QName(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type"))) throw ManagedRole.invalid();
            String type = type(element);
            if (!local.equals("DimensionPermission") || !(type.equals("DimensionPermission") || type.equals("CubeDimensionPermission"))) throw ManagedRole.invalid();
        }
    }
    private static String type(AsslElement element) {
        String lexical = element.attributes().get(new QName(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "type"));
        if (lexical == null) return element.name().getLocalPart();
        String[] parts = lexical.trim().split(":", -1); if (parts.length > 2 || Arrays.stream(parts).anyMatch(String::isEmpty)) throw ManagedRole.invalid();
        if (parts.length == 2 && !AsslCommandParser.ENGINE_NAMESPACE.equals(
            element.attributes().get(new QName(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, parts[0])))) throw ManagedRole.invalid();
        return parts[parts.length - 1];
    }
    private static List<AsslElement> collection(Map<String,AsslElement> fields, String name, String childName) {
        var collection = fields.get(name); if (collection == null) return List.of(); check(collection, name);
        if (!collection.text().isBlank()) throw ManagedRole.invalid(); Set<String> ids = new HashSet<>();
        for (var child : collection.children()) {
            check(child, childName); String id = child.children().stream().filter(c -> c.name().getLocalPart().equals("ID"))
                .map(AsslSecurityMapper::scalar).findFirst().orElse(null);
            if (id != null && !ids.add(id)) throw ManagedRole.invalid();
        }
        return collection.children();
    }
    private static String scalar(AsslElement value) {
        check(value, value.name().getLocalPart()); if (!value.children().isEmpty()) throw ManagedRole.invalid(); return value.text();
    }
    private static String required(Map<String,AsslElement> fields, String name) {
        var value = fields.get(name); if (value == null) throw ManagedRole.invalid(); String text = scalar(value); ManagedRole.text(text); return text;
    }
    private static String name(Map<String,AsslElement> fields, String id) { return fields.containsKey("Name") ? required(fields, "Name") : id; }
    private static String value(Map<String,AsslElement> fields, String name, String fallback) {
        return fields.containsKey(name) ? scalar(fields.get(name)) : fallback;
    }
    private static boolean bool(Map<String,AsslElement> fields, String name) {
        return switch (value(fields, name, "false")) { case "true", "1" -> true; case "false", "0" -> false; default -> throw ManagedRole.invalid(); };
    }
    private static boolean definition(Map<String,AsslElement> fields) {
        return switch (value(fields, "ReadDefinition", "None")) { case "Allowed" -> true; case "None" -> false; default -> throw ManagedRole.invalid(); };
    }
    private static Read read(Map<String,AsslElement> fields, Read fallback) {
        return switch (value(fields, "Read", fallback == Read.ALLOWED ? "Allowed" : "None")) {
        case "Allowed" -> Read.ALLOWED; case "None" -> Read.NONE; default -> throw ManagedRole.invalid(); };
    }
    private static void rejectOperational(Map<String,AsslElement> fields) {
        if (definition(fields) || bool(fields, "Process")) throw ManagedRole.invalid();
    }
}
