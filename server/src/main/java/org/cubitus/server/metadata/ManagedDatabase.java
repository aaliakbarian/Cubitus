package org.cubitus.server.metadata;

import java.util.Objects;
import java.util.UUID;

public record ManagedDatabase(UUID id, String asslId, String name, long modelVersion, long definitionVersion,
    long securityVersion, boolean queryable, UUID currentGenerationId) {
    public ManagedDatabase {
        Objects.requireNonNull(id, "Database identity is required");
        if (asslId == null || asslId.isBlank() || name == null || name.isBlank()
            || modelVersion < 0 || definitionVersion < 0 || securityVersion < 0
            || queryable != (currentGenerationId != null)) {
            throw new IllegalArgumentException("Invalid managed Database");
        }
    }

    public static ManagedDatabase create(UUID id, String asslId, String name) {
        return new ManagedDatabase(id, asslId, name, 0, 0, 0, false, null);
    }
}
