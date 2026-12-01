package org.cubitus.server.authorization;

import java.time.Instant;
import java.util.Objects;

public record ServerAdministrator(PrincipalIdentity identity, boolean bootstrap, Instant createdAt, Instant updatedAt) {
    public ServerAdministrator {
        Objects.requireNonNull(identity);
        Objects.requireNonNull(createdAt);
        Objects.requireNonNull(updatedAt);
    }
}
