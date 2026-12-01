package org.cubitus.server.model.security;

import java.util.List;
import mondrian.olap.MondrianDef;
import org.cubitus.server.model.ManagedModel;

/** Compiler-owned runtime adapter, never a public discovery representation. */
public record ManagedModelSecurityProjection(ManagedModel model, List<MondrianDef.Role> roles) {
    public ManagedModelSecurityProjection { java.util.Objects.requireNonNull(model); roles = List.copyOf(roles); }
}
