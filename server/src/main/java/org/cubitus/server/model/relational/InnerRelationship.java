package org.cubitus.server.model.relational;

import java.util.*;

/** One column on each side; other join kinds have no representation in the managed subset. */
public record InnerRelationship(UUID id, String asslId, UUID leftRelationId, String leftColumn,
    UUID rightRelationId, String rightColumn) {
    public InnerRelationship {
        Objects.requireNonNull(id); Objects.requireNonNull(leftRelationId); Objects.requireNonNull(rightRelationId);
        ManagedRelation.identifier(asslId); ManagedRelation.identifier(leftColumn); ManagedRelation.identifier(rightColumn);
    }
}
