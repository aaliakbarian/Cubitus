package org.cubitus.server.model.jdbc;

import java.sql.*;
import java.util.*;
import java.util.function.*;
import org.cubitus.server.metadata.jdbc.JdbcManagedDatabaseRepository;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;

/** Normalized PostgreSQL snapshots, serialized on the caller's locked Database row. No warehouse access. */
public final class JdbcManagedModelRepository implements ManagedModelRepository {
    private final DataSourceRepository sources;
    private final DataSourceViewRepository views;
    public JdbcManagedModelRepository(DataSourceRepository sources, DataSourceViewRepository views) {
        this.sources = Objects.requireNonNull(sources); this.views = Objects.requireNonNull(views);
    }
    @Override public Optional<ManagedModel> load(Connection connection, UUID databaseId) throws SQLException {
        transaction(connection);
        var database = new JdbcManagedDatabaseRepository().findById(connection, databaseId);
        if (database.isEmpty()) return Optional.empty();
        List<ManagedDimensionAttribute> attributes = query(connection, Table.ATTRIBUTE, databaseId, r ->
            new ManagedDimensionAttribute(id(r, "id"), id(r, "dimension_id"), r.getString("assl_id"), r.getString("name"),
                id(r, "relation_id"), r.getString("key_column"), r.getString("name_column"), r.getString("data_type"),
                r.getString("name_column_data_type")));
        List<ManagedLevel> levels = query(connection, Table.LEVEL, databaseId, r -> new ManagedLevel(id(r, "id"), id(r, "hierarchy_id"),
            r.getString("assl_id"), r.getString("name"), id(r, "attribute_id"), r.getInt("ordinal")));
        List<ManagedHierarchy> hierarchies = query(connection, Table.HIERARCHY, databaseId, r -> {
            UUID key = id(r, "id"); return new ManagedHierarchy(key, id(r, "dimension_id"), r.getString("assl_id"),
                r.getString("name"), r.getBoolean("has_all"), matching(levels, ManagedLevel::hierarchyId, key), r.getString("all_member_name"));
        });
        List<ManagedDimension> dimensions = query(connection, Table.DIMENSION, databaseId, r -> {
            UUID key = id(r, "id"); return new ManagedDimension(key, databaseId, r.getString("assl_id"), r.getString("name"),
                id(r, "dsv_id"), id(r, "relation_id"), r.getString("key_column"), r.getLong("definition_version"),
                matching(attributes, ManagedDimensionAttribute::dimensionId, key), matching(hierarchies, ManagedHierarchy::dimensionId, key));
        });
        List<ManagedMeasure> measures = query(connection, Table.MEASURE, databaseId, r -> new ManagedMeasure(id(r, "id"), id(r, "measure_group_id"),
            r.getString("assl_id"), r.getString("name"), id(r, "relation_id"), r.getString("column_name"), r.getString("aggregator"),
            r.getString("data_type"), r.getString("format_string")));
        List<ManagedDimensionUsage> usages = query(connection, Table.USAGE, databaseId, r -> new ManagedDimensionUsage(id(r, "id"),
            id(r, "measure_group_id"), id(r, "dimension_id"), r.getString("assl_id"), r.getString("name"), r.getString("foreign_key"), r.getObject("attribute_id", UUID.class)));
        List<ManagedMeasureGroup> groups = query(connection, Table.GROUP, databaseId, r -> {
            UUID key = id(r, "id"); return new ManagedMeasureGroup(key, id(r, "cube_id"), r.getString("assl_id"), r.getString("name"),
                id(r, "datasource_id"), id(r, "dsv_id"), id(r, "fact_relation_id"), r.getString("grain_column"), r.getLong("definition_version"),
                matching(measures, ManagedMeasure::measureGroupId, key), matching(usages, ManagedDimensionUsage::measureGroupId, key));
        });
        List<ManagedCube> cubes = query(connection, Table.CUBE, databaseId, r -> {
            UUID key = id(r, "id"); return new ManagedCube(key, databaseId, r.getString("assl_id"), r.getString("name"), id(r, "dsv_id"),
                r.getLong("definition_version"), matching(groups, ManagedMeasureGroup::cubeId, key));
        });
        return Optional.of(new ManagedModel(database.orElseThrow(), sources.list(connection, databaseId), views.list(connection, databaseId), dimensions, cubes));
    }
    @Override public void replace(Connection connection, ManagedModel model) throws SQLException {
        transaction(connection);
        UUID databaseId = model.database().id();
        var databases = new JdbcManagedDatabaseRepository();
        var locked = databases.lockById(connection, databaseId);
        Optional<ManagedModel> previous = locked.isEmpty() ? Optional.empty() : load(connection, databaseId);
        replace(connection, previous, model);
    }
    @Override public void replace(Connection connection, Optional<ManagedModel> previousValue,
        ManagedModel model) throws SQLException {
        transaction(connection); Objects.requireNonNull(previousValue); Objects.requireNonNull(model);
        ManagedModel previous = previousValue.orElse(null);
        if (previous != null && (!previous.database().id().equals(model.database().id())
            || !previous.database().asslId().equals(model.database().asslId())
            || model.database().modelVersion() < previous.database().modelVersion()
            || model.database().modelVersion() > previous.database().modelVersion() + 1)) throw invalid();
        if (!sources.list(connection, model.database().id()).equals(model.sources())
            || !views.list(connection, model.database().id()).equals(model.dataSourceViews())) throw invalid();
        new MondrianModelCompiler().compile(model, model.database().modelVersion());
        List<ManagedDimension> oldDimensions = previous == null ? List.of() : previous.dimensions();
        List<ManagedCube> oldCubes = previous == null ? List.of() : previous.cubes();
        checkMajor(oldDimensions, model.dimensions(), ManagedDimension::id, ManagedDimension::definitionVersion);
        checkMajor(oldCubes, model.cubes(), ManagedCube::id, ManagedCube::definitionVersion);
        checkMajor(oldCubes.stream().flatMap(c -> c.measureGroups().stream()).toList(),
            model.cubes().stream().flatMap(c -> c.measureGroups().stream()).toList(), ManagedMeasureGroup::id, ManagedMeasureGroup::definitionVersion);
        Map<UUID, Row> oldRows = previous == null ? Map.of() : rows(previous), nextRows = rows(model);
        for (Row next : nextRows.values()) {
            Row old = oldRows.get(next.id());
            if (old != null) {
                if (old.table() != next.table()) throw invalid();
                for (String field : next.table().identity)
                    if (!Objects.equals(old.value(field), next.value(field))) throw invalid();
            }
        }
        // Delete only removed identities: retained rows are updated in place so later grants keep their targets.
        List<Row> removed = oldRows.values().stream().filter(r -> !nextRows.containsKey(r.id()))
            .sorted(Comparator.comparingInt((Row r) -> r.table().ordinal()).reversed()).toList();
        for (Row row : removed) execute(connection, "DELETE FROM " + row.table().sqlName + " WHERE database_id = ? AND id = ?",
            model.database().id(), row.id());
        for (Row next : nextRows.values()) {
            Row old = oldRows.get(next.id()); if (next.equals(old)) continue;
            if (old == null) {
                String slots = String.join(", ", Collections.nCopies(next.values().size(), "?"));
                if (execute(connection, "INSERT INTO " + next.table().sqlName + " (" + next.table().columns + ") VALUES (" + slots + ")",
                    next.values().toArray()) != 1) throw conflict();
            } else {
                List<String> fields = next.table().fields(); List<Object> arguments = new ArrayList<>(); List<String> assignments = new ArrayList<>();
                for (String field : fields) {
                    if (field.equals("id") || field.equals("database_id")) continue;
                    assignments.add(field + " = ?"); arguments.add(next.value(field));
                }
                arguments.add(model.database().id()); arguments.add(next.id());
                String version = fields.contains("definition_version") ? " AND definition_version = ?" : "";
                if (!version.isEmpty()) arguments.add(old.value("definition_version"));
                if (execute(connection, "UPDATE " + next.table().sqlName + " SET " + String.join(", ", assignments)
                    + " WHERE database_id = ? AND id = ?" + version, arguments.toArray()) != 1) throw conflict();
            }
        }
    }
    private static <T> void checkMajor(List<T> before, List<T> after, Function<T, UUID> id, ToLongFunction<T> version) {
        Map<UUID, T> old = new HashMap<>(); before.forEach(value -> old.put(id.apply(value), value));
        for (T value : after) {
            T previous = old.get(id.apply(value));
            if (previous == null) { if (version.applyAsLong(value) != 0) throw invalid(); }
            else if (!previous.equals(value) && version.applyAsLong(value) != version.applyAsLong(previous) + 1) throw invalid();
        }
    }
    private enum Table {
        DIMENSION("cubitus_dimension", "id, database_id, assl_id, name, dsv_id, relation_id, key_column, definition_version", "id", "database_id", "assl_id"),
        ATTRIBUTE("cubitus_dimension_attribute", "id, database_id, dimension_id, assl_id, name, dsv_id, relation_id, key_column, name_column, data_type, name_column_data_type", "id", "database_id", "dimension_id", "assl_id"),
        HIERARCHY("cubitus_hierarchy", "id, database_id, dimension_id, assl_id, name, has_all, all_member_name", "id", "database_id", "dimension_id", "assl_id"),
        LEVEL("cubitus_level", "id, database_id, dimension_id, hierarchy_id, assl_id, name, attribute_id, ordinal", "id", "database_id", "dimension_id", "hierarchy_id", "assl_id"),
        CUBE("cubitus_cube", "id, database_id, assl_id, name, dsv_id, definition_version", "id", "database_id", "assl_id"),
        GROUP("cubitus_measure_group", "id, database_id, cube_id, assl_id, name, datasource_id, dsv_id, fact_relation_id, grain_column, definition_version", "id", "database_id", "cube_id", "assl_id"),
        MEASURE("cubitus_measure", "id, database_id, measure_group_id, assl_id, name, dsv_id, relation_id, column_name, aggregator, data_type, format_string", "id", "database_id", "measure_group_id", "assl_id"),
        USAGE("cubitus_dimension_usage", "id, database_id, measure_group_id, dimension_id, assl_id, name, dsv_id, fact_relation_id, foreign_key, attribute_id", "id", "database_id", "measure_group_id", "dimension_id", "assl_id");
        final String sqlName, columns; final List<String> identity;
        Table(String sqlName, String columns, String... identity) { this.sqlName = sqlName; this.columns = columns; this.identity = List.of(identity); }
        List<String> fields() { return List.of(columns.split(", ")); }
    }
    private record Row(Table table, List<Object> values) {
        UUID id() { return (UUID) values.get(0); }
        Object value(String column) { return values.get(table.fields().indexOf(column)); }
    }
    private static Map<UUID, Row> rows(ManagedModel model) {
        // Stable insertion order also follows foreign-key ownership.
        Map<UUID, Row> result = new LinkedHashMap<>(); UUID db = model.database().id();
        for (ManagedDimension dimension : model.dimensions()) {
            put(result, Table.DIMENSION, dimension.id(), db, dimension.asslId(), dimension.name(), dimension.dataSourceViewId(), dimension.relationId(), dimension.keyColumn(), dimension.definitionVersion());
            for (ManagedDimensionAttribute attribute : dimension.attributes()) put(result, Table.ATTRIBUTE, attribute.id(), db, dimension.id(), attribute.asslId(), attribute.name(), dimension.dataSourceViewId(), attribute.relationId(), attribute.keyColumn(), attribute.nameColumn(), attribute.dataType(), attribute.nameColumnDataType());
            for (ManagedHierarchy hierarchy : dimension.hierarchies()) {
                put(result, Table.HIERARCHY, hierarchy.id(), db, dimension.id(), hierarchy.asslId(), hierarchy.name(), hierarchy.hasAll(), hierarchy.allMemberName());
                for (ManagedLevel level : hierarchy.levels()) put(result, Table.LEVEL, level.id(), db, dimension.id(), hierarchy.id(), level.asslId(), level.name(), level.attributeId(), level.ordinal());
            }
        }
        for (ManagedCube cube : model.cubes()) {
            put(result, Table.CUBE, cube.id(), db, cube.asslId(), cube.name(), cube.dataSourceViewId(), cube.definitionVersion());
            for (ManagedMeasureGroup group : cube.measureGroups()) {
                put(result, Table.GROUP, group.id(), db, cube.id(), group.asslId(), group.name(), group.dataSourceId(), group.dataSourceViewId(), group.factRelationId(), group.grainColumn(), group.definitionVersion());
                for (ManagedMeasure measure : group.measures()) put(result, Table.MEASURE, measure.id(), db, group.id(), measure.asslId(), measure.name(), group.dataSourceViewId(), measure.relationId(), measure.column(), measure.aggregator(), measure.dataType(), measure.formatString());
                for (ManagedDimensionUsage usage : group.dimensionUsages()) put(result, Table.USAGE, usage.id(), db, group.id(), usage.dimensionId(), usage.asslId(), usage.name(), group.dataSourceViewId(), group.factRelationId(), usage.foreignKey(), usage.attributeId());
            }
        }
        return result;
    }
    private static void put(Map<UUID, Row> rows, Table table, Object... values) {
        Row row = new Row(table, Collections.unmodifiableList(Arrays.asList(values)));
        if (rows.put(row.id(), row) != null) throw invalid();
    }
    private static <T> List<T> matching(List<T> values, Function<T, UUID> parent, UUID key) {
        return values.stream().filter(value -> parent.apply(value).equals(key)).toList();
    }
    @FunctionalInterface private interface Reader<T> { T read(ResultSet row) throws SQLException; }
    private static <T> List<T> query(Connection connection, Table table, UUID databaseId, Reader<T> reader) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT " + table.columns + " FROM " + table.sqlName + " WHERE database_id = ? ORDER BY id")) {
            query.setObject(1, databaseId);
            try (ResultSet rows = query.executeQuery()) {
                List<T> result = new ArrayList<>(); while (rows.next()) result.add(reader.read(rows)); return result;
            }
        }
    }
    private static int execute(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i]; int index = i + 1;
                if (value == null) statement.setNull(index, Types.VARCHAR);
                else if (value instanceof String text) statement.setString(index, text);
                else if (value instanceof Long number) statement.setLong(index, number);
                else if (value instanceof Integer number) statement.setInt(index, number);
                else if (value instanceof Boolean flag) statement.setBoolean(index, flag);
                else statement.setObject(index, value);
            }
            return statement.executeUpdate();
        }
    }
    private static UUID id(ResultSet row, String column) throws SQLException { return row.getObject(column, UUID.class); }
    private static void transaction(Connection connection) throws SQLException {
        if (connection.getAutoCommit()) throw new IllegalArgumentException("Managed model snapshots require a metadata transaction");
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid managed model identity or definition version"); }
    private static SQLException conflict() { return new SQLException("Managed model changed concurrently", "40001"); }
}
