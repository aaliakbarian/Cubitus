package org.cubitus.server.model;

import java.util.*;
public record ManagedDimension(UUID id, UUID databaseId, String asslId, String name, UUID dataSourceViewId,
    UUID relationId, String keyColumn, long definitionVersion, List<ManagedDimensionAttribute> attributes,
    List<ManagedHierarchy> hierarchies) {
    public ManagedDimension {
        ManagedModel.identity(id, databaseId, asslId, name); Objects.requireNonNull(dataSourceViewId); Objects.requireNonNull(relationId);
        ManagedModel.text(keyColumn); ManagedModel.version(definitionVersion);
        attributes = ManagedModel.ordered(attributes, ManagedDimensionAttribute::asslId);
        hierarchies = ManagedModel.ordered(hierarchies, ManagedHierarchy::asslId);
    }
}
