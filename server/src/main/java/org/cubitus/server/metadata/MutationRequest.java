package org.cubitus.server.metadata;

import java.util.*;
import org.cubitus.server.ddl.AsslCommand;
import org.cubitus.server.metadata.source.DataSourceCredential;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.security.ManagedRole;
import org.cubitus.server.security.SecurityContext;

/** One authorized immutable mutation, applied to the row-locked aggregate snapshot. */
public record MutationRequest(UUID databaseId, long expectedModelVersion, long expectedSecurityVersion,
    SecurityContext actor, UUID correlationId, Semantics semantics,
    Optional<AsslCommand.ObjectExpansion> objectExpansion, CandidateEditor editor) {
    public MutationRequest {
        Objects.requireNonNull(databaseId); Objects.requireNonNull(actor); Objects.requireNonNull(correlationId);
        Objects.requireNonNull(semantics); Objects.requireNonNull(objectExpansion); Objects.requireNonNull(editor);
        if (expectedModelVersion < 0 || expectedSecurityVersion < 0) throw new IllegalArgumentException("Invalid expected version");
    }
    public enum Semantics { CREATE, CREATE_OR_REPLACE, ALTER, ALTER_OR_CREATE, DELETE }
    @FunctionalInterface public interface CandidateEditor {
        Candidate edit(Optional<Aggregate> current, Optional<AsslCommand.ObjectExpansion> expansion);
    }
    public record Aggregate(ManagedModel model, List<ManagedRole> roles,
        Map<UUID, DataSourceCredential> credentials) {
        public Aggregate {
            Objects.requireNonNull(model); roles = List.copyOf(roles); credentials = Map.copyOf(credentials);
            for (Map.Entry<UUID, DataSourceCredential> entry : credentials.entrySet()) {
                DataSourceCredential credential = entry.getValue();
                if (!entry.getKey().equals(credential.dataSourceId())
                    || !model.database().id().equals(credential.databaseId())) {
                    throw new IllegalArgumentException("Credential identity does not match the managed aggregate");
                }
            }
        }
        public Aggregate(ManagedModel model, List<ManagedRole> roles) { this(model, roles, Map.of()); }
        @Override public String toString() {
            return "Aggregate[model=" + model + ", roles=" + roles + ", credentials=" + credentials.size() + " redacted]";
        }
    }
    public record Candidate(Optional<Aggregate> aggregate, ObjectChange change) {
        public Candidate { Objects.requireNonNull(aggregate); Objects.requireNonNull(change); }
    }
    public record ObjectChange(UUID objectId, String objectType, long oldDefinitionVersion,
        long newDefinitionVersion, Set<MetadataChangeKind> kinds, List<MetadataReference> references) {
        public ObjectChange {
            Objects.requireNonNull(objectId); Objects.requireNonNull(kinds); Objects.requireNonNull(references);
            kinds = Set.copyOf(kinds); references = List.copyOf(references);
            if (objectType == null || objectType.isBlank() || oldDefinitionVersion < 0
                || newDefinitionVersion < oldDefinitionVersion || kinds.isEmpty()) {
                throw new IllegalArgumentException("Invalid object change");
            }
        }
    }
}
