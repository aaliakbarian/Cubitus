package org.cubitus.server.model.relational;

import java.util.*;

/** Restricted binding to a declared physical column, or to a fact table. No SQL expression field. */
public record ColumnBinding(UUID id, String objectId, Usage usage, UUID relationId, String column) {
    public enum Usage { FACT, LEVEL, MEASURE, KEY }
    public ColumnBinding {
        Objects.requireNonNull(id); Objects.requireNonNull(usage); Objects.requireNonNull(relationId);
        ManagedRelation.identifier(objectId);
        if (usage == Usage.FACT) {
            if (column != null) throw new IllegalArgumentException("Fact binding must select a relation");
        } else ManagedRelation.identifier(column);
    }
}
