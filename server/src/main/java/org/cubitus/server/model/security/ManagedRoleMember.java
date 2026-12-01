package org.cubitus.server.model.security;

import java.util.regex.Pattern;

/** An exact validated OIDC identity, never a username, group, or token role. */
public record ManagedRoleMember(String issuer, String subject) {
    private static final Pattern BOUNDARY_WHITESPACE = Pattern.compile("(?U)(^\\s|\\s$)");
    public ManagedRoleMember {
        ManagedRole.text(issuer); ManagedRole.text(subject);
        if (BOUNDARY_WHITESPACE.matcher(issuer).find() || BOUNDARY_WHITESPACE.matcher(subject).find()) throw ManagedRole.invalid();
    }
}
