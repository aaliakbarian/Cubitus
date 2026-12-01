package org.cubitus.server.model.security.jdbc;

import java.sql.*;
import java.util.*;
import java.util.function.*;
import org.cubitus.server.authorization.*;
import org.cubitus.server.metadata.jdbc.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.security.CatalogRoleResolver;

/** Extends the Task 3 Role/member/operational tables, with normalized public grant targets. */
public final class JdbcManagedSecurityRepository implements ManagedSecurityRepository {
    @Override public List<ManagedRole> load(Connection connection, UUID databaseId) throws SQLException {
        transaction(connection);
        if (new JdbcManagedDatabaseRepository().findById(connection, databaseId).isEmpty()) throw missing();
        List<Map<String,Object>> permissionRows = query(connection, "cubitus_security_permission", databaseId, row -> {
            Map<String,Object> values = new HashMap<>();
            for (String column : List.of("id", "role_id", "parent_id", "cube_id", "dimension_id", "usage_id", "attribute_id")) values.put(column, uuid(row, column));
            for (String column : List.of("kind", "assl_id", "name", "read_access", "source_dimension_name", "source_attribute_name"))
                values.put(column, row.getString(column));
            values.put("definition_version", row.getLong("definition_version"));
            for (String column : List.of("visual_totals", "allowed_present", "denied_present")) values.put(column, row.getBoolean(column)); return values;
        });
        List<Member> staticMembers = query(connection, "cubitus_security_member", databaseId, row ->
            new Member(uuid(row, "permission_id"), row.getString("set_kind"), row.getInt("ordinal"), row.getString("unique_name")));
        List<Membership> memberships = query(connection, "cubitus_role_member", databaseId, row ->
            new Membership(uuid(row, "role_id"), new ManagedRoleMember(row.getString("issuer"), row.getString("subject"))));
        Map<UUID,Set<OperationalPermission>> operational = new HashMap<>();
        query(connection, "cubitus_database_permission", databaseId, row -> {
            operational.computeIfAbsent(uuid(row, "role_id"), ignored -> EnumSet.noneOf(OperationalPermission.class))
                .add(OperationalPermission.valueOf(row.getString("permission"))); return Boolean.TRUE;
        });
        return query(connection, "cubitus_role", databaseId, row -> {
            UUID id = uuid(row, "id");
            var database = permissionRows.stream().filter(p -> id.equals(p.get("role_id")) && p.get("kind").equals("DATABASE"))
                .map(p -> new ManagedDatabasePermission(id(p), text(p, "assl_id"), text(p, "name"), version(p),
                    operational.getOrDefault(id, Set.of()).contains(OperationalPermission.ADMINISTER),
                    operational.getOrDefault(id, Set.of()).contains(OperationalPermission.READ_DEFINITION),
                    operational.getOrDefault(id, Set.of()).contains(OperationalPermission.PROCESS))).toList();
            if (database.size() > 1 || database.isEmpty() && !operational.getOrDefault(id, Set.of()).isEmpty()) throw invalid();
            var cubes = permissionRows.stream().filter(p -> id.equals(p.get("role_id")) && p.get("kind").equals("CUBE"))
                .map(p -> new ManagedCubePermission(id(p), text(p,"assl_id"), text(p,"name"), version(p), (UUID)p.get("cube_id"), read(p),
                    dimensions(permissionRows, staticMembers, id, id(p), false))).toList();
            return new ManagedRole(id, databaseId, row.getString("assl_id"), row.getString("name"), row.getLong("definition_version"),
                memberships.stream().filter(m -> id.equals(m.role())).map(Membership::identity).toList(), database.stream().findFirst(), cubes,
                dimensions(permissionRows, staticMembers, id, null, true));
        }).stream().sorted(Comparator.comparing(ManagedRole::asslId)).toList();
    }
    private static List<ManagedDimensionPermission> dimensions(List<Map<String,Object>> permissions, List<Member> members,
        UUID roleId, UUID parent, boolean global) {
        return permissions.stream().filter(p -> roleId.equals(p.get("role_id")) && p.get("kind").equals("DIMENSION")
            && Objects.equals(parent, p.get("parent_id")) && (p.get("usage_id") == null) == global).map(p -> {
                var attributes = permissions.stream().filter(a -> roleId.equals(a.get("role_id")) && a.get("kind").equals("ATTRIBUTE")
                    && id(p).equals(a.get("parent_id"))).map(a -> attribute(a, members)).toList();
                return new ManagedDimensionPermission(id(p), text(p,"assl_id"), text(p,"name"), version(p), (UUID)p.get("dimension_id"),
                    (UUID)p.get("usage_id"), read(p), attributes);
            }).toList();
    }
    private record Member(UUID permission, String kind, int ordinal, String name) { }
    private record Membership(UUID role, ManagedRoleMember identity) { }
    private static ManagedAttributePermission attribute(Map<String,Object> row, List<Member> members) {
        var allowed = memberSet(row, members, "ALLOWED"); var denied = memberSet(row, members, "DENIED");
        String dimension = text(row, "source_dimension_name"), attribute = text(row, "source_attribute_name");
        if ((dimension == null) != (attribute == null) || (allowed.isPresent() || denied.isPresent()) && dimension == null) throw invalid();
        var value = new ManagedAttributePermission(id(row), text(row,"assl_id"), text(row,"name"), version(row),
            (UUID)row.get("attribute_id"), read(row), allowed, denied, (Boolean)row.get("visual_totals"));
        return dimension == null ? value : value.bind(dimension, attribute);
    }
    private static Optional<List<String>> memberSet(Map<String,Object> permission, List<Member> members, String kind) {
        boolean present = (Boolean) permission.get(kind.equals("ALLOWED") ? "allowed_present" : "denied_present");
        List<String> names = members.stream().filter(m -> id(permission).equals(m.permission()) && kind.equals(m.kind()))
            .sorted(Comparator.comparingInt(Member::ordinal)).map(Member::name).toList();
        if (!present && !names.isEmpty()) throw invalid(); return present ? Optional.of(names) : Optional.empty();
    }
    @Override public long replace(Connection connection, UUID databaseId, long expectedSecurityVersion, List<ManagedRole> roles) throws SQLException {
        transaction(connection); var database = new JdbcManagedDatabaseRepository().lockById(connection, databaseId).orElseThrow(JdbcManagedSecurityRepository::missing);
        if (database.securityVersion() != expectedSecurityVersion) throw conflict();
        List<ManagedRole> replacement = roles.stream().sorted(Comparator.comparing(ManagedRole::asslId)).toList();
        for (var role : replacement) if (!databaseId.equals(role.databaseId())) throw invalid();
        List<ManagedRole> previous = load(connection, databaseId); if (previous.equals(replacement)) return expectedSecurityVersion;
        Map<UUID,Row> oldRows = rows(previous), nextRows = rows(replacement);
        var oldDefinitions = semanticDefinitions(previous); var nextDefinitions = semanticDefinitions(replacement);
        for (var next : nextRows.values()) {
            var old = oldRows.get(next.id());
            if (old == null) { if (next.version() != 0) throw invalid(); }
            else {
                if (old.table() != next.table()) throw invalid();
                for (var field : next.table().identity) if (!Objects.equals(old.value(field), next.value(field))) throw invalid();
                boolean changed = !Objects.equals(oldDefinitions.get(next.id()), nextDefinitions.get(next.id()));
                if (next.version() != old.version() + (changed ? 1 : 0)) throw invalid();
            }
        }
        for (var old : oldRows.values().stream().filter(r -> !nextRows.containsKey(r.id()))
            .sorted(Comparator.comparingInt((Row r) -> r.depth()).reversed()).toList())
            execute(connection, "DELETE FROM " + old.table().sql + " WHERE database_id = ? AND id = ?", databaseId, old.id());
        for (var next : nextRows.values()) {
            var old = oldRows.get(next.id()); if (next.equals(old)) continue;
            if (old == null) executeOne(connection, "INSERT INTO " + next.table().sql + " (" + next.table().columns + ") VALUES ("
                + String.join(", ", Collections.nCopies(next.values().size(), "?")) + ")", next.values().toArray());
            else {
                List<Object> values = new ArrayList<>(); List<String> assignments = new ArrayList<>();
                for (String column : next.table().fields()) if (!column.equals("id") && !column.equals("database_id")) {
                    assignments.add(column + " = ?"); values.add(next.value(column));
                }
                values.add(databaseId); values.add(next.id()); values.add(old.version());
                executeOne(connection, "UPDATE " + next.table().sql + " SET " + String.join(", ", assignments)
                    + " WHERE database_id = ? AND id = ? AND definition_version = ?", values.toArray());
            }
        }
        Map<UUID,ManagedRole> oldRoles = new HashMap<>(); previous.forEach(r -> oldRoles.put(r.id(), r));
        for (var role : replacement) {
            var old = oldRoles.get(role.id());
            if (old == null || !old.members().equals(role.members())) {
                execute(connection, "DELETE FROM cubitus_role_member WHERE database_id = ? AND role_id = ?", databaseId, role.id());
                for (var member : role.members()) executeOne(connection,
                    "INSERT INTO cubitus_role_member (database_id, role_id, issuer, subject) VALUES (?, ?, ?, ?)", databaseId, role.id(), member.issuer(), member.subject());
            }
            if (old == null || !old.databasePermission().equals(role.databasePermission())) {
                execute(connection, "DELETE FROM cubitus_database_permission WHERE database_id = ? AND role_id = ?", databaseId, role.id());
                if (role.databasePermission().isPresent()) {
                    var permission = role.databasePermission().orElseThrow();
                    if (permission.administer()) operation(connection, databaseId, role.id(), OperationalPermission.ADMINISTER);
                    if (permission.readDefinition()) operation(connection, databaseId, role.id(), OperationalPermission.READ_DEFINITION);
                    if (permission.process()) operation(connection, databaseId, role.id(), OperationalPermission.PROCESS);
                }
            }
        }
        for (var next : nextRows.values()) if (next.table() == Table.PERMISSION && next.value("kind").equals("ATTRIBUTE")) {
            var old = oldRows.get(next.id());
            if (old != null && Objects.equals(oldDefinitions.get(next.id()), nextDefinitions.get(next.id()))) continue;
            execute(connection, "DELETE FROM cubitus_security_member WHERE database_id = ? AND permission_id = ?", databaseId, next.id());
            var attribute = (ManagedAttributePermission) nextDefinitions.get(next.id());
            staticMembers(connection, databaseId, next.id(), "ALLOWED", attribute.allowedSet());
            staticMembers(connection, databaseId, next.id(), "DENIED", attribute.deniedSet());
        }
        long nextVersion = Math.addExact(expectedSecurityVersion, 1);
        executeOne(connection, "UPDATE cubitus_database SET security_version = ? WHERE id = ? AND security_version = ?",
            nextVersion, databaseId, expectedSecurityVersion); return nextVersion;
    }
    private static void operation(Connection c, UUID db, UUID role, OperationalPermission permission) throws SQLException {
        executeOne(c, "INSERT INTO cubitus_database_permission (database_id, role_id, permission) VALUES (?, ?, ?)", db, role, permission.name());
    }
    private static void staticMembers(Connection c, UUID db, UUID id, String kind, Optional<List<String>> members) throws SQLException {
        if (members.isEmpty()) return; int ordinal = 0;
        for (String member : members.orElseThrow()) executeOne(c,
            "INSERT INTO cubitus_security_member (database_id, permission_id, set_kind, ordinal, unique_name) VALUES (?, ?, ?, ?, ?)", db, id, kind, ordinal++, member);
    }
    /** One statement gives a coherent generation/membership/operational snapshot without any subject-only lookup. */
    public CatalogRoleResolver.AuthorizationSource authorizationSource(MetadataTransactionManager transactions) {
        Objects.requireNonNull(transactions);
        return (identity, databaseId, securityVersion) -> transactions.read(connection -> {
            List<String> names = new ArrayList<>(); Set<OperationalPermission> permissions = EnumSet.noneOf(OperationalPermission.class);
            try (var query = connection.prepareStatement("SELECT d.security_version, r.name, p.permission FROM cubitus_database d"
                + " JOIN cubitus_role r ON r.database_id = d.id JOIN cubitus_role_member m ON m.database_id = r.database_id AND m.role_id = r.id"
                + " LEFT JOIN cubitus_database_permission p ON p.database_id = r.database_id AND p.role_id = r.id"
                + " WHERE d.id = ? AND m.issuer = ? AND m.subject = ? ORDER BY r.assl_id, p.permission")) {
                query.setObject(1, databaseId); query.setString(2, identity.issuer()); query.setString(3, identity.subject());
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        if (rows.getLong("security_version") != securityVersion) throw conflict();
                        String name = rows.getString("name"); if (!names.contains(name)) names.add(name);
                        String permission = rows.getString("permission"); if (permission != null) permissions.add(OperationalPermission.valueOf(permission));
                    }
                }
            }
            return new CatalogRoleResolver.ResolvedAuthorization(identity, databaseId, securityVersion, names, permissions);
        });
    }
    private enum Table {
        ROLE("cubitus_role", "id, database_id, assl_id, name, definition_version", "id", "database_id", "assl_id"),
        PERMISSION("cubitus_security_permission", "id, database_id, role_id, parent_id, kind, assl_id, name, definition_version, cube_id, dimension_id, usage_id, attribute_id, read_access, visual_totals, allowed_present, denied_present, source_dimension_name, source_attribute_name",
            "id", "database_id", "role_id", "parent_id", "kind", "assl_id", "cube_id", "dimension_id", "usage_id", "attribute_id");
        final String sql, columns; final List<String> identity;
        Table(String sql, String columns, String... identity) { this.sql = sql; this.columns = columns; this.identity = List.of(identity); }
        List<String> fields() { return List.of(columns.split(", ")); }
    }
    private record Row(Table table, List<Object> values) {
        UUID id() { return (UUID)values.get(0); } Object value(String key) { return values.get(table.fields().indexOf(key)); }
        long version() { return (Long)value("definition_version"); }
        int depth() { return table == Table.ROLE ? 0 : switch ((String)value("kind")) { case "DATABASE", "CUBE" -> 1; case "DIMENSION" -> 2; default -> 3; }; }
    }
    private static Map<UUID,Row> rows(List<ManagedRole> roles) {
        Map<UUID,Row> rows = new LinkedHashMap<>(); Set<String> asslIds = new HashSet<>(), runtime = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> normalized = new HashSet<>();
        for (var role : roles) {
            if (!asslIds.add(role.asslId()) || !runtime.add(role.name()) || !normalized.add(mondrian.olap.Util.normalizeName(role.name()))) throw invalid();
            put(rows, Table.ROLE, role.id(), role.databaseId(), role.asslId(), role.name(), role.definitionVersion());
            role.databasePermission().ifPresent(p -> permission(rows, role, p.id(), null, "DATABASE", p.asslId(), p.name(), p.definitionVersion(),
                null, null, null, null, ManagedCubePermission.Read.NONE, false, false, false));
            Set<UUID> cubes = new HashSet<>(), dimensions = new HashSet<>();
            for (var cube : role.cubePermissions()) {
                if (!cubes.add(cube.cubeId())) throw invalid();
                permission(rows, role, cube.id(), null, "CUBE", cube.asslId(), cube.name(), cube.definitionVersion(), cube.cubeId(), null, null, null, cube.read(), false, false, false);
                for (var dimension : cube.dimensions()) dimension(rows, role, dimension, cube.id(), cube.cubeId());
            }
            for (var dimension : role.dimensionPermissions()) {
                if (!dimensions.add(dimension.dimensionId())) throw invalid(); dimension(rows, role, dimension, null, null);
            }
        }
        return rows;
    }
    private static void dimension(Map<UUID,Row> rows, ManagedRole role, ManagedDimensionPermission dimension, UUID parent, UUID cubeId) {
        permission(rows, role, dimension.id(), parent, "DIMENSION", dimension.asslId(), dimension.name(), dimension.definitionVersion(),
            cubeId, dimension.dimensionId(), dimension.dimensionUsageId(), null, dimension.read(), false, false, false);
        Set<UUID> attributes = new HashSet<>();
        for (var attribute : dimension.attributes()) {
            if (!attributes.add(attribute.attributeId())) throw invalid();
            if ((attribute.allowedSet().isPresent() || attribute.deniedSet().isPresent()) && attribute.binding().isEmpty()) throw invalid();
            permission(rows, role, attribute.id(), dimension.id(), "ATTRIBUTE", attribute.asslId(), attribute.name(), attribute.definitionVersion(),
                cubeId, dimension.dimensionId(), null, attribute.attributeId(), attribute.read(), attribute.visualTotals(),
                attribute.allowedSet().isPresent(), attribute.deniedSet().isPresent(), attribute.binding().orElse(null));
        }
    }
    private static void permission(Map<UUID,Row> rows, ManagedRole role, UUID id, UUID parent, String kind, String assl, String name,
        long version, UUID cube, UUID dimension, UUID usage, UUID attribute, ManagedCubePermission.Read read, boolean totals, boolean allowed, boolean denied) {
        permission(rows, role, id, parent, kind, assl, name, version, cube, dimension, usage, attribute, read, totals, allowed, denied, null);
    }
    private static void permission(Map<UUID,Row> rows, ManagedRole role, UUID id, UUID parent, String kind, String assl, String name,
        long version, UUID cube, UUID dimension, UUID usage, UUID attribute, ManagedCubePermission.Read read, boolean totals, boolean allowed, boolean denied,
        ManagedAttributePermission.Binding binding) {
        put(rows, Table.PERMISSION, id, role.databaseId(), role.id(), parent, kind, assl, name, version, cube, dimension, usage, attribute,
            read.name(), totals, allowed, denied, binding == null ? null : binding.dimensionName(), binding == null ? null : binding.attributeName());
    }
    private static void put(Map<UUID,Row> rows, Table table, Object... values) {
        var row = new Row(table, Collections.unmodifiableList(Arrays.asList(values))); if (rows.put(row.id(), row) != null) throw invalid();
    }
    /** Exclude version metadata recursively: child version manipulation must not mark its ancestors changed. */
    private static Map<UUID,Object> semanticDefinitions(List<ManagedRole> roles) {
        Map<UUID,Object> definitions = new HashMap<>();
        for (var stored : roles) {
            var role = semanticRole(stored);
            definitions.put(role.id(), role); role.databasePermission().ifPresent(p -> definitions.put(p.id(), p));
            for (var cube : role.cubePermissions()) { definitions.put(cube.id(), cube); for (var dimension : cube.dimensions()) definition(definitions, dimension); }
            for (var dimension : role.dimensionPermissions()) definition(definitions, dimension);
        }
        return definitions;
    }
    private static ManagedRole semanticRole(ManagedRole role) {
        return new ManagedRole(role.id(), role.databaseId(), role.asslId(), role.name(), 0, role.members(),
            role.databasePermission().map(p -> new ManagedDatabasePermission(p.id(), p.asslId(), p.name(), 0,
                p.administer(), p.readDefinition(), p.process())),
            role.cubePermissions().stream().map(p -> new ManagedCubePermission(p.id(), p.asslId(), p.name(), 0, p.cubeId(), p.read(),
                p.dimensions().stream().map(JdbcManagedSecurityRepository::semanticDimension).toList())).toList(),
            role.dimensionPermissions().stream().map(JdbcManagedSecurityRepository::semanticDimension).toList());
    }
    private static ManagedDimensionPermission semanticDimension(ManagedDimensionPermission permission) {
        return new ManagedDimensionPermission(permission.id(), permission.asslId(), permission.name(), 0, permission.dimensionId(),
            permission.dimensionUsageId(), permission.read(), permission.attributes().stream().map(p -> new ManagedAttributePermission(
                p.id(), p.asslId(), p.name(), 0, p.attributeId(), p.read(), p.allowedSet(), p.deniedSet(), p.visualTotals(), p.binding())).toList());
    }
    private static void definition(Map<UUID,Object> values, ManagedDimensionPermission dimension) {
        values.put(dimension.id(), dimension); dimension.attributes().forEach(a -> values.put(a.id(), a));
    }
    @FunctionalInterface private interface Reader<T> { T read(ResultSet row) throws SQLException; }
    private static <T> List<T> query(Connection connection, String table, UUID db, Reader<T> reader) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM " + table + " WHERE database_id = ?")) {
            statement.setObject(1, db); try (var rows = statement.executeQuery()) {
                List<T> result = new ArrayList<>(); while (rows.next()) result.add(reader.read(rows)); return result;
            }
        }
    }
    private static int execute(Connection connection, String sql, Object... arguments) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i=0; i<arguments.length; i++) {
                Object value = arguments[i];
                if (value instanceof String text) statement.setString(i+1, text);
                else if (value instanceof Long number) statement.setLong(i+1, number);
                else if (value instanceof Integer number) statement.setInt(i+1, number);
                else if (value instanceof Boolean flag) statement.setBoolean(i+1, flag);
                else statement.setObject(i+1, value);
            }
            return statement.executeUpdate();
        }
    }
    private static void executeOne(Connection c, String sql, Object... arguments) throws SQLException { if (execute(c, sql, arguments) != 1) throw conflict(); }
    private static UUID uuid(ResultSet row, String column) throws SQLException { return row.getObject(column, UUID.class); }
    private static UUID id(Map<String,Object> row) { return (UUID)row.get("id"); }
    private static String text(Map<String,Object> row, String key) { return (String)row.get(key); }
    private static long version(Map<String,Object> row) { return (Long)row.get("definition_version"); }
    private static ManagedCubePermission.Read read(Map<String,Object> row) { return ManagedCubePermission.Read.valueOf(text(row,"read_access")); }
    private static void transaction(Connection c) throws SQLException { if (c.getAutoCommit()) throw new IllegalArgumentException("Security snapshots require a metadata transaction"); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid managed security identity or version"); }
    private static SQLException conflict() { return new SQLException("Managed security changed concurrently", "40001"); }
    private static SQLException missing() { return new SQLException("Managed Database not found", "02000"); }
}
