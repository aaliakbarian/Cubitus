package org.cubitus.server.security;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import mondrian.olap.MondrianDef;

public final class CatalogRoleResolver implements RoleResolver {
    @Override public List<String> resolve(SecurityContext context, MondrianDef.Schema schema) {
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
