package org.cubitus.server.metadata;

/** Narrow command-adapter boundary for the authoritative metadata mutation service. */
@FunctionalInterface
public interface MetadataMutationExecutor {
    MutationResult execute(MutationRequest request);
}
