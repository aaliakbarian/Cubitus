package org.cubitus.server.security;

import java.util.List;
import mondrian.olap.MondrianDef;
import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogRoleResolverTest {
    private final RoleResolver resolver = new CatalogRoleResolver();

    @Test public void exactSubjectReturnsOneRole() {
        assertEquals(List.of("WidgetAccess"), resolver.resolve(context("Subject-A"),
            schema(role("WidgetAccess", "Subject-A"))));
    }

    @Test public void caseDifferentOrWhitespaceDifferentSubjectIsDenied() {
        MondrianDef.Schema schema = schema(role("WidgetAccess", "Subject-A"));
        for (String subject : List.of("subject-a", " Subject-A", "Subject-A ")) {
            assertThrows(AccessDeniedException.class, () -> resolver.resolve(context(subject), schema));
        }
        assertThrows(AccessDeniedException.class, () -> resolver.resolve(context("Subject-A"),
            schema(role("WidgetAccess", " Subject-A "))));
    }

    @Test public void multipleMatchesReturnAllRolesInCatalogOrder() {
        assertEquals(List.of("WidgetAccess", "GadgetAccess"), resolver.resolve(context("Subject-A"),
            schema(role("WidgetAccess", "Subject-A"), role("OtherAccess", "other"),
                role("GadgetAccess", "Subject-A"))));
    }

    @Test public void duplicateMembershipDoesNotDuplicateRole() {
        assertEquals(List.of("WidgetAccess", "GadgetAccess"), resolver.resolve(context("Subject-A"),
            schema(role("WidgetAccess", "Subject-A", "Subject-A"),
                role("GadgetAccess", "Subject-A"), role("WidgetAccess", "Subject-A"))));
    }

    @Test public void nullOrBlankContextSubjectIsDenied() {
        MondrianDef.Schema schema = schema(role("WidgetAccess", null, "", " ", "\t"));
        assertThrows(AccessDeniedException.class, () -> resolver.resolve(null, schema));
        for (String subject : new String[] {null, "", " ", "\t"}) {
            assertThrows(AccessDeniedException.class, () -> resolver.resolve(context(subject), schema));
        }
    }

    @Test public void zeroMembershipThrowsAccessDenied() {
        MondrianDef.Schema schema = schema(role("WidgetAccess", "other"));
        schema.defaultRole = "WidgetAccess";
        assertThrows(AccessDeniedException.class, () -> resolver.resolve(context("Subject-A"), schema));
        assertThrows(AccessDeniedException.class, () -> resolver.resolve(context("Subject-A"), schema()));
    }

    @Test public void rolesAndGroupsOutsideCatalogAreNeverInputs() {
        // Only the opaque subject enters the resolver; familiar role/group/email strings grant nothing.
        assertThrows(AccessDeniedException.class, () -> resolver.resolve(context("Subject-A"),
            schema(role("Subject-A", "WidgetAccess", "admins", "user@example.com"))));
    }

    private static SecurityContext context(String subject) {
        return new SecurityContext("https://issuer.example", subject);
    }

    static MondrianDef.Schema schema(MondrianDef.Role... roles) {
        MondrianDef.Schema schema = new MondrianDef.Schema();
        schema.roles = roles;
        return schema;
    }

    static MondrianDef.Role role(String name, String... subjects) {
        MondrianDef.Role role = new MondrianDef.Role();
        role.name = name;
        role.members = new MondrianDef.RoleMember[subjects.length];
        for (int i = 0; i < subjects.length; i++) {
            role.members[i] = new MondrianDef.RoleMember();
            role.members[i].name = subjects[i];
        }
        return role;
    }
}
