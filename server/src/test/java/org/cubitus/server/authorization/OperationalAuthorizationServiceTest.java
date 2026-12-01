package org.cubitus.server.authorization;

import java.util.*;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class OperationalAuthorizationServiceTest {
    private static final UUID DATABASE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final PrincipalIdentity ADMIN = new PrincipalIdentity("issuer", "administrator");
    private static final PrincipalIdentity USER = new PrincipalIdentity("issuer", "subject");
    private final AuthorizationTestStore store = new AuthorizationTestStore(ADMIN);
    private final OperationalAuthorizationService service = new OperationalAuthorizationService(store, store);
    private static SecurityContext context(PrincipalIdentity identity) {
        return new SecurityContext(identity.issuer(), identity.subject());
    }

    @Test public void serverAdministratorSpansDatabasesButCannotExecuteProcess() {
        service.requireServerAdministrator(context(ADMIN));
        for (UUID database : List.of(DATABASE, UUID.randomUUID())) {
            service.requireDatabasePermission(context(ADMIN), database, OperationalPermission.ADMINISTER);
            assertTrue(service.canReadDefinition(context(ADMIN), database));
            assertThrows(SecurityException.class, () -> service.requireDatabasePermission(context(ADMIN), database, OperationalPermission.PROCESS));
        }
    }
    @Test public void administerImpliesReadDefinitionOnlyInTheGrantedDatabase() {
        store.grants.put(DATABASE, Set.of(OperationalPermission.ADMINISTER));
        service.requireDatabasePermission(context(USER), DATABASE, OperationalPermission.ADMINISTER);
        service.requireDatabasePermission(context(USER), DATABASE, OperationalPermission.READ_DEFINITION);
        assertTrue(service.canReadDefinition(context(USER), DATABASE));
        assertFalse(service.canReadDefinition(context(USER), UUID.randomUUID()));
        assertThrows(SecurityException.class, () -> service.requireServerAdministrator(context(USER)));
    }
    @Test public void readDefinitionPermitsDiscoveryButNeverMutation() {
        store.grants.put(DATABASE, Set.of(OperationalPermission.READ_DEFINITION));
        assertTrue(service.canReadDefinition(context(USER), DATABASE));
        assertThrows(SecurityException.class, () -> service.requireDatabasePermission(context(USER), DATABASE, OperationalPermission.ADMINISTER));
    }
    @Test public void processAndNoPermissionGrantNoExecutableAction() {
        for (Set<OperationalPermission> grants : List.of(Set.of(OperationalPermission.PROCESS), Set.<OperationalPermission>of())) {
            store.grants.put(DATABASE, grants);
            assertFalse(service.canReadDefinition(context(USER), DATABASE));
            for (OperationalPermission permission : OperationalPermission.values()) {
                assertThrows(SecurityException.class, () -> service.requireDatabasePermission(context(USER), DATABASE, permission));
            }
        }
    }
    @Test public void wrongIssuerOrSubjectNeverMatchesIncludingCaseAndWhitespace() {
        store.grants.put(DATABASE, Set.of(OperationalPermission.ADMINISTER));
        for (SecurityContext impostor : List.of(new SecurityContext("Issuer", "subject"),
            new SecurityContext("issuer/", "subject"), new SecurityContext("issuer", "Subject"),
            new SecurityContext("issuer", "subject "), new SecurityContext("issuer", "Administrators"))) {
            assertFalse(service.canReadDefinition(impostor, DATABASE));
            assertThrows(SecurityException.class, () -> service.requireServerAdministrator(impostor));
        }
    }
    @Test public void missingOrInvalidCurrentIdentityFailsClosed() {
        for (SecurityContext invalid : Arrays.asList(null, new SecurityContext(null, "subject"),
            new SecurityContext("issuer", " "))) {
            assertFalse(service.canReadDefinition(invalid, DATABASE));
            assertThrows(SecurityException.class, () -> service.requireServerAdministrator(invalid));
            assertThrows(SecurityException.class, () -> service.requireDatabasePermission(invalid, DATABASE, OperationalPermission.ADMINISTER));
        }
    }
    @Test public void authorizationUsesCurrentMembershipForEveryRequest() {
        assertTrue(service.canReadDefinition(context(ADMIN), DATABASE));
        store.administrators.remove(ADMIN);
        assertFalse(service.canReadDefinition(context(ADMIN), DATABASE));
        assertThrows(SecurityException.class, () -> service.requireServerAdministrator(context(ADMIN)));
    }
    @Test public void permissionRepositoryFailureDoesNotGrantAccess() {
        store.unavailable = true;
        assertThrows(IllegalStateException.class, () -> service.canReadDefinition(context(USER), DATABASE));
    }
}
