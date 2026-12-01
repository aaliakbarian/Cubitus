package org.cubitus.server.security;

import java.nio.charset.StandardCharsets;
import java.util.*;
import mondrian.olap.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import org.eigenbase.xom.XOMUtil;
import org.eigenbase.xom.XOMException;
import org.cubitus.server.model.MondrianModelCompiler;

/** Server-owned native grant handoff. Persisted ASSL remains the authoring authority. */
public final class DeferredMemberGrants {
    private static final String ANNOTATION = "cubitus.managed.static-member-grants.v1";
    private DeferredMemberGrants() { }

    public static boolean requiresFreshSchema(String catalogContent) {
        return catalogContent.contains(ANNOTATION);
    }

    /** Native schema construction sees restrictive placeholders and never queries static grant members. */
    public static void defer(MondrianDef.Role role) {
        boolean restricted = Arrays.stream(role.schemaGrants).flatMap(s -> Arrays.stream(s.cubeGrants))
            .flatMap(c -> Arrays.stream(c.hierarchyGrants)).anyMatch(h -> "custom".equals(h.access));
        if (!restricted) return;
        var handoff = new MondrianDef.Schema(); handoff.name = "Managed static grants";
        handoff.roles = new MondrianDef.Role[]{role};
        var annotation = new MondrianDef.Annotation(); annotation.name = ANNOTATION;
        annotation.cdata = Base64.getEncoder().encodeToString(MondrianModelCompiler.xml(handoff).getBytes(StandardCharsets.UTF_8));
        role.annotations = new MondrianDef.Annotations(); role.annotations.array = new MondrianDef.Annotation[]{annotation};
        for (var schema : role.schemaGrants) for (var cube : schema.cubeGrants) for (var hierarchy : cube.hierarchyGrants)
            if ("custom".equals(hierarchy.access)) {
                // Native CUSTOM with zero member grants permits all members within its level bounds.
                hierarchy.access = "none";
                hierarchy.memberGrants = new MondrianDef.MemberGrant[0];
            }
    }

    /** Resolve only selected roles against this request's native schema; shared schema roles remain immutable. */
    public static void apply(MondrianOlap4jConnection connection, List<String> names) throws org.olap4j.OlapException {
        var nativeConnection = connection.getMondrianConnection();
        var schema = nativeConnection.getSchema();
        var xml = schema.getXMLSchema();
        Map<String, MondrianDef.Role> plans = new HashMap<>();
        for (var role : xml.roles) if (names.contains(role.name) && role.annotations != null)
            for (var annotation : role.annotations.array) if (ANNOTATION.equals(annotation.name)) {
                try {
                    var content = new String(Base64.getDecoder().decode(annotation.cdata), StandardCharsets.UTF_8);
                    var parsed = new MondrianDef.Schema(XOMUtil.createDefaultParser().parse(content));
                    if (parsed.roles.length != 1 || !role.name.equals(parsed.roles[0].name)
                        || plans.put(role.name, parsed.roles[0]) != null) throw new AccessDeniedException("Invalid managed member grants");
                } catch (XOMException | IllegalArgumentException invalid) {
                    throw new AccessDeniedException("Invalid managed member grants");
                }
            }
        if (plans.isEmpty()) { connection.setRoleNames(names); return; }
        List<String> safeNames = new ArrayList<>(); List<Role> safeRoles = new ArrayList<>();
        for (String name : names) {
            Role role = schema.lookupRole(name);
            if (role == null) throw new AccessDeniedException("Catalog access denied");
            if (plans.containsKey(name)) {
                if (!(role instanceof RoleImpl nativeRole)) throw new AccessDeniedException("Catalog access denied");
                var resolved = nativeRole.makeMutableClone();
                if (!resolve(resolved, schema, plans.get(name))) continue;
                resolved.makeImmutable(); role = resolved;
            }
            safeNames.add(name); safeRoles.add(role);
        }
        if (safeRoles.isEmpty()) throw new AccessDeniedException("Managed role member grants are unavailable");
        connection.setRoleNames(safeNames);
        nativeConnection.setRole(safeRoles.size() == 1 ? safeRoles.get(0) : RoleImpl.union(safeRoles));
    }

    private static boolean resolve(RoleImpl role, Schema schema, MondrianDef.Role plan) {
        for (var schemaGrant : plan.schemaGrants) for (var grant : schemaGrant.cubeGrants) {
            Cube cube = schema.lookupCube(grant.cube, true);
            SchemaReader reader = cube.getSchemaReader(null).withLocus();
            for (var restriction : grant.hierarchyGrants) if ("custom".equals(restriction.access)) {
                Hierarchy hierarchy = (Hierarchy) reader.lookupCompound(cube, Util.parseIdentifier(restriction.hierarchy), true, Category.Hierarchy);
                var rollup = Role.RollupPolicy.valueOf(restriction.rollupPolicy.toUpperCase(Locale.ROOT));
                role.grant(hierarchy, Access.CUSTOM, null, null, rollup);
                int accepted = 0;
                for (var memberGrant : restriction.memberGrants) {
                    // false only allows a genuine not-found result. JDBC/resolver failures propagate and close the request connection.
                    Member member = reader.getMemberByUniqueName(Util.parseIdentifier(memberGrant.member), false);
                    if (member == null) {
                        // Never install an All baseline with an unresolved exclusion, even when other members resolve.
                        if ("none".equals(memberGrant.access)) return false;
                        continue;
                    }
                    if (member.getHierarchy() != hierarchy) throw new AccessDeniedException("Invalid managed member hierarchy");
                    role.grant(member, "all".equals(memberGrant.access) ? Access.ALL : Access.NONE); accepted++;
                }
                if (accepted == 0) role.grant(hierarchy, Access.NONE, null, null, rollup);
            }
        }
        return true;
    }
}
