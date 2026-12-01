package org.cubitus.server.metadata;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.cubitus.server.ddl.AsslCommand;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.security.SecurityContext;

/** Executes dispatcher work only inside the authoritative metadata mutation boundary. */
public final class AsslMetadataMutationAdapter implements AsslCommandDispatcher.MutationService {
    @FunctionalInterface
    public interface Preparer {
        Prepared prepare(AsslCommand command, SecurityContext actor,
            AsslCommandDispatcher.TransactionWork work);
    }

    public record Prepared(MutationRequest request,
        Supplier<AsslCommandDispatcher.AsslExecutionResult> result) {
        public Prepared {
            Objects.requireNonNull(request);
            Objects.requireNonNull(result);
        }
    }

    private final MetadataMutationExecutor executor;
    private final Preparer preparer;

    public AsslMetadataMutationAdapter(MetadataMutationExecutor executor, Preparer preparer) {
        this.executor = Objects.requireNonNull(executor);
        this.preparer = Objects.requireNonNull(preparer);
    }

    @Override public AsslCommandDispatcher.AsslExecutionResult transact(
        AsslCommand command, SecurityContext actor, AsslCommandDispatcher.TransactionWork work) {
        Prepared prepared = Objects.requireNonNull(preparer.prepare(
            Objects.requireNonNull(command), Objects.requireNonNull(actor), Objects.requireNonNull(work)));
        executor.execute(prepared.request());
        return Objects.requireNonNull(prepared.result().get(),
            "Dispatcher work did not produce an execution result");
    }

    static MutationRequest.Semantics semantics(AsslCommand command) {
        Objects.requireNonNull(command);
        if (command instanceof AsslCommand.Create create) {
            return create.allowOverwrite()
                ? MutationRequest.Semantics.CREATE_OR_REPLACE
                : MutationRequest.Semantics.CREATE;
        }
        if (command instanceof AsslCommand.Alter alter) {
            return alter.allowCreate()
                ? MutationRequest.Semantics.ALTER_OR_CREATE
                : MutationRequest.Semantics.ALTER;
        }
        return MutationRequest.Semantics.DELETE;
    }

    static Optional<AsslCommand.ObjectExpansion> expansion(AsslCommand command) {
        Objects.requireNonNull(command);
        return command instanceof AsslCommand.Alter alter
            ? Optional.of(alter.objectExpansion()) : Optional.empty();
    }
}
