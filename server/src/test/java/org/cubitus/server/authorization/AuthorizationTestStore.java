package org.cubitus.server.authorization;

import java.time.Instant;
import java.util.*;

/** In-memory persistence boundary for service behavior; JDBC atomicity has separate tests. */
final class AuthorizationTestStore implements ServerAdministratorRepository, OperationalPermissionRepository {
    final PrincipalIdentity bootstrap;
    final Set<PrincipalIdentity> administrators = new HashSet<>();
    final Map<UUID, Set<OperationalPermission>> grants = new HashMap<>();
    boolean unavailable;
    AuthorizationTestStore(PrincipalIdentity bootstrap) {
        this.bootstrap = bootstrap;
        administrators.add(bootstrap);
    }
    public Optional<ServerAdministrator> findBootstrap() { return Optional.of(record(bootstrap)); }
    public boolean isAdministrator(PrincipalIdentity identity) { return administrators.contains(identity); }
    public List<ServerAdministrator> list() { return administrators.stream().map(this::record).toList(); }
    private ServerAdministrator record(PrincipalIdentity identity) {
        return new ServerAdministrator(identity, identity.equals(bootstrap), Instant.EPOCH, Instant.EPOCH);
    }
    public ServerAdministrator insertBootstrapIfAbsent(PrincipalIdentity identity) { throw new UnsupportedOperationException(); }
    public Set<OperationalPermission> permissionsFor(PrincipalIdentity identity, UUID databaseId) {
        if (unavailable) throw new IllegalStateException("unavailable");
        return identity.equals(new PrincipalIdentity("issuer", "subject")) ? grants.getOrDefault(databaseId, Set.of()) : Set.of();
    }
    public void replaceAdministratorMembers(PrincipalIdentity actor, List<PrincipalIdentity> members) {
        if (!administrators.contains(actor)) throw new SecurityException("Permission denied");
        if (!members.contains(bootstrap)) throw new IllegalArgumentException("Bootstrap member is required");
        administrators.clear();
        administrators.addAll(members);
    }
}
