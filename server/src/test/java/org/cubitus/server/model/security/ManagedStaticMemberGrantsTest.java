package org.cubitus.server.model.security;

import java.util.*;
import mondrian.olap.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.rolap.RolapConnection;
import mondrian.rolap.RolapSchema;
import mondrian.xmla.XmlaHandler;
import org.cubitus.server.security.*;
import org.junit.*;
import org.mockito.MockMakers;
import static org.cubitus.server.model.security.SecurityFixtures.*;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercise the secured boundary and native RoleImpl; only the warehouse reader is substituted. */
public class ManagedStaticMemberGrantsTest {
    private boolean previousNaming;
    @Before public void naming() { previousNaming = MondrianProperties.instance().SsasCompatibleNaming.get(); MondrianProperties.instance().SsasCompatibleNaming.set(true); }
    @After public void restore() { MondrianProperties.instance().SsasCompatibleNaming.set(previousNaming); }

    @Test public void absentAllowedMemberNeverWidensAndIsResolvedAgainForTheNextRequest() throws Exception {
        var runtime = new Runtime(attribute(Optional.of(List.of("[Customer].[Name].&[A]")), Optional.empty(), false));
        runtime.open(List.of("Readers"));
        assertEquals(Access.NONE, runtime.installed.getAccess(runtime.a));
        runtime.available.put("[Customer].[Name].&[A]", runtime.a);
        runtime.open(List.of("Readers"));
        assertEquals(Access.ALL, runtime.installed.getAccess(runtime.a));
        assertEquals(Access.NONE, runtime.installed.getAccess(runtime.b));
        assertEquals(Access.NONE, runtime.base.getAccess(runtime.a));
    }

    @Test public void absentDenialDeniesOnlyItsRoleAndSafeRoleStillContributesThroughNativeUnion() throws Exception {
        var runtime = new Runtime(attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[B]")), false));
        assertThrows(AccessDeniedException.class, () -> runtime.open(List.of("Readers")));
        runtime.open(List.of("Readers", "Safe"));
        assertEquals(Access.ALL, runtime.installed.getAccess(runtime.a));
        assertEquals(Access.NONE, runtime.installed.getAccess(runtime.b));
        assertEquals(Access.NONE, runtime.base.getAccess(runtime.a));
    }

    @Test public void presentDenialThenDisappearanceAndReappearanceNeverPublishesAnAllBaselineAlone() throws Exception {
        var runtime = new Runtime(attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[B]")), true));
        runtime.available.put("[Customer].[Name].&[B]", runtime.b);
        runtime.open(List.of("Readers"));
        assertEquals(Access.ALL, runtime.installed.getAccess(runtime.a));
        assertEquals(Access.NONE, runtime.installed.getAccess(runtime.b));
        assertEquals(Role.RollupPolicy.PARTIAL, runtime.installed.getAccessDetails(runtime.hierarchy).getRollupPolicy());
        runtime.available.remove("[Customer].[Name].&[B]");
        assertThrows(AccessDeniedException.class, () -> runtime.open(List.of("Readers")));
        runtime.available.put("[Customer].[Name].&[B]", runtime.b);
        runtime.open(List.of("Readers"));
        assertEquals(Access.NONE, runtime.installed.getAccess(runtime.b));
        assertEquals(Access.NONE, runtime.base.getAccess(runtime.a));
    }

    @Test public void jdbcErrorsAreNotMissingMembersOrPermissionToFallBackToAnotherRole() throws Exception {
        var runtime = new Runtime(attribute(Optional.empty(), Optional.of(List.of("[Customer].[Name].&[B]")), false));
        var failure = new IllegalStateException("warehouse unavailable", new java.sql.SQLException("offline"));
        when(runtime.reader.getMemberByUniqueName(anyList(), eq(false))).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> runtime.open(List.of("Readers", "Safe"))));
        verify(runtime.connection).close();
        assertNull(runtime.installed);
    }

    @Test public void emptyAllowedSetAndEmptyDeniedSetKeepDifferentNativeMeanings() throws Exception {
        var allowed = new Runtime(attribute(Optional.of(List.of()), Optional.empty(), false));
        allowed.open(List.of("Readers"));
        assertEquals(Access.NONE, allowed.installed.getAccess(allowed.a));
        var denied = new Runtime(attribute(Optional.empty(), Optional.of(List.of()), false));
        denied.open(List.of("Readers"));
        assertEquals(Access.ALL, denied.installed.getAccess(denied.a));
    }

