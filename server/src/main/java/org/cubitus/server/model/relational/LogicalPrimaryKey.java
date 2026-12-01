package org.cubitus.server.model.relational;

import java.util.*;

public record LogicalPrimaryKey(UUID id, String asslId, UUID relationId, String column) {
    public LogicalPrimaryKey {
        Objects.requireNonNull(id); Objects.requireNonNull(relationId);
        ManagedRelation.identifier(asslId); ManagedRelation.identifier(column);
    }
}
