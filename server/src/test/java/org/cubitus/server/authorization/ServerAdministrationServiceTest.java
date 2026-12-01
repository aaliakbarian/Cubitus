package org.cubitus.server.authorization;

import java.util.*;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class ServerAdministrationServiceTest {
    private static final PrincipalIdentity BOOTSTRAP = new PrincipalIdentity("issuer", "bootstrap");
    private static final PrincipalIdentity OTHER = new PrincipalIdentity("issuer", "other");
    private static final SecurityContext ACTOR = new SecurityContext("issuer", "bootstrap");
    private final AuthorizationTestStore store = new AuthorizationTestStore(BOOTSTRAP);
    private final ServerAdministrationService service = new ServerAdministrationService(new OperationalAuthorizationService(store, store), store);

    @Test public void currentAdministratorCanReplaceOtherMembers() {
        service.replaceMembers(ACTOR, List.of(BOOTSTRAP, OTHER));
        assertTrue(store.isAdministrator(OTHER));
        service.replaceMembers(ACTOR, List.of(BOOTSTRAP));
        assertFalse(store.isAdministrator(OTHER));
    }
    @Test public void bootstrapMemberCannotRemoveItselfOrBeReplacedByAnotherIssuer() {
        for (List<PrincipalIdentity> members : List.of(List.<PrincipalIdentity>of(), List.of(OTHER),
            List.of(new PrincipalIdentity("different", "bootstrap"), OTHER))) {
            assertThrows(IllegalArgumentException.class, () -> service.replaceMembers(ACTOR, members));
            assertEquals(Set.of(BOOTSTRAP), store.administrators);
        }
    }
    @Test public void nonBootstrapAdministratorMayRemoveItselfAndLosesNextRequestAuthority() {
        service.replaceMembers(ACTOR, List.of(BOOTSTRAP, OTHER));
        SecurityContext other = new SecurityContext("issuer", "other");
        service.replaceMembers(other, List.of(BOOTSTRAP));
        assertThrows(SecurityException.class, () -> service.replaceMembers(other, List.of(BOOTSTRAP, OTHER)));
        assertEquals(Set.of(BOOTSTRAP), store.administrators);
    }
    @Test public void nonAdministratorAndWrongIssuerCannotReplaceMembers() {
        for (SecurityContext actor : Arrays.asList(null, new SecurityContext("Issuer", "bootstrap"), new SecurityContext("issuer", "other"))) {
            assertThrows(SecurityException.class, () -> service.replaceMembers(actor, List.of(BOOTSTRAP, OTHER)));
            assertEquals(Set.of(BOOTSTRAP), store.administrators);
        }
    }
    @Test public void duplicateOrAnyInvalidProposedMemberRejectsTheWholeReplacement() {
        for (List<PrincipalIdentity> members : Arrays.asList(null, List.of(BOOTSTRAP, OTHER, OTHER),
            Arrays.asList(BOOTSTRAP, OTHER, null))) {
            assertThrows(IllegalArgumentException.class, () -> service.replaceMembers(ACTOR, members));
            assertEquals(Set.of(BOOTSTRAP), store.administrators);
        }
    }
}
