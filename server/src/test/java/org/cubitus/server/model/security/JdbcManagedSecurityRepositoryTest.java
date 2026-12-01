package org.cubitus.server.model.security;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.jdbc.MetadataMigrationSource;
import org.cubitus.server.model.security.jdbc.JdbcManagedSecurityRepository;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.cubitus.server.model.security.SecurityFixtures.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class JdbcManagedSecurityRepositoryTest {
    @Test public void securityMigrationFollowsV006AndPreservesExistingRoleTables() {
        var migrations = new MetadataMigrationSource().load();
        assertEquals(List.of(1,2,3,4,5,6,7,8,9,10,11,12), migrations.stream().map(m -> m.version()).toList());
        assertEquals("managed_security", migrations.get(6).description());
    }
    @Test public void requiresCallerOwnedTransactionAndDoesNotCommitOrClose() throws Exception {
        Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(connection.getAutoCommit()).thenReturn(true);
        ManagedSecurityRepository repository = new JdbcManagedSecurityRepository();
        assertThrows(IllegalArgumentException.class, () -> repository.load(connection, DB));
        assertThrows(IllegalArgumentException.class, () -> repository.replace(connection, DB, 0, List.of(role(List.of()))));
        verify(connection, never()).commit(); verify(connection, never()).rollback(); verify(connection, never()).close();
    }
    @Test public void writesStablePublicTargetsAndIncrementsSecurityOnceForMembershipGrantsAndFlags() throws Exception {
        Store store = new Store(); var repository = new JdbcManagedSecurityRepository();
        assertEquals(1, repository.replace(store.connection, DB, 0, List.of(role(List.of(
            attribute(Optional.of(List.of("[Customer].[Name].&[A]")), Optional.empty(), true).bind("Customer", "Name"))))));
        assertTrue(store.sql.stream().anyMatch(s -> s.startsWith("INSERT INTO cubitus_role (")));
        assertTrue(store.sql.stream().anyMatch(s -> s.startsWith("INSERT INTO cubitus_role_member (")));
        assertTrue(store.sql.stream().anyMatch(s -> s.startsWith("INSERT INTO cubitus_security_permission (")));
        assertTrue(store.sql.stream().anyMatch(s -> s.startsWith("INSERT INTO cubitus_security_member (")));
        assertTrue(store.arguments.contains(CUBE)); assertTrue(store.arguments.contains(DIMENSION));
        assertTrue(store.arguments.contains(USAGE)); assertTrue(store.arguments.contains(ATTRIBUTE));
        assertTrue(store.arguments.contains("READ_DEFINITION")); assertTrue(store.arguments.contains("PROCESS"));
        assertFalse(store.arguments.stream().filter(String.class::isInstance).map(String.class::cast)
            .anyMatch(s -> s.startsWith("__cubitus_mg_")));
        assertEquals(1, store.sql.stream().filter(s -> s.startsWith("UPDATE cubitus_database SET security_version")).count());
        verify(store.connection, never()).commit(); verify(store.connection, never()).rollback(); verify(store.connection, never()).close();
    }
    @Test public void unchangedSnapshotDoesNotAdvanceSecurityAndStaleVersionFailsBeforeWrites() throws Exception {
        Store store = new Store(); var repository = new JdbcManagedSecurityRepository();
        assertEquals(0, repository.replace(store.connection, DB, 0, List.of()));
        assertFalse(store.sql.stream().anyMatch(s -> s.startsWith("UPDATE") || s.startsWith("INSERT") || s.startsWith("DELETE")));
        assertEquals("40001", assertThrows(SQLException.class,
            () -> repository.replace(store.connection, DB, 1, List.of(role(List.of())))).getSQLState());
    }
    @Test public void reconstructsStoredSecurityDefinitionsMembersAndExactSubjectWithoutNormalization() throws Exception {
        Store store = new Store();
        store.data.put("cubitus_role", List.of(Map.of("id", ROLE, "assl_id", "r", "name", "Readers", "definition_version", 0L)));
        store.data.put("cubitus_role_member", List.of(Map.of("role_id", ROLE, "issuer", "issuer", "subject", "Subject")));
        store.data.put("cubitus_database_permission", List.of(Map.of("role_id", ROLE, "permission", "READ_DEFINITION"),
            Map.of("role_id", ROLE, "permission", "PROCESS")));
        store.data.put("cubitus_security_permission", List.of(
            permission(id(12), "CUBE", "c", "C", null, CUBE, null, null, null),
            permission(id(11), "DIMENSION", "d", "D", id(12), null, DIMENSION, USAGE, null),
            permission(id(10), "ATTRIBUTE", "a", "A", id(11), null, DIMENSION, null, ATTRIBUTE),
            permission(id(13), "DATABASE", "db", "DB", null, null, null, null, null)));
        var expected = role(List.of(attribute(Optional.empty(), Optional.empty(), false)));
        assertEquals(List.of(expected), new JdbcManagedSecurityRepository().load(store.connection, DB));
    }
    @Test public void persistedAuthoringBindingSurvivesStableUsageAndAttributeRenameWithoutRewritingSets() throws Exception {
        for (boolean allowed : List.of(true, false)) {
            var store = roleStore();
            var attr = permission(id(10), "ATTRIBUTE", "a", "A", id(11), CUBE, DIMENSION, null, ATTRIBUTE);
            attr.put("allowed_present", allowed); attr.put("denied_present", !allowed);
            attr.put("source_dimension_name", "Customer"); attr.put("source_attribute_name", "Name");
            store.data.put("cubitus_security_permission", List.of(
                permission(id(12), "CUBE", "c", "C", null, CUBE, null, null, null),
                permission(id(11), "DIMENSION", "d", "D", id(12), CUBE, DIMENSION, USAGE, null), attr));
            String original = "[Customer].[Name].&[Missing]";
            store.data.put("cubitus_security_member", List.of(Map.of("permission_id", id(10),
                "set_kind", allowed ? "ALLOWED" : "DENIED", "ordinal", 0, "unique_name", original)));
            var loaded = new JdbcManagedSecurityRepository().load(store.connection, DB);
            var originalModel = model(); var dimension = originalModel.dimensions().get(0);
            var attribute = dimension.attributes().get(0); var cube = originalModel.cubes().get(0);
            var group = cube.measureGroups().get(0); var usage = group.dimensionUsages().get(0);
            var renamedAttribute = new org.cubitus.server.model.ManagedDimensionAttribute(ATTRIBUTE, DIMENSION, attribute.asslId(),
                "Renamed", attribute.relationId(), attribute.keyColumn(), attribute.nameColumn(), attribute.dataType());
            var renamedDimension = new org.cubitus.server.model.ManagedDimension(DIMENSION, DB, dimension.asslId(), dimension.name(),
                dimension.dataSourceViewId(), dimension.relationId(), dimension.keyColumn(), 1, List.of(renamedAttribute), List.of());
            var renamedUsage = new org.cubitus.server.model.ManagedDimensionUsage(USAGE, GROUP, DIMENSION, "Buyer", usage.foreignKey(), ATTRIBUTE);
            var renamedGroup = new org.cubitus.server.model.ManagedMeasureGroup(GROUP, CUBE, group.asslId(), group.name(),
                group.dataSourceId(), group.dataSourceViewId(), group.factRelationId(), group.grainColumn(), 0, group.measures(), List.of(renamedUsage));
            var renamedCube = new org.cubitus.server.model.ManagedCube(CUBE, DB, cube.asslId(), cube.name(),
                cube.dataSourceViewId(), 0, List.of(renamedGroup));
            var renamed = new org.cubitus.server.model.ManagedModel(originalModel.database(), originalModel.sources(),
                originalModel.dataSourceViews(), List.of(renamedDimension), List.of(renamedCube));
            boolean previousNaming = mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get();
            try {
                mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(true);
                var result = new MondrianSecurityCompiler("issuer").apply(renamed, loaded).roles().get(0);
                var plan = new mondrian.olap.MondrianDef.Schema(org.eigenbase.xom.XOMUtil.createDefaultParser().parse(
                    new String(Base64.getDecoder().decode(result.annotations.array[0].cdata), java.nio.charset.StandardCharsets.UTF_8)));
                for (var grant : plan.roles[0].schemaGrants[0].cubeGrants) {
                    var member = Arrays.stream(grant.hierarchyGrants[0].memberGrants)
                        .filter(m -> m.access.equals(allowed ? "all" : "none") && m.member.contains("&"))
                        .findFirst().orElseThrow();
                    assertEquals("[Buyer].[Renamed].&[Missing]", member.member);
                }
                var saved = loaded.get(0).cubePermissions().get(0).dimensions().get(0).attributes().get(0);
                assertEquals(List.of(original), (allowed ? saved.allowedSet() : saved.deniedSet()).orElseThrow());
            } finally {
                mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(previousNaming);
            }
        }
    }
    @Test public void runtimeSecuritySnapshotUsesNoWriteLockInsideReadOnlyTransaction() throws Exception {
        Store store = roleStore();
        new JdbcManagedSecurityRepository().load(store.connection, DB);
        assertTrue(store.sql.stream().anyMatch(sql -> sql.startsWith("SELECT id, assl_id")));
        assertFalse(store.sql.stream().anyMatch(sql -> sql.contains("FOR UPDATE")));
    }
    @Test public void membershipOnlyChangeAdvancesSecurityExactlyOnceAndRequiresRoleDefinitionAdvance() throws Exception {
        var store = roleStore(); var repository = new JdbcManagedSecurityRepository();
        var members = List.of(new ManagedRoleMember("issuer", "OtherSubject"));
        var stale = new ManagedRole(ROLE, DB, "r", "Readers", 0, members, Optional.empty(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> repository.replace(store.connection, DB, 0, List.of(stale)));
        assertFalse(store.sql.stream().anyMatch(s -> s.startsWith("UPDATE")));
        var next = new ManagedRole(ROLE, DB, "r", "Readers", 1, members, Optional.empty(), List.of(), List.of());
        assertEquals(1, repository.replace(store.connection, DB, 0, List.of(next)));
        assertEquals(1, store.sql.stream().filter(s -> s.startsWith("UPDATE cubitus_database SET security_version")).count());
        assertTrue(store.arguments.contains("OtherSubject"));
    }
    @Test public void operationalOnlyAndGrantOnlyChangesKeepStableIdsAndAdvanceSecurityOnce() throws Exception {
        for (boolean operational : List.of(true, false)) {
            var store = roleStore(); String kind = operational ? "DATABASE" : "CUBE";
            UUID permissionId = operational ? id(13) : id(12);
            store.data.put("cubitus_security_permission", List.of(permission(permissionId, kind,
                operational ? "db" : "c", operational ? "DB" : "C", null, operational ? null : CUBE, null, null, null)));
            var database = new ManagedDatabasePermission(permissionId, "db", "DB", 1, true, false, false);
            var cube = new ManagedCubePermission(permissionId, "c", "C", 1, CUBE, ManagedCubePermission.Read.NONE, List.of());
            var next = new ManagedRole(ROLE, DB, "r", "Readers", 1, List.of(new ManagedRoleMember("issuer", "Subject")),
                operational ? Optional.of(database) : Optional.empty(), operational ? List.of() : List.of(cube), List.of());
            assertEquals(1, new JdbcManagedSecurityRepository().replace(store.connection, DB, 0, List.of(next)));
            assertEquals(1, store.sql.stream().filter(s -> s.startsWith("UPDATE cubitus_database SET security_version")).count());
            assertTrue(store.sql.stream().anyMatch(s -> s.startsWith("UPDATE cubitus_security_permission SET")));
            assertFalse(store.sql.stream().anyMatch(s -> s.startsWith("DELETE FROM cubitus_security_permission")));
            if (operational) assertTrue(store.arguments.contains("ADMINISTER"));
        }
    }
    @Test public void retainedRoleIdentityCannotChangeBeforeAnyWrite() throws Exception {
        var store = roleStore();
        var next = new ManagedRole(ROLE, DB, "other-id", "Readers", 1,
            List.of(new ManagedRoleMember("issuer", "Subject")), Optional.empty(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class,
            () -> new JdbcManagedSecurityRepository().replace(store.connection, DB, 0, List.of(next)));
        assertFalse(store.sql.stream().anyMatch(s -> s.startsWith("UPDATE") || s.startsWith("INSERT") || s.startsWith("DELETE")));
    }
    @Test public void versionOnlyChangesAreRejectedBeforeWritesForEveryDefinitionKind() throws Exception {
        for (String kind : List.of("ROLE", "DATABASE", "CUBE", "DIMENSION", "ATTRIBUTE")) {
            var store = completeRoleStore();
            var next = versionCandidate(kind, "Readers");
            assertThrows(kind, IllegalArgumentException.class,
                () -> new JdbcManagedSecurityRepository().replace(store.connection, DB, 0, List.of(next)));
            assertFalse(kind, store.sql.stream().anyMatch(s -> s.startsWith("UPDATE") || s.startsWith("INSERT") || s.startsWith("DELETE")));
        }
    }
    @Test public void realRoleChangeCannotConcealUnchangedChildVersionBump() throws Exception {
        for (String kind : List.of("DATABASE", "CUBE", "DIMENSION", "ATTRIBUTE")) {
            var store = completeRoleStore();
            var next = versionCandidate(kind, "Renamed");
            assertThrows(kind, IllegalArgumentException.class,
                () -> new JdbcManagedSecurityRepository().replace(store.connection, DB, 0, List.of(next)));
            assertFalse(kind, store.sql.stream().anyMatch(s -> s.startsWith("UPDATE") || s.startsWith("INSERT") || s.startsWith("DELETE")));
        }
    }
    @Test public void realSemanticChangeRejectsDefinitionVersionJumpBeforeWrites() throws Exception {
        var store = roleStore();
        var next = new ManagedRole(ROLE, DB, "r", "Changed", 2,
            List.of(new ManagedRoleMember("issuer", "Subject")), Optional.empty(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class,
            () -> new JdbcManagedSecurityRepository().replace(store.connection, DB, 0, List.of(next)));
        assertFalse(store.sql.stream().anyMatch(s -> s.startsWith("UPDATE") || s.startsWith("INSERT") || s.startsWith("DELETE")));
    }
    @Test public void authorizationReadsExactTupleAndReturnsAllRolesFlagsAndCheckedGeneration() throws Exception {
        Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        var statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
        var result = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
        var source = mock(javax.sql.DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        when(source.getConnection()).thenReturn(connection); when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result); when(result.next()).thenReturn(true,true,true,false);
        when(result.getLong("security_version")).thenReturn(4L);
        when(result.getString("name")).thenReturn("Readers", "Readers", "Auditors");
        when(result.getString("permission")).thenReturn("READ_DEFINITION", "PROCESS", null);
        var resolver = new org.cubitus.server.security.CatalogRoleResolver(new JdbcManagedSecurityRepository()
            .authorizationSource(org.cubitus.server.metadata.jdbc.MetadataTransactionManager.jdbc(source)));
        var authorization = resolver.resolve(new org.cubitus.server.security.SecurityContext("issuer", "Subject"), DB, 4);
        assertEquals(List.of("Readers", "Auditors"), authorization.roleNames());
        assertEquals(Set.of(org.cubitus.server.authorization.OperationalPermission.READ_DEFINITION,
            org.cubitus.server.authorization.OperationalPermission.PROCESS), authorization.permissions());
        verify(statement).setObject(1, DB); verify(statement).setString(2, "issuer"); verify(statement).setString(3, "Subject");
        verify(connection).prepareStatement(contains("m.issuer = ? AND m.subject = ?"));
        when(result.next()).thenReturn(true, false); when(result.getLong("security_version")).thenReturn(5L);
        assertThrows(IllegalStateException.class,
            () -> resolver.resolve(new org.cubitus.server.security.SecurityContext("issuer", "Subject"), DB, 4));
    }
    private static Store roleStore() throws Exception {
        var store = new Store();
        store.data.put("cubitus_role", List.of(Map.of("id", ROLE, "assl_id", "r", "name", "Readers", "definition_version", 0L)));
        store.data.put("cubitus_role_member", List.of(Map.of("role_id", ROLE, "issuer", "issuer", "subject", "Subject")));
        return store;
    }
    private static Store completeRoleStore() throws Exception {
        var store = roleStore();
        store.data.put("cubitus_database_permission", List.of(Map.of("role_id", ROLE, "permission", "READ_DEFINITION"),
            Map.of("role_id", ROLE, "permission", "PROCESS")));
        store.data.put("cubitus_security_permission", List.of(
            permission(id(12), "CUBE", "c", "C", null, CUBE, null, null, null),
            permission(id(11), "DIMENSION", "d", "D", id(12), CUBE, DIMENSION, USAGE, null),
            permission(id(10), "ATTRIBUTE", "a", "A", id(11), CUBE, DIMENSION, null, ATTRIBUTE),
            permission(id(13), "DATABASE", "db", "DB", null, null, null, null, null)));
        return store;
    }
    private static ManagedRole versionCandidate(String kind, String name) {
        var attribute = new ManagedAttributePermission(id(10), "a", "A", kind.equals("ATTRIBUTE") ? 1 : 0,
            ATTRIBUTE, ManagedCubePermission.Read.ALLOWED, Optional.empty(), Optional.empty(), false);
        var dimension = new ManagedDimensionPermission(id(11), "d", "D", kind.equals("DIMENSION") ? 1 : 0,
            DIMENSION, USAGE, ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        var cube = new ManagedCubePermission(id(12), "c", "C", kind.equals("CUBE") ? 1 : 0, CUBE, ManagedCubePermission.Read.ALLOWED, List.of(dimension));
        var database = new ManagedDatabasePermission(id(13), "db", "DB", kind.equals("DATABASE") ? 1 : 0, false, true, true);
        return new ManagedRole(ROLE, DB, "r", name, kind.equals("ROLE") || !name.equals("Readers") ? 1 : 0,
            List.of(new ManagedRoleMember("issuer", "Subject")),
            Optional.of(database), List.of(cube), List.of());
    }
    private static Map<String,Object> permission(UUID id, String kind, String assl, String name, UUID parent,
        UUID cube, UUID dimension, UUID usage, UUID attribute) {
        Map<String,Object> row = new HashMap<>(); row.put("id", id); row.put("role_id", ROLE); row.put("kind", kind);
        row.put("assl_id", assl); row.put("name", name); row.put("definition_version", 0L); row.put("parent_id", parent);
        row.put("cube_id", cube); row.put("dimension_id", dimension); row.put("usage_id", usage); row.put("attribute_id", attribute);
        row.put("read_access", "ALLOWED"); row.put("administer", false); row.put("read_definition", kind.equals("DATABASE"));
        row.put("process", kind.equals("DATABASE")); row.put("visual_totals", false);
        row.put("allowed_present", false); row.put("denied_present", false); return row;
    }
    static final class Store {
        final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        final Map<String,List<Map<String,Object>>> data = new HashMap<>(); final List<String> sql = new ArrayList<>();
        final List<Object> arguments = new ArrayList<>();
        Store() throws Exception {
            data.put("cubitus_database", List.of(Map.of("id", DB, "assl_id", "Db", "name", "Db", "model_version", 0L,
                "definition_version", 0L, "security_version", 0L, "queryable", false)));
            when(connection.prepareStatement(anyString())).thenAnswer(call -> {
                String query = call.getArgument(0); sql.add(query);
                var statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
                doAnswer(bind -> { arguments.add(bind.getArgument(1)); return null; }).when(statement).setObject(anyInt(), any());
                doAnswer(bind -> { arguments.add(bind.getArgument(1)); return null; }).when(statement).setString(anyInt(), anyString());
                when(statement.executeUpdate()).thenReturn(1);
                if (query.startsWith("SELECT")) {
                    String table = query.substring(query.indexOf(" FROM ") + 6).split(" ")[0];
                    var values = data.getOrDefault(table, List.of()); var rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
                    int[] cursor = {-1}; when(rows.next()).thenAnswer(next -> ++cursor[0] < values.size());
                    when(rows.getObject(anyString(), eq(UUID.class))).thenAnswer(get -> values.get(cursor[0]).get(get.getArgument(0)));
                    when(rows.getString(anyString())).thenAnswer(get -> values.get(cursor[0]).get(get.getArgument(0)));
                    when(rows.getLong(anyString())).thenAnswer(get -> ((Number)values.get(cursor[0]).get(get.getArgument(0))).longValue());
                    when(rows.getBoolean(anyString())).thenAnswer(get -> values.get(cursor[0]).get(get.getArgument(0)));
                    when(statement.executeQuery()).thenReturn(rows);
                }
                return statement;
            });
        }
    }
}
