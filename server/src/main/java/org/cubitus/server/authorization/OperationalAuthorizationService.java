package org.cubitus.server.authorization;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.cubitus.server.security.SecurityContext;

/** Current request operational authorization, independent of Mondrian query Roles. */
public final class OperationalAuthorizationService {
    private final ServerAdministratorRepository administrators;
    private final OperationalPermissionRepository permissions;

    public OperationalAuthorizationService(ServerAdministratorRepository administrators,
        OperationalPermissionRepository permissions) {
        this.administrators = Objects.requireNonNull(administrators);
        this.permissions = Objects.requireNonNull(permissions);
    }

    public void requireServerAdministrator(SecurityContext context) {
        if (!administrators.isAdministrator(identity(context))) throw denied();
    }

    public void requireDatabasePermission(SecurityContext context, UUID databaseId, OperationalPermission permission) {
        PrincipalIdentity identity = identity(context);
        Objects.requireNonNull(databaseId, "Database identity is required");
        Objects.requireNonNull(permission, "Permission is required");
        // Even a Server Administrator cannot turn the compatibility flag into an executable action.
        if (permission == OperationalPermission.PROCESS) throw denied();
        if (administrators.isAdministrator(identity)) return;
        Set<OperationalPermission> granted = permissions.permissionsFor(identity, databaseId);
        if (granted.contains(permission)
            || permission == OperationalPermission.READ_DEFINITION && granted.contains(OperationalPermission.ADMINISTER)) return;
        throw denied();
    }

    public boolean canReadDefinition(SecurityContext context, UUID databaseId) {
        try {
            requireDatabasePermission(context, databaseId, OperationalPermission.READ_DEFINITION);
            return true;
        } catch (SecurityException denied) {
            return false;
        }
    }

    static PrincipalIdentity identity(SecurityContext context) {
        if (context == null) throw denied();
        try { return new PrincipalIdentity(context.issuer(), context.subject()); }
        catch (IllegalArgumentException invalid) { throw denied(); }
    }

    private static SecurityException denied() { return new SecurityException("Operational permission denied"); }
}
