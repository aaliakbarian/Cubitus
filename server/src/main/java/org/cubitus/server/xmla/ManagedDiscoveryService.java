package org.cubitus.server.xmla;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.cubitus.server.authorization.OperationalAuthorizationService;
import org.cubitus.server.authorization.OperationalPermission;
import org.cubitus.server.authorization.ServerAdministrator;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.security.ManagedRole;
import org.cubitus.server.security.SecurityContext;

/** Reads current authoritative public metadata independently of queryable generations. */
public final class ManagedDiscoveryService {
    public record Snapshot(ManagedModel model, List<ManagedRole> roles) {
        public Snapshot { Objects.requireNonNull(model); roles = List.copyOf(roles); }
    }
    private final OperationalAuthorizationService authorization;
    private final Function<String, Optional<Snapshot>> snapshots;
    private final Supplier<List<ServerAdministrator>> administrators;
    public ManagedDiscoveryService(OperationalAuthorizationService authorization,
        Function<String, Optional<Snapshot>> snapshots) {
        this(authorization, snapshots, List::of);
    }
    public ManagedDiscoveryService(OperationalAuthorizationService authorization,
        Function<String, Optional<Snapshot>> snapshots, Supplier<List<ServerAdministrator>> administrators) {
        this.authorization = Objects.requireNonNull(authorization);
        this.snapshots = Objects.requireNonNull(snapshots);
        this.administrators = Objects.requireNonNull(administrators);
    }
    public String discover(SecurityContext actor, ManagedDiscoveryRequest request) {
        return discover(actor, request, null);
    }
    public String discover(SecurityContext actor, ManagedDiscoveryRequest request, String catalog) {
        if (request.target().databaseId().isEmpty()) {
            if (catalog != null) throw new ManagedDiscoveryClientException();
            authorization.requireServerAdministrator(actor);
            return new AsslMetadataSerializer().serializeAdministrators(administrators.get(), request);
        }
        String databaseId = request.target().databaseId().orElseThrow(
            ManagedDiscoveryClientException::new);
        Snapshot snapshot = snapshots.apply(databaseId).orElseThrow(
            ManagedDiscoveryClientException::new);
        authorization.requireDatabasePermission(actor, snapshot.model().database().id(), OperationalPermission.READ_DEFINITION);
        if (catalog != null && !catalog.equals(snapshot.model().database().name()))
            throw new ManagedDiscoveryClientException();
        return new AsslMetadataSerializer().serialize(snapshot.model(), snapshot.roles(), request);
    }
}
