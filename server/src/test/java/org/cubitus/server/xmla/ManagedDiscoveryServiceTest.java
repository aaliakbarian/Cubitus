package org.cubitus.server.xmla;

import java.util.*;
import org.cubitus.server.authorization.*;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManagedDiscoveryServiceTest {
    private static final UUID DB = new UUID(0, 1);
    private static final PrincipalIdentity ADMIN = new PrincipalIdentity("issuer", "admin");
    private static final PrincipalIdentity READER = new PrincipalIdentity("issuer", "reader");
    private static final PrincipalIdentity MANAGER = new PrincipalIdentity("issuer", "manager");
    private final ManagedModel empty = new ManagedModel(ManagedDatabase.create(DB, "db", "Empty"),
        List.of(), List.of(), List.of(), List.of());
    private final ServerAdministratorRepository administrators = new ServerAdministratorRepository() {
        public Optional<ServerAdministrator> findBootstrap() { return Optional.empty(); }
        public boolean isAdministrator(PrincipalIdentity identity) { return ADMIN.equals(identity); }
        public List<ServerAdministrator> list() { return List.of(); }
        public ServerAdministrator insertBootstrapIfAbsent(PrincipalIdentity identity) { throw new UnsupportedOperationException(); }
    };
    private final OperationalPermissionRepository permissions = new OperationalPermissionRepository() {
        public Set<OperationalPermission> permissionsFor(PrincipalIdentity identity, UUID databaseId) {
            if (!DB.equals(databaseId)) return Set.of();
            if (READER.equals(identity)) return Set.of(OperationalPermission.READ_DEFINITION);
            if (MANAGER.equals(identity)) return Set.of(OperationalPermission.ADMINISTER);
            return Set.of();
        }
        public void replaceAdministratorMembers(PrincipalIdentity actor, List<PrincipalIdentity> members) { throw new UnsupportedOperationException(); }
    };
    private final ManagedDiscoveryService service = new ManagedDiscoveryService(
        new OperationalAuthorizationService(administrators, permissions),
        id -> "db".equals(id) ? Optional.of(new ManagedDiscoveryService.Snapshot(empty, List.of())) : Optional.empty());
    private final ManagedDiscoveryRequest request = new ManagedDiscoveryRequest(
        new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "db"))),
        ManagedDiscoveryRequest.Expansion.EXPAND_FULL);
    @Test public void operationalPermissionsCanDiscoverEmptyNonQueryableDatabase() {
        for (PrincipalIdentity actor : List.of(ADMIN, READER, MANAGER)) {
            String xml = service.discover(new SecurityContext(actor.issuer(), actor.subject()), request);
            assertTrue(xml.contains("Empty"));
        }
    }
    @Test public void deniedAndWrongIssuerCannotDiscover() {
        assertThrows(SecurityException.class, () -> service.discover(new SecurityContext("issuer", "denied"), request));
        assertThrows(SecurityException.class, () -> service.discover(new SecurityContext("other", "reader"), request));
    }
    @Test public void fixedServerRoleRequiresServerAdministrator() {
        var fixed = new ManagedDiscoveryRequest(new AsslObjectPath(List.of(
            new AsslObjectPath.Segment(AsslObjectType.ROLE, "Administrators"))),
            ManagedDiscoveryRequest.Expansion.EXPAND_FULL);
        assertThrows(SecurityException.class, () -> service.discover(new SecurityContext("issuer", "reader"), fixed));
        assertThrows(SecurityException.class, () -> service.discover(new SecurityContext("wrong", "admin"), fixed));
        String xml = service.discover(new SecurityContext("issuer", "admin"), fixed);
        assertTrue(xml.contains("Administrators"));
        var withMembers = new ManagedDiscoveryService(new OperationalAuthorizationService(administrators, permissions),
            id -> Optional.empty(), () -> List.of(new ServerAdministrator(ADMIN, true,
                java.time.Instant.EPOCH, java.time.Instant.EPOCH)));
        String withMember = withMembers.discover(new SecurityContext("issuer", "admin"), fixed);
        assertTrue(withMember.contains("<Members>")); assertTrue(withMember.contains("<Name>admin</Name>"));
        assertFalse(withMember.contains("issuer")); assertFalse(withMember.contains("1970"));
    }
}
