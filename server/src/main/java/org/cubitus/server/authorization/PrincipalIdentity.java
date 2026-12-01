package org.cubitus.server.authorization;

/** Exact issuer-qualified OIDC identity; never normalize either component. */
public record PrincipalIdentity(String issuer, String subject) {
    public PrincipalIdentity {
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("Principal issuer and subject are required");
        }
    }
}
