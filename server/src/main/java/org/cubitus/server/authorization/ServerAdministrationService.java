package org.cubitus.server.authorization;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.cubitus.server.security.SecurityContext;

/** Membership-only administration of the fixed ASSL Role ID/Name Administrators. */
public final class ServerAdministrationService {
    private final OperationalAuthorizationService authorization;
    private final OperationalPermissionRepository repository;

    public ServerAdministrationService(OperationalAuthorizationService authorization, OperationalPermissionRepository repository) {
        this.authorization = Objects.requireNonNull(authorization);
        this.repository = Objects.requireNonNull(repository);
    }

    public void replaceMembers(SecurityContext actor, List<PrincipalIdentity> members) {
        authorization.requireServerAdministrator(actor);
        if (members == null || members.stream().anyMatch(Objects::isNull)
            || new HashSet<>(members).size() != members.size()) {
            throw new IllegalArgumentException("Administrator membership must contain unique valid identities");
        }
        repository.replaceAdministratorMembers(OperationalAuthorizationService.identity(actor), List.copyOf(members));
    }
}
