package org.cubitus.server.metadata;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record MetadataChange(UUID id, UUID databaseId, long oldModelVersion, long newModelVersion,
    long oldSecurityVersion, long newSecurityVersion, UUID objectId, String objectType,
    long oldDefinitionVersion, long newDefinitionVersion, Set<MetadataChangeKind> kinds,
    List<MetadataReference> references, String actorIssuer, String actorSubject, UUID correlationId,
    Instant committedAt) {
    public MetadataChange {
        Objects.requireNonNull(id);
        Objects.requireNonNull(databaseId);
        Objects.requireNonNull(objectId);
        Objects.requireNonNull(correlationId);
        Objects.requireNonNull(committedAt);
        kinds = Set.copyOf(kinds);
        references = List.copyOf(references);
        if (oldModelVersion < 0 || newModelVersion < oldModelVersion || oldSecurityVersion < 0
            || newSecurityVersion < oldSecurityVersion || oldDefinitionVersion < 0
            || newDefinitionVersion < oldDefinitionVersion || kinds.isEmpty()
            || objectType == null || objectType.isBlank() || actorIssuer == null || actorIssuer.isBlank()
            || actorSubject == null || actorSubject.isBlank()) {
            throw new IllegalArgumentException("Invalid metadata change");
        }
    }
}
