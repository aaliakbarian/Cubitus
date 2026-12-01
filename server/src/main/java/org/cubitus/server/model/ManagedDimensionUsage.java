package org.cubitus.server.model;

import java.util.*;
public record ManagedDimensionUsage(UUID id, UUID measureGroupId, UUID dimensionId, String asslId, String name, String foreignKey, UUID attributeId) {
    public ManagedDimensionUsage(UUID id, UUID measureGroupId, UUID dimensionId, String name, String foreignKey, UUID attributeId) {
        this(id, measureGroupId, dimensionId, name, name, foreignKey, attributeId);
    }
    public ManagedDimensionUsage {
        Objects.requireNonNull(id); Objects.requireNonNull(measureGroupId); Objects.requireNonNull(dimensionId);
        Objects.requireNonNull(attributeId);
        ManagedModel.text(asslId); ManagedModel.text(name); ManagedModel.text(foreignKey);
    }
}
