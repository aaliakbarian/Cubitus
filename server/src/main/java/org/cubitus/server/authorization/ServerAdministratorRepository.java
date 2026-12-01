package org.cubitus.server.authorization;

import java.util.List;
import java.util.Optional;

public interface ServerAdministratorRepository {
    Optional<ServerAdministrator> findBootstrap();
    boolean isAdministrator(PrincipalIdentity identity);
    List<ServerAdministrator> list();
    /** Returns the persisted winner, including when another bootstrap wins concurrently. */
    ServerAdministrator insertBootstrapIfAbsent(PrincipalIdentity identity);
}
