package org.cubitus.server.model;

import java.util.*;
public record ManagedMeasureGroup(UUID id, UUID cubeId, String asslId, String name, UUID dataSourceId,
    UUID dataSourceViewId, UUID factRelationId, String grainColumn, long definitionVersion,
    List<ManagedMeasure> measures, List<ManagedDimensionUsage> dimensionUsages) {
    public ManagedMeasureGroup {
        ManagedModel.identity(id, cubeId, asslId, name); Objects.requireNonNull(dataSourceId);
        Objects.requireNonNull(dataSourceViewId); Objects.requireNonNull(factRelationId);
        ManagedModel.text(grainColumn); ManagedModel.version(definitionVersion);
        measures = ManagedModel.ordered(measures, ManagedMeasure::asslId);
        dimensionUsages = ManagedModel.ordered(dimensionUsages, ManagedDimensionUsage::asslId);
    }
}
