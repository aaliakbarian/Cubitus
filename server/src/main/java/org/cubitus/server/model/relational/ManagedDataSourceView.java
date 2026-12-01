package org.cubitus.server.model.relational;

import java.util.*;

/** Immutable local metadata; declared columns do not require connecting to the warehouse. */
public record ManagedDataSourceView(UUID id, UUID databaseId, String asslId, String name, UUID dataSourceId,
    long definitionVersion, List<ManagedRelation> relations, List<LogicalPrimaryKey> primaryKeys,
    List<InnerRelationship> relationships, List<ColumnBinding> bindings) {
    public ManagedDataSourceView {
        Objects.requireNonNull(id); Objects.requireNonNull(databaseId); Objects.requireNonNull(dataSourceId);
        ManagedRelation.identifier(asslId); ManagedRelation.identifier(name);
        if (definitionVersion < 0) throw new IllegalArgumentException("Invalid DSV version");
        relations = relations.stream().sorted(Comparator.comparing(ManagedRelation::asslId)).toList();
        primaryKeys = primaryKeys.stream().sorted(Comparator.comparing(LogicalPrimaryKey::asslId)).toList();
        relationships = relationships.stream().sorted(Comparator.comparing(InnerRelationship::asslId)).toList();
        bindings = bindings.stream().sorted(Comparator.comparing(ColumnBinding::objectId).thenComparing(b -> b.usage().name())).toList();
    }
    @Override public String toString() {
        return "ManagedDataSourceView[id=" + id + ", databaseId=" + databaseId + ", definitionVersion=" + definitionVersion + "]";
    }
}