    private static final class Runtime {
        final MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        final RolapConnection rolap = mock(RolapConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        final RolapSchema schema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        final SchemaReader reader = mock(SchemaReader.class, withSettings().mockMaker(MockMakers.PROXY));
        final Hierarchy hierarchy = proxy(Hierarchy.class);
        final Dimension dimension = proxy(Dimension.class);
        final Level allLevel = proxy(Level.class), leafLevel = proxy(Level.class);
        final Cube cube = proxy(Cube.class);
        final Map<String, Member> available = new HashMap<>();
        final Member all, a, b;
        final RoleImpl base = new RoleImpl(), safe = new RoleImpl();
        final SecuredConnectionFactory factory;
        Role installed;
        Runtime(ManagedAttributePermission permission) throws Exception {
            when(connection.getMondrianConnection()).thenReturn(rolap);
            when(rolap.getSchema()).thenReturn(schema);
            when(cube.getSchema()).thenReturn(schema); when(cube.getName()).thenReturn("Sales");
            when(cube.getSchemaReader(null)).thenReturn(reader);
            when(schema.lookupCube(anyString(), eq(true))).thenReturn(cube);
            when(reader.withLocus()).thenReturn(reader);
            when(reader.lookupCompound(eq(cube), anyList(), eq(true), eq(Category.Hierarchy))).thenReturn(hierarchy);
            when(hierarchy.getDimension()).thenReturn(dimension);
            when(hierarchy.getLevels()).thenReturn(new Level[]{allLevel, leafLevel});
            when(hierarchy.getUniqueName()).thenReturn("[Customer].[Name]");
            when(dimension.getSchema()).thenReturn(schema);
            when(dimension.getHierarchies()).thenReturn(new Hierarchy[]{hierarchy});
            when(allLevel.getHierarchy()).thenReturn(hierarchy);
            when(leafLevel.getHierarchy()).thenReturn(hierarchy); when(leafLevel.getDepth()).thenReturn(1);
            all = member(allLevel, null, "[Customer].[Name].[All]");
            a = member(leafLevel, all, "[Customer].[Name].&[A]");
            b = member(leafLevel, all, "[Customer].[Name].&[B]");
            when(hierarchy.getAllMember()).thenReturn(all);
            available.put(all.getUniqueName(), all);
            when(reader.getMemberByUniqueName(anyList(), eq(false))).thenAnswer(call -> available.get(Util.implode(call.getArgument(0))));
            for (var role : List.of(base, safe)) {
                role.grant(schema, Access.CUSTOM); role.grant(cube, Access.ALL);
                role.grant(hierarchy, role == base ? Access.NONE : Access.CUSTOM, null, null, Role.RollupPolicy.FULL);
            }
            safe.grant(a, Access.ALL); base.makeImmutable(); safe.makeImmutable();
            var xml = new MondrianDef.Schema(); xml.name = "Db";
            xml.roles = new MondrianSecurityCompiler("issuer").apply(model(), List.of(role(List.of(permission)))).roles().toArray(MondrianDef.Role[]::new);
            when(schema.getXMLSchema()).thenReturn(xml);
            when(schema.lookupRole("Readers")).thenReturn(base); when(schema.lookupRole("Safe")).thenReturn(safe);
            doAnswer(call -> { installed = call.getArgument(0); return null; }).when(rolap).setRole(any(Role.class));
            doAnswer(call -> {
                List<String> names = call.getArgument(0);
                installed = RoleImpl.union(names.stream().map(n -> n.equals("Readers") ? base : safe).map(r -> (Role)r).toList());
                return null;
            }).when(connection).setRoleNames(anyList());
            var delegate = proxy(XmlaHandler.ConnectionFactory.class);
            when(delegate.getConnection(any(), any(), isNull(), any())).thenReturn(connection);
            final List<String>[] selected = new List[]{List.of()};
            resolverNames = selected;
            var resolver = new CatalogRoleResolver((identity, db, version) ->
                new CatalogRoleResolver.ResolvedAuthorization(identity, db, version, selected[0], Set.of()));
            factory = new SecuredConnectionFactory(delegate, resolver, (catalog, schemaName) -> new SecuredConnectionFactory.ManagedCatalog(DB, 0));
        }
        final List<String>[] resolverNames;
        void open(List<String> names) throws Exception {
            resolverNames[0] = names;
            try (var ignored = RequestSecurityContext.open(new SecurityContext("issuer", "Subject"))) {
                factory.getConnection("Db", "Db", null, new Properties());
            }
        }
        private Member member(Level level, Member parent, String name) {
            var member = proxy(Member.class);
            when(member.getHierarchy()).thenReturn(hierarchy); when(member.getLevel()).thenReturn(level);
            when(member.getParentMember()).thenReturn(parent); when(member.getUniqueName()).thenReturn(name);
            when(member.isChildOrEqualTo(any())).thenAnswer(call -> {
                for (var current = member; current != null; current = current.getParentMember()) if (current == call.getArgument(0)) return true;
                return false;
            });
            return member;
        }
    }
    private static <T> T proxy(Class<T> type) { return mock(type, withSettings().mockMaker(MockMakers.PROXY)); }
}
