package org.cubitus.server.model.security;

import java.util.*;
public record ManagedCubePermission(UUID id, String asslId, String name, long definitionVersion,
    UUID cubeId, Read read, List<ManagedDimensionPermission> dimensions) {
    public enum Read { NONE, ALLOWED }
    public ManagedCubePermission {
        ManagedRole.identity(id, asslId, name, definitionVersion); Objects.requireNonNull(cubeId); Objects.requireNonNull(read);
        dimensions = ManagedRole.ordered(dimensions, ManagedDimensionPermission::asslId);
        if (dimensions.stream().anyMatch(d -> d.dimensionUsageId() == null)) throw ManagedRole.invalid();
    }
}
