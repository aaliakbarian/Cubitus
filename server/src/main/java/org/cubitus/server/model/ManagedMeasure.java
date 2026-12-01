package org.cubitus.server.model;

import java.util.*;
public record ManagedMeasure(UUID id, UUID measureGroupId, String asslId, String name, UUID relationId,
    String column, String aggregator, String dataType, String formatString) {
    public ManagedMeasure {
        ManagedModel.identity(id, measureGroupId, asslId, name); Objects.requireNonNull(relationId); ManagedModel.text(column);
        if (!Set.of("sum", "count", "min", "max", "avg", "distinct-count").contains(aggregator)
            || !Set.of("String", "Numeric", "Integer").contains(dataType)
            || (dataType.equals("String") && !Set.of("count", "distinct-count", "min", "max").contains(aggregator))) throw ManagedModel.invalid();
        if (formatString != null && (formatString.length() > 1024 || formatString.chars().anyMatch(Character::isISOControl))) throw ManagedModel.invalid();
    }
}
