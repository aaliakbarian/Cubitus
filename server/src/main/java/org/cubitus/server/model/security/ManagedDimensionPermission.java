package org.cubitus.server.model.security;

import java.util.*;
/** A null usage identifies the database dimension; otherwise the stable public usage is targeted. */
public record ManagedDimensionPermission(UUID id, String asslId, String name, long definitionVersion,
    UUID dimensionId, UUID dimensionUsageId, ManagedCubePermission.Read read, List<ManagedAttributePermission> attributes) {
    public ManagedDimensionPermission {
        ManagedRole.identity(id, asslId, name, definitionVersion); Objects.requireNonNull(dimensionId); Objects.requireNonNull(read);
        attributes = ManagedRole.ordered(attributes, ManagedAttributePermission::asslId);
        if (read == ManagedCubePermission.Read.NONE && !attributes.isEmpty()) throw ManagedRole.invalid();
    }
}
