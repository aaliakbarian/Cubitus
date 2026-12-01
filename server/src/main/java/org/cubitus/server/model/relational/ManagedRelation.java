package org.cubitus.server.model.relational;

import java.util.*;

/** A named warehouse relation, never a SQL statement or a Mondrian inline View. */
public sealed interface ManagedRelation permits PhysicalTable, PhysicalView {
    UUID id();
    UUID dataSourceId();
    String asslId();
    String schema();
    String name();
    String alias();
    Set<String> columns();
    Map<String, String> columnTypes();

    static Map<String, String> defaultTypes(Set<String> columns) {
        Map<String, String> result = new HashMap<>();
        columns.forEach(column -> result.put(column, "string"));
        return result;
    }
    static void checkTypes(Set<String> columns, Map<String, String> types) {
        if (!columns.equals(types.keySet()) || types.values().stream().anyMatch(type -> !Set.of(
            "string", "boolean", "byte", "short", "int", "integer", "long", "unsignedByte", "unsignedShort", "unsignedInt",
            "unsignedLong", "decimal", "float", "double", "date", "dateTime", "time", "duration", "base64Binary", "hexBinary").contains(type)))
            throw new IllegalArgumentException("Invalid column type");
    }

    static String identifier(String value) {
        if (value == null || value.isBlank() || value.length() > 256
            || value.chars().anyMatch(c -> Character.isISOControl(c)))
            throw new IllegalArgumentException("Invalid relational identifier");
        return value;
    }
    static void check(UUID id, UUID source, String asslId, String schema, String name, String alias, Set<String> columns) {
        Objects.requireNonNull(id); Objects.requireNonNull(source);
        identifier(asslId); if (schema != null) identifier(schema); identifier(name); identifier(alias);
        Objects.requireNonNull(columns); columns.forEach(ManagedRelation::identifier);
    }
}
