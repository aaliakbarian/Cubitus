package org.cubitus.server.model.relational;

import java.util.*;

public record PhysicalTable(UUID id, UUID dataSourceId, String asslId, String schema, String name,
    String alias, Set<String> columns, Map<String, String> columnTypes) implements ManagedRelation {
    public PhysicalTable(UUID id, UUID dataSourceId, String asslId, String schema, String name,
        String alias, Set<String> columns) { this(id, dataSourceId, asslId, schema, name, alias, columns, ManagedRelation.defaultTypes(columns)); }
    public PhysicalTable {
        ManagedRelation.check(id, dataSourceId, asslId, schema, name, alias, columns);
        columns = Set.copyOf(columns);
        columnTypes = Map.copyOf(columnTypes);
        ManagedRelation.checkTypes(columns, columnTypes);
    }
}
