package org.cubitus.server.metadata;

import java.util.*;
import org.cubitus.server.runtime.ManagedGeneration;

public record MutationResult(long modelVersion, long securityVersion, boolean queryable,
    Optional<UUID> generationId, MetadataChange change, Optional<ManagedGeneration> generation) {
    public MutationResult {
        Objects.requireNonNull(generationId); Objects.requireNonNull(change); Objects.requireNonNull(generation);
        if (modelVersion < 0 || securityVersion < 0 || queryable != generationId.isPresent()
            || queryable != generation.isPresent()) throw new IllegalArgumentException("Invalid mutation result");
    }
}
