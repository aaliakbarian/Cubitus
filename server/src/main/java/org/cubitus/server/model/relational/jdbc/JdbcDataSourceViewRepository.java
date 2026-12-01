package org.cubitus.server.model.relational.jdbc;

import java.sql.*;
import java.util.*;
import org.cubitus.server.model.relational.*;

/** PostgreSQL metadata only. Transaction ownership and model publication belong to the caller. */
public final class JdbcDataSourceViewRepository implements DataSourceViewRepository {
    private record Column(UUID relation, String name, String type) { }
    private static final String HEADER = "id, database_id, assl_id, name, datasource_id, definition_version";
    private static final String SCOPE = " WHERE database_id = ? AND dsv_id = ?";

    @Override public void create(Connection connection, ManagedDataSourceView view) throws SQLException {
        if (view.definitionVersion() != 0) throw new IllegalArgumentException("New DataSourceView version must be zero");
        new DataSourceViewValidator().validateStructure(view).requireValid(); lock(connection, view.databaseId());
        execute(connection, "INSERT INTO cubitus_dsv (" + HEADER + ") VALUES (?, ?, ?, ?, ?, ?)",
            view.id(), view.databaseId(), view.asslId(), view.name(), view.dataSourceId(), view.definitionVersion());
        insertChildren(connection, view);
    }
    @Override public Optional<ManagedDataSourceView> findById(Connection connection, UUID databaseId, UUID id) throws SQLException {
        var result = query(connection, "SELECT " + HEADER + " FROM cubitus_dsv WHERE database_id = ? AND id = ?",
            row -> read(connection, row), databaseId, id);
        return result.stream().findFirst();
    }
    @Override public List<ManagedDataSourceView> list(Connection connection, UUID databaseId) throws SQLException {
        return query(connection, "SELECT " + HEADER + " FROM cubitus_dsv WHERE database_id = ? ORDER BY assl_id",
            row -> read(connection, row), databaseId);
    }
    @Override public void update(Connection connection, ManagedDataSourceView previous, ManagedDataSourceView next) throws SQLException {
        if (!previous.id().equals(next.id()) || !previous.databaseId().equals(next.databaseId()) || !previous.asslId().equals(next.asslId())
            || next.definitionVersion() != previous.definitionVersion() + 1) throw new IllegalArgumentException("DataSourceView identity is immutable and version must advance once");
        new DataSourceViewValidator().validateStructure(next).requireValid(); lock(connection, next.databaseId());
        if (execute(connection, "UPDATE cubitus_dsv SET name = ?, datasource_id = ?, definition_version = ?"
            + " WHERE database_id = ? AND id = ? AND definition_version = ?", next.name(), next.dataSourceId(), next.definitionVersion(),
            next.databaseId(), next.id(), previous.definitionVersion()) != 1) throw new SQLException("DataSourceView changed concurrently", "40001");
        for (String table : List.of("cubitus_dsv_binding", "cubitus_dsv_relationship", "cubitus_dsv_primary_key", "cubitus_dsv_column", "cubitus_dsv_relation"))
            execute(connection, "DELETE FROM " + table + SCOPE, next.databaseId(), next.id());
        insertChildren(connection, next);
    }
    @Override public void delete(Connection connection, UUID databaseId, UUID id) throws SQLException {
        lock(connection, databaseId);
        execute(connection, "DELETE FROM cubitus_dsv WHERE database_id = ? AND id = ?", databaseId, id);
    }
    private static void insertChildren(Connection connection, ManagedDataSourceView view) throws SQLException {
        UUID db = view.databaseId(), dsv = view.id();
        for (ManagedRelation relation : view.relations()) {
            execute(connection, "INSERT INTO cubitus_dsv_relation (id, database_id, dsv_id, datasource_id, assl_id, relation_type, schema_name, relation_name, alias)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", relation.id(), db, dsv, relation.dataSourceId(), relation.asslId(),
                relation instanceof PhysicalView ? "VIEW" : "TABLE", relation.schema(), relation.name(), relation.alias());
            for (String column : new TreeSet<>(relation.columns()))
                execute(connection, "INSERT INTO cubitus_dsv_column (database_id, dsv_id, relation_id, column_name, xsd_type) VALUES (?, ?, ?, ?, ?)", db, dsv, relation.id(), column, relation.columnTypes().get(column));
        }
        for (LogicalPrimaryKey key : view.primaryKeys())
            execute(connection, "INSERT INTO cubitus_dsv_primary_key (id, database_id, dsv_id, assl_id, relation_id, column_name) VALUES (?, ?, ?, ?, ?, ?)",
                key.id(), db, dsv, key.asslId(), key.relationId(), key.column());
        for (InnerRelationship join : view.relationships())
            execute(connection, "INSERT INTO cubitus_dsv_relationship (id, database_id, dsv_id, assl_id, join_type, left_relation_id, left_column, right_relation_id, right_column)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", join.id(), db, dsv, join.asslId(), "INNER", join.leftRelationId(), join.leftColumn(), join.rightRelationId(), join.rightColumn());
        for (ColumnBinding binding : view.bindings())
            execute(connection, "INSERT INTO cubitus_dsv_binding (id, database_id, dsv_id, object_id, usage, relation_id, column_name) VALUES (?, ?, ?, ?, ?, ?, ?)",
                binding.id(), db, dsv, binding.objectId(), binding.usage().name(), binding.relationId(), binding.column());
    }
    private static ManagedDataSourceView read(Connection connection, ResultSet row) throws SQLException {
        UUID db = uuid(row, "database_id"), dsv = uuid(row, "id");
        var columns = query(connection, "SELECT relation_id, column_name, xsd_type FROM cubitus_dsv_column" + SCOPE + " ORDER BY relation_id, column_name",
            r -> new Column(uuid(r, "relation_id"), r.getString("column_name"), r.getString("xsd_type")), db, dsv);
        Map<UUID, Set<String>> byRelation = new HashMap<>();
        Map<UUID, Map<String, String>> typesByRelation = new HashMap<>();
        for (var column : columns) {
            byRelation.computeIfAbsent(column.relation(), ignored -> new HashSet<>()).add(column.name());
            if (column.type() != null) typesByRelation.computeIfAbsent(column.relation(), ignored -> new HashMap<>()).put(column.name(), column.type());
        }
        List<ManagedRelation> relations = query(connection,
            "SELECT id, datasource_id, assl_id, relation_type, schema_name, relation_name, alias FROM cubitus_dsv_relation" + SCOPE + " ORDER BY assl_id",
            r -> {
                UUID id = uuid(r, "id"), source = uuid(r, "datasource_id");
                Set<String> known = byRelation.getOrDefault(id, Set.of());
                Map<String, String> types = typesByRelation.getOrDefault(id, Map.of());
                return switch (r.getString("relation_type")) {
                case "TABLE" -> new PhysicalTable(id, source, r.getString("assl_id"), r.getString("schema_name"), r.getString("relation_name"), r.getString("alias"), known, types);
                case "VIEW" -> new PhysicalView(id, source, r.getString("assl_id"), r.getString("schema_name"), r.getString("relation_name"), r.getString("alias"), known, types);
                default -> throw new SQLException("Unsupported stored relation kind");
                };
            }, db, dsv);
        List<LogicalPrimaryKey> keys = query(connection, "SELECT id, assl_id, relation_id, column_name FROM cubitus_dsv_primary_key" + SCOPE + " ORDER BY assl_id",
            r -> new LogicalPrimaryKey(uuid(r, "id"), r.getString("assl_id"), uuid(r, "relation_id"), r.getString("column_name")), db, dsv);
        List<InnerRelationship> joins = query(connection, "SELECT id, assl_id, join_type, left_relation_id, left_column, right_relation_id, right_column"
            + " FROM cubitus_dsv_relationship" + SCOPE + " ORDER BY assl_id", r -> {
                if (!"INNER".equals(r.getString("join_type"))) throw new SQLException("Unsupported stored join kind");
                return new InnerRelationship(uuid(r, "id"), r.getString("assl_id"), uuid(r, "left_relation_id"), r.getString("left_column"), uuid(r, "right_relation_id"), r.getString("right_column"));
            }, db, dsv);
        List<ColumnBinding> bindings = query(connection, "SELECT id, object_id, usage, relation_id, column_name FROM cubitus_dsv_binding" + SCOPE + " ORDER BY object_id, usage",
            r -> new ColumnBinding(uuid(r, "id"), r.getString("object_id"), ColumnBinding.Usage.valueOf(r.getString("usage")), uuid(r, "relation_id"), r.getString("column_name")), db, dsv);
        var view = new ManagedDataSourceView(dsv, db, row.getString("assl_id"), row.getString("name"), uuid(row, "datasource_id"), row.getLong("definition_version"), relations, keys, joins, bindings);
        new DataSourceViewValidator().validateStructure(view).requireValid();
        return view;
    }
    private static UUID uuid(ResultSet row, String column) throws SQLException { return row.getObject(column, UUID.class); }
    private static void lock(Connection connection, UUID db) throws SQLException {
        if (connection.getAutoCommit()) throw new IllegalArgumentException("DataSourceView writes require a metadata transaction");
        query(connection, "SELECT id FROM cubitus_database WHERE id = ? FOR UPDATE", row -> uuid(row, "id"), db);
    }
    private static int execute(Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) { bind(statement, args); return statement.executeUpdate(); }
    }
    @FunctionalInterface private interface RowMapper<T> { T map(ResultSet row) throws SQLException; }
    private static <T> List<T> query(Connection connection, String sql, RowMapper<T> mapper, Object... args) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> result = new ArrayList<>(); while (rows.next()) result.add(mapper.map(rows)); return List.copyOf(result);
            }
        }
    }
    private static void bind(PreparedStatement statement, Object... args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            Object value = args[i]; int index = i + 1;
            if (value == null) statement.setNull(index, Types.VARCHAR);
            else if (value instanceof String text) statement.setString(index, text);
            else if (value instanceof Long version) statement.setLong(index, version);
            else statement.setObject(index, value);
        }
    }
}
