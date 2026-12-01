package org.cubitus.server.authorization;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface OperationalPermissionRepository {
    Set<OperationalPermission> permissionsFor(PrincipalIdentity identity, UUID databaseId);

    /** Rechecks current actor authority and preserves bootstrap membership in one transaction. */
    void replaceAdministratorMembers(PrincipalIdentity actor, List<PrincipalIdentity> members);
}
