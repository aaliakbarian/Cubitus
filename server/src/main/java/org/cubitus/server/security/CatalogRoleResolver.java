package org.cubitus.server.security;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import mondrian.olap.MondrianDef;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.cubitus.server.authorization.OperationalPermission;
import org.cubitus.server.authorization.PrincipalIdentity;

public final class CatalogRoleResolver implements RoleResolver {
    private static final Pattern BOUNDARY_WHITESPACE = Pattern.compile("(?U)(^\\s|\\s$)");
    @FunctionalInterface public interface AuthorizationSource {
        ResolvedAuthorization resolve(PrincipalIdentity identity, UUID databaseId, long securityVersion);
    }
    public record ResolvedAuthorization(PrincipalIdentity identity, UUID databaseId, long securityVersion,
        List<String> roleNames, Set<OperationalPermission> permissions) {
        public ResolvedAuthorization {
            Objects.requireNonNull(identity); Objects.requireNonNull(databaseId);
            roleNames = List.copyOf(roleNames); permissions = Set.copyOf(permissions);
            if (securityVersion < 0 || roleNames.stream().anyMatch(name -> name == null || name.isBlank())
                || new java.util.HashSet<>(roleNames).size() != roleNames.size()) throw new IllegalArgumentException("Invalid resolved authorization");
        }
    }
    private final AuthorizationSource managed;
    /** Explicit external-catalog compatibility mode retains Phase 2 membership behavior. */
    public CatalogRoleResolver() { managed = null; }
    public CatalogRoleResolver(AuthorizationSource managed) { this.managed = Objects.requireNonNull(managed); }
    public ResolvedAuthorization resolve(SecurityContext context, UUID databaseId, long securityVersion) {
        if (managed == null || context == null || context.issuer() == null || context.issuer().isBlank()
            || context.subject() == null || context.subject().isBlank()
            || BOUNDARY_WHITESPACE.matcher(context.issuer()).find() || BOUNDARY_WHITESPACE.matcher(context.subject()).find()
            || databaseId == null || securityVersion < 0) throw new AccessDeniedException("Catalog access denied");
        var identity = new PrincipalIdentity(context.issuer(), context.subject());
        var resolved = managed.resolve(identity, databaseId, securityVersion);
        if (resolved == null || !identity.equals(resolved.identity()) || !databaseId.equals(resolved.databaseId())
            || securityVersion != resolved.securityVersion() || resolved.roleNames().isEmpty()) throw new AccessDeniedException("Catalog access denied");
        return resolved;
    }
    @Override public List<String> resolve(SecurityContext context, MondrianDef.Schema schema) {
        if (managed != null) throw new AccessDeniedException("Managed catalog identity is required");
        if (context == null || context.subject() == null || context.subject().isBlank()) {
            throw new AccessDeniedException("Catalog access denied");
        }
        Set<String> names = new LinkedHashSet<>();
        if (schema != null && schema.roles != null) {
            for (MondrianDef.Role role : schema.roles) {
                if (role.members == null) {
                    continue;
                }
                for (MondrianDef.RoleMember member : role.members) {
                    if (context.subject().equals(member.name)) {
                        names.add(role.name);
                        break;
                    }
                }
            }
        }
        if (names.isEmpty()) {
            throw new AccessDeniedException("Catalog access denied");
        }
        return List.copyOf(names);
    }
}
