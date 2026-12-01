package org.cubitus.server.metadata;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.crypto.CredentialCipher;
import org.cubitus.server.model.security.AsslSecurityMapper;
import org.cubitus.server.security.SecurityContext;

/** Resolves Database authority before entering the single metadata mutation transaction. */
public final class ManagedAsslMutationPreparer implements AsslMetadataMutationAdapter.Preparer {
    @FunctionalInterface public interface DatabaseLookup {
        Optional<ManagedDatabase> findByAsslId(String asslId);
    }

    private static final String DATABASE_ID_NAMESPACE = "cubitus:managed-database:";
    private final DatabaseLookup databases;
    private final CredentialCipher cipher;
    private final Supplier<UUID> objectIds;
    private final Supplier<UUID> correlationIds;
    private final AsslSecurityMapper securityMapper;

    public ManagedAsslMutationPreparer(DatabaseLookup databases, CredentialCipher cipher,
        Supplier<UUID> objectIds, Supplier<UUID> correlationIds) {
        this(databases, cipher, objectIds, correlationIds, null);
    }

    public ManagedAsslMutationPreparer(DatabaseLookup databases, CredentialCipher cipher,
        Supplier<UUID> objectIds, Supplier<UUID> correlationIds, AsslSecurityMapper securityMapper) {
        this.databases = Objects.requireNonNull(databases);
        this.cipher = Objects.requireNonNull(cipher);
        this.objectIds = Objects.requireNonNull(objectIds);
        this.correlationIds = Objects.requireNonNull(correlationIds);
        this.securityMapper = securityMapper;
    }

    @Override public AsslMetadataMutationAdapter.Prepared prepare(AsslCommand command,
        SecurityContext actor, AsslCommandDispatcher.TransactionWork work) {
        Objects.requireNonNull(command); Objects.requireNonNull(actor); Objects.requireNonNull(work);
        String asslId = command.target().databaseId().orElseThrow(
            () -> new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
                "Server-scoped mutation requires its dedicated administration service"));
        Optional<ManagedDatabase> found = databases.findByAsslId(asslId);
        UUID databaseId = found.map(ManagedDatabase::id).orElseGet(() -> stableDatabaseId(asslId));
        long modelVersion = found.map(ManagedDatabase::modelVersion).orElse(0L);
        long securityVersion = found.map(ManagedDatabase::securityVersion).orElse(0L);
        MutationRequest.Semantics semantics = command.target().last().type() == AsslObjectType.DATABASE
            ? AsslMetadataMutationAdapter.semantics(command) : MutationRequest.Semantics.ALTER;
        AtomicReference<AsslCommandDispatcher.AsslExecutionResult> result = new AtomicReference<>();
        MutationRequest.CandidateEditor editor = (current, expansion) -> {
            ManagedAsslAggregateTransaction transaction = new ManagedAsslAggregateTransaction(
                command, current, cipher, objectIds, databaseId, securityMapper);
            result.set(Objects.requireNonNull(work.apply(transaction),
                "Dispatcher transaction did not produce a result"));
            return transaction.candidate();
        };
        MutationRequest request = new MutationRequest(databaseId, modelVersion, securityVersion, actor,
            Objects.requireNonNull(correlationIds.get(), "Correlation identity is required"), semantics,
            AsslMetadataMutationAdapter.expansion(command), editor);
        return new AsslMetadataMutationAdapter.Prepared(request, result::get);
    }

    /** Logical-ID creates serialize on the same key even when two requests race before the row exists. */
    static UUID stableDatabaseId(String asslId) {
        if (asslId == null || asslId.isBlank()) throw new IllegalArgumentException("Database ID is required");
        return UUID.nameUUIDFromBytes((DATABASE_ID_NAMESPACE + asslId).getBytes(StandardCharsets.UTF_8));
    }
}
