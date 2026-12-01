package org.cubitus.server.model;

import java.util.*;
import org.cubitus.server.metadata.source.ManagedDataSource;

/** Internal compiler result. Discovery must project the managed model, never this schema. */
public record CompiledModel(UUID databaseId, String catalogName, long modelVersion, Optional<String> catalogContent,
    Set<String> publicCubeNames, Set<String> backingCubeNames, Optional<ManagedDataSource> runtimeSource) {
    public CompiledModel {
        Objects.requireNonNull(databaseId); ManagedModel.text(catalogName); ManagedModel.version(modelVersion);
        Objects.requireNonNull(catalogContent); Objects.requireNonNull(runtimeSource);
        publicCubeNames = Set.copyOf(publicCubeNames); backingCubeNames = Set.copyOf(backingCubeNames);
        if (!Collections.disjoint(publicCubeNames, backingCubeNames)) throw ManagedModel.invalid();
    }
    public boolean queryable() { return catalogContent.isPresent(); }
    @Override public String toString() {
        return "CompiledModel[databaseId=" + databaseId + ", modelVersion=" + modelVersion + ", queryable=" + queryable() + "]";
    }
}
