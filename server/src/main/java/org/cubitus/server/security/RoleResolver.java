package org.cubitus.server.security;

import java.util.List;
import mondrian.olap.MondrianDef;

public interface RoleResolver {
    /** Returns every matching catalog role in catalog order, or denies access. */
    List<String> resolve(SecurityContext context, MondrianDef.Schema schema);
}
