package org.cubitus.server.authorization;

public interface KeycloakAdminClient {
    PrincipalIdentity ensureUser(String username, char[] password);
}
