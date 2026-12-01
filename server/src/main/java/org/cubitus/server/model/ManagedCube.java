package org.cubitus.server.model;

import java.util.*;
public record ManagedCube(UUID id, UUID databaseId, String asslId, String name, UUID dataSourceViewId,
    long definitionVersion, List<ManagedMeasureGroup> measureGroups) {
    public ManagedCube {
        ManagedModel.identity(id, databaseId, asslId, name); Objects.requireNonNull(dataSourceViewId);
        ManagedModel.version(definitionVersion); measureGroups = ManagedModel.ordered(measureGroups, ManagedMeasureGroup::asslId);
    }
}
