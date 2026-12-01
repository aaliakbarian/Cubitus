package org.cubitus.server.model.security;

import java.util.*;
import mondrian.olap.MondrianDef;
import org.cubitus.server.ddl.AsslParseException;
import org.cubitus.server.model.*;
import org.junit.Test;
import static org.cubitus.server.model.security.SecurityFixtures.*;
import static org.junit.Assert.*;

public class MondrianSecurityCompilerTest {
    private boolean previousNaming;
    @org.junit.Before public void useSsasNamingForExplicitWireExamples() {
        previousNaming = mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get();
        mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(true);
    }
    @org.junit.After public void restoreNaming() {
        mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(previousNaming);
    }
    @Test public void nativeNamingUsesInheritedHierarchyAndCanonicalMemberNames() {
        mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(false);
        MondrianSecurityCompiler.MemberLookup nativeMembers = (target, name) -> name.equals("[Customer.Name].&[A]");
        var permission = attribute(Optional.of(List.of("[Customer.Name].&[A]")), Optional.empty(), false);
        for (var cube : new MondrianSecurityCompiler("issuer", nativeMembers).apply(model(), List.of(role(List.of(permission))))
            .roles().get(0).schemaGrants[0].cubeGrants) {
            assertEquals("[Customer.Name]", cube.hierarchyGrants[0].hierarchy);
            assertEquals("[Customer.Name].&[A]", cube.hierarchyGrants[0].memberGrants[0].member);
        }
    }
    @Test public void standardPublicNamesAreIndependentOfNativeNamingMode() {
        mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(false);
        var permission = attribute(Optional.of(List.of("[Customer].[Name].&[Future]")), Optional.empty(), false)
            .bind("Customer", "Name");
        new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(permission))));
        assertEquals("[Buyer].[Renamed].&[Future]", MondrianSecurityCompiler.publicMember(
            permission, "Buyer", "Renamed", "[Customer].[Name].&[Future]"));
    }
    @Test public void deniedSetProjectionUsesActualInheritedMemberGrantFiltering() {
        var permission = attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[B]")), false);
        var projected = new MondrianSecurityCompiler("issuer", lookup).apply(model(), List.of(role(List.of(permission))))
            .roles().get(0).schemaGrants[0];
        var hierarchy = org.mockito.Mockito.mock(mondrian.olap.Hierarchy.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        var dimension = org.mockito.Mockito.mock(mondrian.olap.Dimension.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        var rootLevel = org.mockito.Mockito.mock(mondrian.olap.Level.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        var leafLevel = org.mockito.Mockito.mock(mondrian.olap.Level.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(hierarchy.getDimension()).thenReturn(dimension);
        org.mockito.Mockito.when(hierarchy.getLevels()).thenReturn(new mondrian.olap.Level[]{rootLevel, leafLevel});
        org.mockito.Mockito.when(rootLevel.getHierarchy()).thenReturn(hierarchy);
        org.mockito.Mockito.when(leafLevel.getHierarchy()).thenReturn(hierarchy);
        org.mockito.Mockito.when(leafLevel.getDepth()).thenReturn(1);
        var all = member(hierarchy, rootLevel, null, "[Customer].[Name].[All]");
        var allowed = member(hierarchy, leafLevel, all, "[Customer].[Name].&[A]");
        var denied = member(hierarchy, leafLevel, all, "[Customer].[Name].&[B]");
        var members = Map.of(all.getUniqueName(), all, allowed.getUniqueName(), allowed, denied.getUniqueName(), denied);
        var inherited = new mondrian.olap.RoleImpl();
        var schema = org.mockito.Mockito.mock(mondrian.olap.Schema.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(dimension.getSchema()).thenReturn(schema);
        inherited.grant(schema, mondrian.olap.Access.CUSTOM);
        for (var cubeGrant : projected.cubeGrants) {
            var cube = org.mockito.Mockito.mock(mondrian.olap.Cube.class,
                org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
            org.mockito.Mockito.when(cube.getSchema()).thenReturn(schema);
            org.mockito.Mockito.when(cube.getName()).thenReturn(cubeGrant.cube);
            inherited.grant(cube, mondrian.olap.Access.ALL);
        }
        var outside = org.mockito.Mockito.mock(mondrian.olap.Cube.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(outside.getSchema()).thenReturn(schema);
        assertEquals(mondrian.olap.Access.NONE, inherited.getAccess(outside));
        var grant = projected.cubeGrants[0].hierarchyGrants[0];
        inherited.grant(hierarchy, mondrian.olap.Access.CUSTOM, null, null, mondrian.olap.Role.RollupPolicy.FULL);
        for (var entry : grant.memberGrants) inherited.grant(members.get(entry.member),
            entry.access.equals("all") ? mondrian.olap.Access.ALL : mondrian.olap.Access.NONE);
        assertEquals(mondrian.olap.Access.ALL, inherited.getAccess(allowed));
        assertEquals(mondrian.olap.Access.NONE, inherited.getAccess(denied));
        var other = org.mockito.Mockito.mock(mondrian.olap.Hierarchy.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(other.getDimension()).thenReturn(dimension);
        var otherLevel = org.mockito.Mockito.mock(mondrian.olap.Level.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(otherLevel.getHierarchy()).thenReturn(other);
        org.mockito.Mockito.when(other.getLevels()).thenReturn(new mondrian.olap.Level[]{otherLevel});
        org.mockito.Mockito.when(dimension.getHierarchies()).thenReturn(new mondrian.olap.Hierarchy[]{hierarchy, other});
        assertEquals(mondrian.olap.Access.NONE, inherited.getAccess(other));
        assertEquals(mondrian.olap.Access.NONE, inherited.getAccessDetails(other).getAccess(
            member(other, otherLevel, null, "[Customer].[Other].&[A]")));
    }
    private static mondrian.olap.Member member(mondrian.olap.Hierarchy hierarchy, mondrian.olap.Level level,
        mondrian.olap.Member parent, String name) {
        var member = org.mockito.Mockito.mock(mondrian.olap.Member.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(member.getHierarchy()).thenReturn(hierarchy);
        org.mockito.Mockito.when(member.getLevel()).thenReturn(level);
        org.mockito.Mockito.when(member.getParentMember()).thenReturn(parent);
        org.mockito.Mockito.when(member.getUniqueName()).thenReturn(name);
        org.mockito.Mockito.when(member.isChildOrEqualTo(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            for (var current = member; current != null; current = current.getParentMember()) if (current == call.getArgument(0)) return true;
            return false;
        });
        return member;
    }
    @Test public void unsupportedAlternateHierarchyCannotBypassAttributeRestriction() {
        var original = model(); var dimension = original.dimensions().get(0);
        var hierarchy = new ManagedHierarchy(id(60), DIMENSION, "Alternate", "Alternate", true,
            List.of(new ManagedLevel(id(61), id(60), "L", "L", ATTRIBUTE, 0)));
        var changed = new ManagedDimension(DIMENSION, DB, dimension.asslId(), dimension.name(), dimension.dataSourceViewId(),
            dimension.relationId(), dimension.keyColumn(), 1, dimension.attributes(), List.of(hierarchy));
        var model = new ManagedModel(original.database(), original.sources(), original.dataSourceViews(), List.of(changed), original.cubes());
        var permission = attribute(Optional.of(List.of("[Customer].[Name].&[A]")), Optional.empty(), false);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer", lookup).apply(model, List.of(role(List.of(permission)))));
    }
    @Test public void databaseDimensionReadIsInheritedAndExplicitCubeDimensionPermissionOverridesIt() {
        var global = new ManagedDimensionPermission(id(22), "global", "Global", 0, DIMENSION, null,
            ManagedCubePermission.Read.NONE, List.of());
        var source = role(List.of());
        var cube = source.cubePermissions().get(0);
        var inherited = new ManagedCubePermission(cube.id(), cube.asslId(), cube.name(), 0, CUBE, cube.read(), List.of());
        for (boolean override : List.of(false, true)) {
            var role = new ManagedRole(ROLE, DB, "r", "Readers", 0, source.members(), source.databasePermission(),
                List.of(override ? cube : inherited), List.of(global));
            for (var grant : new MondrianSecurityCompiler("issuer").apply(model(), List.of(role)).roles().get(0).schemaGrants[0].cubeGrants)
                assertEquals(override ? "all" : "none", grant.dimensionGrants[0].access);
        }
    }
    @Test public void globalPermissionValidatesDatabaseDimensionEvenBeforeAnyCubeExists() {
        var original = model();
        var withoutCubes = new ManagedModel(original.database(), original.sources(), original.dataSourceViews(),
            original.dimensions(), List.of());
        var valid = attribute(Optional.of(List.of("[Customer].[Name].&[Future]")), Optional.empty(), false);
        new MondrianSecurityCompiler("issuer").apply(withoutCubes, List.of(globalRole(valid, List.of())));
        var wrong = attribute(Optional.of(List.of("[Buyer].[Name].&[Future]")), Optional.empty(), false);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer").apply(withoutCubes, List.of(globalRole(wrong, List.of()))));
        var wrongLevel = attribute(Optional.of(List.of("[Customer].[Other].&[Future]")), Optional.empty(), false);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer").apply(withoutCubes, List.of(globalRole(wrongLevel, List.of()))));
    }
    @Test public void globalPermissionProjectsIntoEveryCubeUsageAliasAndCubeOverrideWins() throws Exception {
        var original = model(); var cube = original.cubes().get(0); var group = cube.measureGroups().get(0);
        var buyer = new ManagedDimensionUsage(USAGE, GROUP, DIMENSION, "Buyer", "customer_id", ATTRIBUTE);
        var recipient = new ManagedDimensionUsage(id(51), GROUP, DIMENSION, "Recipient", "customer_id", ATTRIBUTE);
        var renamedGroup = new ManagedMeasureGroup(group.id(), group.cubeId(), group.asslId(), group.name(), group.dataSourceId(),
            group.dataSourceViewId(), group.factRelationId(), group.grainColumn(), group.definitionVersion(), group.measures(), List.of(buyer, recipient));
        var aliased = new ManagedModel(original.database(), original.sources(), original.dataSourceViews(), original.dimensions(),
            List.of(new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(), cube.dataSourceViewId(),
                cube.definitionVersion(), List.of(renamedGroup))));
        var global = attribute(Optional.of(List.of("[Customer].[Name].&[Future]")), Optional.empty(), false);
        var inherited = new ManagedCubePermission(id(12), "c", "C", 0, CUBE, ManagedCubePermission.Read.ALLOWED, List.of());
        var role = globalRole(global, List.of(inherited));
        for (var grant : offlinePlan(aliased, role).schemaGrants[0].cubeGrants) {
            assertEquals(Set.of("[Buyer].[Name].&[Future]", "[Recipient].[Name].&[Future]"),
                Arrays.stream(grant.hierarchyGrants).flatMap(h -> Arrays.stream(h.memberGrants))
                    .map(m -> m.member).collect(java.util.stream.Collectors.toSet()));
        }
        var overrideAttribute = new ManagedAttributePermission(id(70), "override", "Override", 0, ATTRIBUTE,
            ManagedCubePermission.Read.ALLOWED, Optional.of(List.of("[Buyer].[Name].&[Override]")), Optional.empty(), false);
        var override = new ManagedDimensionPermission(id(71), "buyer", "Buyer", 0, DIMENSION, USAGE,
            ManagedCubePermission.Read.ALLOWED, List.of(overrideAttribute));
        var overriding = new ManagedCubePermission(id(12), "c", "C", 0, CUBE, ManagedCubePermission.Read.ALLOWED, List.of(override));
        for (var grant : offlinePlan(aliased, globalRole(global, List.of(overriding))).schemaGrants[0].cubeGrants) {
            assertEquals(Set.of("[Buyer].[Name].&[Override]", "[Recipient].[Name].&[Future]"),
                Arrays.stream(grant.hierarchyGrants).flatMap(h -> Arrays.stream(h.memberGrants))
                    .map(m -> m.member).collect(java.util.stream.Collectors.toSet()));
        }
    }
    private static ManagedRole globalRole(ManagedAttributePermission attribute, List<ManagedCubePermission> cubes) {
        var global = new ManagedDimensionPermission(id(90), "global", "Global", 0, DIMENSION, null,
            ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        return new ManagedRole(ROLE, DB, "r", "Readers", 0, List.of(), Optional.empty(), cubes, List.of(global));
    }
    private static MondrianDef.Role offlinePlan(ManagedModel model, ManagedRole role) throws Exception {
        var output = new MondrianSecurityCompiler("issuer").apply(model, List.of(role)).roles().get(0);
        return new MondrianDef.Schema(org.eigenbase.xom.XOMUtil.createDefaultParser().parse(
            new String(Base64.getDecoder().decode(output.annotations.array[0].cdata), java.nio.charset.StandardCharsets.UTF_8))).roles[0];
    }
    @Test public void stableAttributeRenameRequiresAuthoritativeInputAndProjectsOnlyCurrentCanonicalMembers() {
        var original = model(); var dimension = original.dimensions().get(0); var attribute = dimension.attributes().get(0);
        var renamedAttribute = new ManagedDimensionAttribute(ATTRIBUTE, DIMENSION, attribute.asslId(), "Renamed", attribute.relationId(),
            attribute.keyColumn(), attribute.nameColumn(), attribute.dataType());
        var renamedDimension = new ManagedDimension(DIMENSION, DB, dimension.asslId(), dimension.name(), dimension.dataSourceViewId(),
            dimension.relationId(), dimension.keyColumn(), 1, List.of(renamedAttribute), List.of());
        var renamed = new ManagedModel(original.database(), original.sources(), original.dataSourceViews(), List.of(renamedDimension), original.cubes());
        String oldName = "[Customer].[Name].&[A]", currentName = "[Customer].[Renamed].&[A]";
        MondrianSecurityCompiler.MemberLookup authoritative = new MondrianSecurityCompiler.MemberLookup() {
            public boolean exists(MondrianSecurityCompiler.MemberTarget target, String name) {
                return target.attributeId().equals(ATTRIBUTE) && target.dimensionId().equals(DIMENSION)
                    && target.cubeId().equals(CUBE) && Set.of(oldName, currentName).contains(name);
            }
            public List<String> project(MondrianSecurityCompiler.MemberTarget target, String name) {
                return target.attributeId().equals(ATTRIBUTE) && name.equals(oldName) ? List.of(currentName) : List.of();
            }
        };
        var permission = attribute(Optional.of(List.of(oldName)), Optional.empty(), false);
        for (var cube : new MondrianSecurityCompiler("issuer", authoritative).apply(renamed, List.of(role(List.of(permission))))
            .roles().get(0).schemaGrants[0].cubeGrants) {
            assertEquals("[Customer].[Renamed]", cube.hierarchyGrants[0].hierarchy);
            assertEquals(List.of(currentName), Arrays.stream(cube.hierarchyGrants[0].memberGrants).map(m -> m.member).toList());
            assertEquals("all", cube.hierarchyGrants[0].memberGrants[0].access);
        }
        MondrianSecurityCompiler.MemberLookup noProjection = (target, name) -> Set.of(oldName, currentName).contains(name);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer", noProjection).apply(renamed, List.of(role(List.of(permission)))));
        MondrianSecurityCompiler.MemberLookup unverifiedInput = new MondrianSecurityCompiler.MemberLookup() {
            public boolean exists(MondrianSecurityCompiler.MemberTarget target, String name) { return name.equals(currentName); }
            public List<String> project(MondrianSecurityCompiler.MemberTarget target, String name) { return List.of(currentName); }
        };
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer", unverifiedInput).apply(renamed, List.of(role(List.of(permission)))));
    }
    private final MondrianSecurityCompiler.MemberLookup lookup = new MondrianSecurityCompiler.MemberLookup() {
        public boolean exists(MondrianSecurityCompiler.MemberTarget target, String name) {
            return target.cubeId().equals(CUBE) && target.attributeId().equals(ATTRIBUTE)
                && Set.of("[Customer].[Name].&[A]", "[Customer].[Name].&[B]", "[Customer].[Name].[All]").contains(name);
        }
        public Optional<String> allMember(MondrianSecurityCompiler.MemberTarget target) { return Optional.of("[Customer].[Name].[All]"); }
    };
    @Test public void projectsPublicAndBackingGrantsWithoutDefaultRoleAndExactTrustedMembers() {
        var projection = new MondrianSecurityCompiler("issuer", lookup).apply(model(), List.of(role(List.of())));
        MondrianDef.Role role = projection.roles().get(0);
        assertEquals("Readers", role.name); assertEquals("Subject", role.members[0].name); assertNull(role.union);
        assertEquals("custom", role.schemaGrants[0].access);
        assertEquals(Set.of("Sales", MondrianModelCompiler.backingName(DB, GROUP)),
            new HashSet<>(Arrays.stream(role.schemaGrants[0].cubeGrants).map(g -> g.cube).toList()));
        for (var cube : role.schemaGrants[0].cubeGrants) {
            assertEquals("all", cube.access); assertEquals("[Customer]", cube.dimensionGrants[0].dimension);
            assertEquals("all", cube.dimensionGrants[0].access);
        }
        var foreign = new ManagedRole(ROLE, DB, "r", "Readers", 0, List.of(new ManagedRoleMember("other", "Subject")),
            Optional.empty(), List.of(), List.of());
        assertEquals(0, new MondrianSecurityCompiler("issuer").apply(model(), List.of(foreign)).roles().get(0).members.length);
    }
    @Test public void allowedSetCompilesCustomHierarchyWithFullOrPartialRollups() {
        for (boolean totals : List.of(false, true)) {
            var permission = attribute(Optional.of(List.of("[Customer].[Name].&[A]")), Optional.empty(), totals);
            var projected = new MondrianSecurityCompiler("issuer", lookup).apply(model(), List.of(role(List.of(permission))));
            for (var cube : projected.roles().get(0).schemaGrants[0].cubeGrants) {
                var hierarchy = cube.hierarchyGrants[0];
                assertEquals("[Customer].[Name]", hierarchy.hierarchy); assertEquals("custom", hierarchy.access);
                assertEquals(totals ? "partial" : "full", hierarchy.rollupPolicy);
                assertEquals("[Customer].[Name].&[A]", hierarchy.memberGrants[0].member);
                assertEquals("all", hierarchy.memberGrants[0].access);
            }
        }
    }
    @Test public void deniedSetRequiresAuthoritativeAllMemberAndGrantsOnlyInsideTargetHierarchy() {
        var permission = attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[B]")), false);
        var grants = new MondrianSecurityCompiler("issuer", lookup).apply(model(), List.of(role(List.of(permission))))
            .roles().get(0).schemaGrants[0].cubeGrants;
        assertEquals(2, grants.length);
        for (var cube : grants) {
            assertEquals(1, cube.hierarchyGrants.length); var hierarchy = cube.hierarchyGrants[0];
            assertEquals("[Customer].[Name]", hierarchy.hierarchy);
            assertEquals(List.of("[Customer].[Name].[All]", "[Customer].[Name].&[B]"),
                Arrays.stream(hierarchy.memberGrants).map(g -> g.member).toList());
            assertEquals(List.of("all", "none"), Arrays.stream(hierarchy.memberGrants).map(g -> g.access).toList());
        }
        MondrianSecurityCompiler.MemberLookup noAll = (target, name) -> true;
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer", noAll).apply(model(), List.of(role(List.of(permission)))));
    }
    @Test public void unresolvedMembersAndStableTargetsFailClosedBeforeAnyRuntimeOutput() {
        for (String name : List.of("[Customer].[Name].&[Missing]", "[Other].[Name].&[A]")) {
            var permission = attribute(Optional.of(List.of(name)), Optional.empty(), false);
            assertThrows(AsslParseException.class,
                () -> new MondrianSecurityCompiler("issuer", lookup).apply(model(), List.of(role(List.of(permission)))));
        }
        var old = model(); var withoutDimensions = new ManagedModel(old.database(), old.sources(), old.dataSourceViews(), List.of(), old.cubes());
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer", lookup).apply(withoutDimensions, List.of(role(List.of()))));
    }
    @Test public void offlineStaticSetsCompileToRestrictivePlaceholdersWithoutExistenceChecks() {
        for (var permission : List.of(
            attribute(Optional.of(List.of("[Customer].[Name].&[Future]")), Optional.empty(), false),
            attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[Deleted]")), true),
            attribute(Optional.of(List.of()), Optional.empty(), false),
            attribute(Optional.empty(), Optional.of(List.of()), false))) {
            var projected = new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(permission))));
            var role = projected.roles().get(0);
            assertNotNull("Server-owned static grant handoff must survive compilation", role.annotations);
            for (var cube : role.schemaGrants[0].cubeGrants) {
                assertEquals("none", cube.hierarchyGrants[0].access);
                assertEquals(0, cube.hierarchyGrants[0].memberGrants.length);
            }
        }
    }
    @Test public void offlineWrongHierarchyIsRejectedWhileAbsentSetKeepsReadAccess() {
        var wrong = attribute(Optional.of(List.of("[Other].[Name].&[A]")), Optional.empty(), false);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(wrong)))));
        var unrestricted = attribute(Optional.empty(), Optional.empty(), false);
        var role = new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(unrestricted)))).roles().get(0);
        assertNull(role.annotations);
        assertEquals("all", role.schemaGrants[0].cubeGrants[0].hierarchyGrants[0].access);
    }
    @Test public void offlineWrongLevelIsRejectedWithoutLookingUpAKey() {
        var wrong = attribute(Optional.of(List.of("[Customer].[Name].[Other].&[42]")), Optional.empty(), false);
        assertThrows(AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(wrong)))));
    }
    @Test public void unqualifiedKeyProjectionAddsEachNativeLevelWithoutChangingOriginalOrBracketEscapes() throws Exception {
        boolean naming = mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get();
        try {
            mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(false);
            var originalModel = model(); var dimension = originalModel.dimensions().get(0);
            var hierarchy = new ManagedHierarchy(id(60), DIMENSION, "Alternate", "Alternate", true,
                List.of(new ManagedLevel(id(61), id(60), "Label", "Label", ATTRIBUTE, 0)));
            var changed = new ManagedDimension(DIMENSION, DB, dimension.asslId(), dimension.name(), dimension.dataSourceViewId(),
                dimension.relationId(), dimension.keyColumn(), 1, dimension.attributes(), List.of(hierarchy));
            var model = new ManagedModel(originalModel.database(), originalModel.sources(), originalModel.dataSourceViews(), List.of(changed), originalModel.cubes());
            String original = "[Customer.Name].&[A]]B]";
            for (boolean allowed : List.of(true, false)) {
                var permission = attribute(allowed ? Optional.of(List.of(original)) : Optional.empty(),
                    allowed ? Optional.empty() : Optional.of(List.of(original)), false);
                var result = new MondrianSecurityCompiler("issuer").apply(model, List.of(role(List.of(permission))));
                var handoff = result.roles().get(0).annotations.array[0].cdata;
                var nativePlan = new MondrianDef.Schema(org.eigenbase.xom.XOMUtil.createDefaultParser().parse(
                    new String(Base64.getDecoder().decode(handoff), java.nio.charset.StandardCharsets.UTF_8)));
                for (var cube : nativePlan.roles[0].schemaGrants[0].cubeGrants) {
                    var grants = Arrays.stream(cube.hierarchyGrants).flatMap(h -> Arrays.stream(h.memberGrants))
                        .filter(g -> g.access.equals(allowed ? "all" : "none")).map(g -> g.member).toList();
                    assertEquals(List.of("[Customer.Name].[Name].&[A]]B]", "[Customer.Alternate].[Label].&[A]]B]"), grants);
                }
                assertEquals(List.of(original), (allowed ? permission.allowedSet() : permission.deniedSet()).orElseThrow());
            }
        } finally { mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }
    @Test public void singleColumnTargetsRejectEveryCompositeKeyFormOffline() {
        for (String key : List.of("[Customer].[Name].&[A]&[B]", "[Customer].[Name].[Name].&[A]&[B]"))
            for (boolean allowed : List.of(true, false)) {
                var permission = attribute(allowed ? Optional.of(List.of(key)) : Optional.empty(),
                    allowed ? Optional.empty() : Optional.of(List.of(key)), false);
                assertThrows(key, AsslParseException.class,
                    () -> new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(permission)))));
            }
    }
    @Test public void stableCubeTargetResolvesCurrentNameAfterRename() {
        var old = model(); var cube = old.cubes().get(0);
        var renamed = new ManagedModel(old.database(), old.sources(), old.dataSourceViews(), old.dimensions(),
            List.of(new ManagedCube(CUBE, DB, cube.asslId(), "Renamed", cube.dataSourceViewId(), 1, cube.measureGroups())));
        assertTrue(Arrays.stream(new MondrianSecurityCompiler("issuer").apply(renamed, List.of(role(List.of())))
            .roles().get(0).schemaGrants[0].cubeGrants).anyMatch(g -> g.cube.equals("Renamed")));
    }
}
