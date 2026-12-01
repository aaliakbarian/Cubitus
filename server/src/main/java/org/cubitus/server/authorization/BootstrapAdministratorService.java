package org.cubitus.server.authorization;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

/** Invoke after metadata migrations complete and before exposing managed administration. */
public final class BootstrapAdministratorService {
    private final ServerAdministratorRepository repository;
    private final Supplier<BootstrapConfiguration> configuration;
    private final Supplier<KeycloakAdminClient> keycloak;

    public BootstrapAdministratorService(ServerAdministratorRepository repository,
        Supplier<BootstrapConfiguration> configuration, KeycloakAdminClient keycloak) {
        this(repository, configuration, fixed(keycloak));
    }

    public BootstrapAdministratorService(ServerAdministratorRepository repository,
        Supplier<BootstrapConfiguration> configuration, Supplier<KeycloakAdminClient> keycloak) {
        this.repository = Objects.requireNonNull(repository);
        this.configuration = Objects.requireNonNull(configuration);
        this.keycloak = Objects.requireNonNull(keycloak);
    }

    public ServerAdministrator ensureBootstrapAdministrator() {
        var existing = repository.findBootstrap();
        if (existing.isPresent()) return existing.get();
        BootstrapConfiguration config = configuration.get();
        char[] password = BootstrapConfiguration.readPassword(config.passwordFile());
        try {
            PrincipalIdentity identity = Objects.requireNonNull(keycloak.get())
                .ensureUser(config.username(), password);
            return repository.insertBootstrapIfAbsent(identity);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static Supplier<KeycloakAdminClient> fixed(KeycloakAdminClient keycloak) {
        Objects.requireNonNull(keycloak);
        return () -> keycloak;
    }
}
