package org.cubitus.server.ddl;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.Map;
import org.cubitus.server.authorization.OperationalAuthorizationService;
import org.cubitus.server.authorization.OperationalPermission;
import org.cubitus.server.security.AccessDeniedException;
import org.cubitus.server.security.SecurityContext;
import static org.cubitus.server.ddl.AsslParseException.Category.*;

/** Authorization and command semantics run inside the application's single mutation transaction. */
public final class AsslCommandDispatcher {
    public enum Action { CREATED, REPLACED, ALTERED, DELETED }
    public record AsslExecutionResult(Action action, AsslObjectPath target) { }
    public interface Definition { }
    @FunctionalInterface public interface DefinitionMapper {
        Definition map(AsslObjectType type, AsslElement element);
    }
    /** Only an explicit typed handler may execute a mapped definition; there is no raw fallback. */
    public record MappedMutation(AsslCommand command, Action action, Optional<Definition> definition) {
        public MappedMutation { Objects.requireNonNull(command); Objects.requireNonNull(action); Objects.requireNonNull(definition); }
    }

    /** Task 9 implements atomic commit/rollback, dependency checks and publication at this boundary. */
    public interface MutationService {
        AsslExecutionResult transact(AsslCommand command, SecurityContext actor, TransactionWork work);
    }
    @FunctionalInterface public interface TransactionWork {
        AsslExecutionResult apply(Transaction transaction);
    }
    public interface Transaction {
        /** Resolve management identity only; do not return definitions or secrets before authorization. */
        Optional<UUID> databaseIdentity(AsslObjectPath path);
        boolean exists(AsslObjectPath path);
        /** Validate references/fixed-role bootstrap invariants, then mutate atomically or throw a typed fault. */
        void mutate(AsslCommand command, Action action);
        default void mutate(MappedMutation mutation) {
            throw fault(UNSUPPORTED_FEATURE, "Typed mutation handler is not configured");
        }
    }
    private final OperationalAuthorizationService authorization;
    private final MutationService mutations;
    private final Map<AsslObjectType,DefinitionMapper> mappers;
    public AsslCommandDispatcher(OperationalAuthorizationService authorization, MutationService mutations) {
        this(authorization, mutations, Map.of());
    }
    public AsslCommandDispatcher(OperationalAuthorizationService authorization, MutationService mutations,
        Map<AsslObjectType,DefinitionMapper> mappers) {
        this.authorization = Objects.requireNonNull(authorization);
        this.mutations = Objects.requireNonNull(mutations);
        this.mappers = Map.copyOf(mappers);
    }
    public AsslExecutionResult execute(AsslCommand command, SecurityContext actor) {
        Objects.requireNonNull(command);
        Objects.requireNonNull(actor);
        try {
            return executeTransaction(command, actor);
        } catch (AccessDeniedException denied) {
            throw denied;
        } catch (SecurityException denied) {
            // The application may recheck grants under transaction locks after the initial authorization.
            throw new AccessDeniedException("Operational permission denied");
        }
    }
    private AsslExecutionResult executeTransaction(AsslCommand command, SecurityContext actor) {
        return mutations.transact(command, actor, transaction -> {
            authorize(command, actor, transaction);
            boolean exists = transaction.exists(command.target());
            Action action;
            if (command instanceof AsslCommand.Create create) {
                if (exists && !create.allowOverwrite()) throw fault(ALREADY_EXISTS, "Object already exists");
                action = exists ? Action.REPLACED : Action.CREATED;
            } else if (command instanceof AsslCommand.Alter alter) {
                if (!exists && !alter.allowCreate()) throw fault(NOT_FOUND, "Object not found");
                // Database creation through AllowCreate has the same administrator requirement as Create.
                if (!exists && command.target().last().type() == AsslObjectType.DATABASE) requireAdministrator(actor);
                if (!exists && command.target().databaseId().isEmpty()) throw fault(NOT_FOUND, "Server Role not found");
                action = exists ? Action.ALTERED : Action.CREATED;
            } else {
                if (!exists) throw fault(NOT_FOUND, "Object not found");
                action = Action.DELETED;
            }
            var mapper = mappers.get(command.target().last().type());
            if (mapper == null) transaction.mutate(command, action);
            else {
                AsslElement definition = command instanceof AsslCommand.Create create ? create.definition()
                    : command instanceof AsslCommand.Alter alter ? alter.definition() : null;
                transaction.mutate(new MappedMutation(command, action,
                    definition == null ? Optional.empty() : Optional.of(mapper.map(command.target().last().type(), definition))));
            }
            return new AsslExecutionResult(action, command.target());
        });
    }
    private void authorize(AsslCommand command, SecurityContext actor, Transaction transaction) {
        if (command.target().databaseId().isEmpty()
            || command instanceof AsslCommand.Create && command.target().last().type() == AsslObjectType.DATABASE) {
            requireAdministrator(actor);
            return;
        }
        Optional<UUID> database = transaction.databaseIdentity(command.target());
        if (database.isEmpty()) {
            // No per-database grant can authorize creating a missing Database.
            requireAdministrator(actor);
            return;
        }
        try { authorization.requireDatabasePermission(actor, database.get(), OperationalPermission.ADMINISTER); }
        catch (SecurityException denied) { throw new AccessDeniedException("Operational permission denied"); }
    }
    private void requireAdministrator(SecurityContext actor) {
        try { authorization.requireServerAdministrator(actor); }
        catch (SecurityException denied) { throw new AccessDeniedException("Operational permission denied"); }
    }
    private static AsslParseException fault(AsslParseException.Category category, String message) {
        return new AsslParseException(category, message);
    }
}
