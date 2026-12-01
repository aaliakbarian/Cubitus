package org.cubitus.server.metadata;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.cubitus.server.authorization.PrincipalIdentity;
import org.cubitus.server.authorization.BootstrapAdministratorProtectedException;
import org.cubitus.server.authorization.ServerAdministrationService;
import org.cubitus.server.ddl.*;
import org.cubitus.server.model.security.AsslSecurityMapper;
import org.cubitus.server.security.SecurityContext;

/** Routes the fixed server Administrators Role outside database model mutation. */
public final class ManagedAsslMutationRouter implements AsslCommandDispatcher.MutationService {
    private static final String ADMINISTRATORS = "Administrators";
    private final AsslCommandDispatcher.MutationService database;
    private final ServerAdministrationService administration;

    public ManagedAsslMutationRouter(AsslCommandDispatcher.MutationService database,
        ServerAdministrationService administration) {
        this.database = Objects.requireNonNull(database);
        this.administration = Objects.requireNonNull(administration);
    }

    @Override public AsslCommandDispatcher.AsslExecutionResult transact(AsslCommand command,
        SecurityContext actor, AsslCommandDispatcher.TransactionWork work) {
        if (command.target().databaseId().isPresent()) return database.transact(command, actor, work);
        return work.apply(new ServerAdministratorsTransaction(actor));
    }

    private final class ServerAdministratorsTransaction implements AsslCommandDispatcher.Transaction {
        private final SecurityContext actor;
        private ServerAdministratorsTransaction(SecurityContext actor) { this.actor = Objects.requireNonNull(actor); }

        @Override public Optional<UUID> databaseIdentity(AsslObjectPath path) { return Optional.empty(); }

        @Override public boolean exists(AsslObjectPath path) {
            return path.segments().size() == 1
                && path.last().type() == AsslObjectType.ROLE
                && ADMINISTRATORS.equals(path.last().id());
        }

        @Override public void mutate(AsslCommand command, AsslCommandDispatcher.Action action) {
            throw unsupported();
        }

        @Override public void mutate(AsslCommandDispatcher.MappedMutation mutation) {
            if (!(mutation.command() instanceof AsslCommand.Alter)
                || mutation.action() != AsslCommandDispatcher.Action.ALTERED
                || !(mutation.definition().orElse(null) instanceof AsslSecurityMapper.RoleDefinition role)
                || !ADMINISTRATORS.equals(role.id()) || !ADMINISTRATORS.equals(role.name())) {
                throw unsupported();
            }
            List<PrincipalIdentity> members = role.members().stream()
                .map(member -> new PrincipalIdentity(member.issuer(), member.subject()))
                .toList();
            try {
                administration.replaceMembers(actor, members);
            } catch (BootstrapAdministratorProtectedException protectedMember) {
                throw new AsslParseException(AsslParseException.Category.BOOTSTRAP_PROTECTED,
                    "Bootstrap administrator cannot be removed");
            }
        }
    }

    private static AsslParseException unsupported() {
        return new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
            "Only Administrators membership may be altered at server scope");
    }
}
