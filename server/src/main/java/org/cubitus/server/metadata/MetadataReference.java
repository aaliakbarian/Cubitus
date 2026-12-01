package org.cubitus.server.metadata;

import java.util.Objects;
import java.util.UUID;

public record MetadataReference(UUID sourceId, String sourceType, UUID targetId, String targetType) {
    public MetadataReference {
        Objects.requireNonNull(sourceId, "Reference source is required");
        Objects.requireNonNull(targetId, "Reference target is required");
        if (sourceType == null || sourceType.isBlank() || targetType == null || targetType.isBlank()) {
            throw new IllegalArgumentException("Reference types are required");
        }
    }
}
