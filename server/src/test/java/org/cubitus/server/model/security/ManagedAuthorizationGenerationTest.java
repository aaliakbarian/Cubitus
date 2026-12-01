package org.cubitus.server.model.security;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.cubitus.server.authorization.*;
import org.cubitus.server.security.*;
import org.junit.Test;
import static org.cubitus.server.model.security.SecurityFixtures.*;
import static org.junit.Assert.*;

public class ManagedAuthorizationGenerationTest {
    @Test public void exactIdentityAndGenerationResolveAllRolesAndOperationalPermissions() {
        var resolver = new CatalogRoleResolver((identity, database, version) -> {
            assertEquals(new PrincipalIdentity("issuer", "Subject"), identity); assertEquals(DB, database); assertEquals(4, version);
            return new CatalogRoleResolver.ResolvedAuthorization(identity, database, version, List.of("Readers", "Auditors"),
                Set.of(OperationalPermission.READ_DEFINITION));
        });
        var resolved = resolver.resolve(new SecurityContext("issuer", "Subject"), DB, 4);
        assertEquals(List.of("Readers", "Auditors"), resolved.roleNames());
        assertEquals(Set.of(OperationalPermission.READ_DEFINITION), resolved.permissions());
        var bad = new CatalogRoleResolver((identity, database, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(new PrincipalIdentity("other", "Subject"), database, version,
                List.of("Readers"), Set.of()));
        assertThrows(AccessDeniedException.class, () -> bad.resolve(new SecurityContext("issuer", "Subject"), DB, 4));
    }
    @Test public void nextRequestRebindsChangedGenerationAndUnchangedGenerationDoesNotResolveAgain() {
        AtomicInteger loads = new AtomicInteger();
        var resolver = new CatalogRoleResolver((identity, database, version) -> {
            loads.incrementAndGet(); return new CatalogRoleResolver.ResolvedAuthorization(identity, database, version,
                version == 1 ? List.of("Readers", "Auditors") : List.of("Auditors"), Set.of());
        });
        var context = new SecurityContext("issuer", "Subject");
        var session = new Session(resolver.resolve(context, DB, 1));
        SecuredConnectionFactory.refreshManagedSession(resolver, context, 1, session);
        assertEquals(1, loads.get()); assertEquals(0, session.rebinds);
        SecuredConnectionFactory.refreshManagedSession(resolver, context, 2, session);
        assertEquals(2, loads.get()); assertEquals(List.of("Auditors"), session.authorization.roleNames());
        assertEquals(2, session.authorization.securityVersion()); assertEquals(1, session.rebinds);
    }
    @Test public void removedMembershipOrUnrebindableSessionInvalidatesBeforeExecution() {
        var identity = new PrincipalIdentity("issuer", "Subject");
        var previous = new CatalogRoleResolver.ResolvedAuthorization(identity, DB, 1, List.of("Readers"), Set.of());
        var resolver = new CatalogRoleResolver((principal, database, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(principal, database, version, List.of(), Set.of()));
        var removed = new Session(previous);
        assertThrows(AccessDeniedException.class, () -> SecuredConnectionFactory.refreshManagedSession(resolver,
            new SecurityContext("issuer", "Subject"), 2, removed));
        assertTrue(removed.invalidated); assertEquals(0, removed.rebinds);
        var valid = new CatalogRoleResolver((principal, database, version) ->
            new CatalogRoleResolver.ResolvedAuthorization(principal, database, version, List.of("Auditors"), Set.of()));
        var cannotRebind = new Session(previous); cannotRebind.canRebind = false;
        assertThrows(AccessDeniedException.class, () -> SecuredConnectionFactory.refreshManagedSession(valid,
            new SecurityContext("issuer", "Subject"), 2, cannotRebind));
        assertTrue(cannotRebind.invalidated);
    }
    @Test public void emptyOrMismatchedAuthorizationCannotBeReusedAtUnchangedVersion() {
        var resolver = new CatalogRoleResolver((principal, database, version) -> { throw new AssertionError("must reject before lookup"); });
        var identity = new PrincipalIdentity("issuer", "Subject");
        for (var previous : List.of(
            new CatalogRoleResolver.ResolvedAuthorization(identity, DB, 1, List.of(), Set.of()),
            new CatalogRoleResolver.ResolvedAuthorization(new PrincipalIdentity("other", "Subject"), DB, 1, List.of("Readers"), Set.of()))) {
            var session = new Session(previous);
            assertThrows(AccessDeniedException.class, () -> SecuredConnectionFactory.refreshManagedSession(resolver,
                new SecurityContext("issuer", "Subject"), 1, session));
            assertTrue(session.invalidated);
        }
    }
    @Test public void managedRoleMemberRejectsPhaseTwoUnicodeBoundaryWhitespace() {
        for (String subject : List.of(" Subject", "Subject ", "\u00a0Subject", "Subject\u00a0", "\u2003Subject", "Subject\u2003"))
            assertThrows(org.cubitus.server.ddl.AsslParseException.class, () -> new ManagedRoleMember("issuer", subject));
    }
    @Test public void managedResolverRejectsPhaseTwoUnicodeBoundaryWhitespaceWithoutResolvingIt() {
        var loads = new AtomicInteger();
        var resolver = new CatalogRoleResolver((principal, database, version) -> {
            loads.incrementAndGet(); return new CatalogRoleResolver.ResolvedAuthorization(principal, database, version,
                List.of("Readers"), Set.of());
        });
        for (String subject : List.of(" Subject", "Subject ", "\u00a0Subject", "Subject\u00a0", "\u2003Subject", "Subject\u2003")) {
            assertThrows(AccessDeniedException.class, () -> resolver.resolve(new SecurityContext("issuer", subject), DB, 1));
        }
        assertEquals(0, loads.get());
    }
    static final class Session implements SecuredConnectionFactory.ManagedSession {
        CatalogRoleResolver.ResolvedAuthorization authorization; boolean canRebind = true, invalidated; int rebinds;
        Session(CatalogRoleResolver.ResolvedAuthorization authorization) { this.authorization = authorization; }
        public CatalogRoleResolver.ResolvedAuthorization authorization() { return authorization; }
        public boolean rebind(CatalogRoleResolver.ResolvedAuthorization next) {
            rebinds++; if (!canRebind) return false; authorization = next; return true;
        }
        public void invalidate() { invalidated = true; }
    }
}
