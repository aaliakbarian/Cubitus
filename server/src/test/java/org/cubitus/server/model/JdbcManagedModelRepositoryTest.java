package org.cubitus.server.model;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.jdbc.MetadataMigrationSource;
import org.cubitus.server.model.jdbc.JdbcManagedModelRepository;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.cubitus.server.model.ModelFixtures.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class JdbcManagedModelRepositoryTest {
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private final org.cubitus.server.metadata.source.DataSourceRepository sources = mock(
        org.cubitus.server.metadata.source.DataSourceRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final org.cubitus.server.model.relational.DataSourceViewRepository views = mock(
        org.cubitus.server.model.relational.DataSourceViewRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ManagedModelRepository repository = new JdbcManagedModelRepository(sources, views);
    private final Map<String, List<Map<String, Object>>> stored = new HashMap<>();
    private void setup() throws Exception {
        stored.put("cubitus_database", List.of(Map.of("id", DB, "assl_id", "Database", "name", "Catalog",
            "model_version", 0L, "definition_version", 0L, "security_version", 0L, "queryable", false)));
        when(sources.list(connection, DB)).thenReturn(List.of(source(true)));
        when(views.list(connection, DB)).thenReturn(List.of(view()));
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (!sql.startsWith("SELECT")) return statement;
            String table = sql.substring(sql.indexOf(" FROM ") + 6).split(" ")[0];
            List<Map<String, Object>> data = stored.getOrDefault(table, List.of());
            PreparedStatement query = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
            ResultSet result = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY)); int[] cursor = {-1};
            when(result.next()).thenAnswer(ignored -> ++cursor[0] < data.size());
            when(result.getObject(anyString(), eq(UUID.class))).thenAnswer(get -> data.get(cursor[0]).get(get.getArgument(0)));
            when(result.getString(anyString())).thenAnswer(get -> data.get(cursor[0]).get(get.getArgument(0)));
            when(result.getLong(anyString())).thenAnswer(get -> ((Number) data.get(cursor[0]).get(get.getArgument(0))).longValue());
            when(result.getInt(anyString())).thenAnswer(get -> ((Number) data.get(cursor[0]).get(get.getArgument(0))).intValue());
            when(result.getBoolean(anyString())).thenAnswer(get -> data.get(cursor[0]).get(get.getArgument(0)));
            when(query.executeQuery()).thenReturn(result); return query;
        });
        when(statement.executeUpdate()).thenReturn(1); when(statement.executeQuery()).thenReturn(rows);
    }
    @Test public void persistsEveryStructuredObjectWithinCallerTransactionAndScope() throws Exception {
        setup(); repository.replace(connection, complete());
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sql.capture());
        for (String table : List.of("cubitus_cube", "cubitus_measure_group", "cubitus_measure", "cubitus_dimension",
            "cubitus_dimension_attribute", "cubitus_hierarchy", "cubitus_level", "cubitus_dimension_usage")) {
            assertTrue(table, sql.getAllValues().stream().anyMatch(s -> s.startsWith("INSERT INTO " + table + " (")));
        }
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(DB));
        verify(connection, never()).commit(); verify(connection, never()).rollback(); verify(connection, never()).close();
    }
    @Test public void transactionIsRequiredForWritesAndSnapshotReads() throws Exception {
        setup(); when(connection.getAutoCommit()).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> repository.replace(connection, complete()));
        assertThrows(IllegalArgumentException.class, () -> repository.load(connection, DB));
    }
    @Test public void absentDatabaseReturnsEmptyAndReadIsDatabaseScoped() throws Exception {
        setup(); stored.remove("cubitus_database");
        assertTrue(repository.load(connection, DB).isEmpty());
        verify(connection).prepareStatement(contains("WHERE id = ?"));
        verify(connection, never()).prepareStatement(contains("FOR UPDATE"));
    }
    @Test public void compatibilityReplaceLocksDatabaseBeforeReadingAndWritingSnapshot() throws Exception {
        setup();

        repository.replace(connection, complete());

        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sql.capture());
        int lock = indexOf(sql.getAllValues(), "SELECT ", "FROM cubitus_database", "FOR UPDATE");
        int firstModelRead = indexOf(sql.getAllValues(), "SELECT ", "FROM cubitus_dimension ");
        int firstModelWrite = indexOf(sql.getAllValues(), "INSERT INTO cubitus_dimension ");
        assertTrue("database lock must precede model reads", lock >= 0 && lock < firstModelRead);
        assertTrue("database lock must precede model writes", lock < firstModelWrite);
    }
    @Test public void reconstructsEveryStoredKindAndRenamesWithoutChangingStableIdentity() throws Exception {
        setup(); populate();
        assertEquals(complete(), repository.load(connection, DB).orElseThrow());
        var cube = complete().cubes().get(0);
        var renamed = new ManagedCube(CUBE, DB, cube.asslId(), "Sales renamed", DSV, 1, cube.measureGroups());
        repository.replace(connection, model(complete().sources(), complete().dataSourceViews(), complete().dimensions(), List.of(renamed)));
        verify(connection).prepareStatement(startsWith("UPDATE cubitus_cube SET"));
        verify(statement, atLeastOnce()).setString(anyInt(), eq("Sales renamed"));
        verify(connection, never()).prepareStatement(startsWith("DELETE FROM cubitus_cube"));
    }
    @Test public void staleVersionAndIdentityReplacementFailBeforeWrites() throws Exception {
        setup(); populate(); var old = complete().cubes().get(0);
        for (ManagedCube invalid : List.of(
            new ManagedCube(CUBE, DB, "ChangedStableAsslId", old.name(), DSV, 1, old.measureGroups()),
            new ManagedCube(CUBE, DB, old.asslId(), "Changed without version", DSV, 0, old.measureGroups()))) {
            assertThrows(IllegalArgumentException.class, () -> repository.replace(connection,
                model(complete().sources(), complete().dataSourceViews(), complete().dimensions(), List.of(invalid))));
        }
        verify(connection, never()).prepareStatement(startsWith("UPDATE cubitus_cube"));
        when(statement.executeUpdate()).thenReturn(0);
        var renamed = new ManagedCube(CUBE, DB, old.asslId(), "Renamed", DSV, 1, old.measureGroups());
        assertEquals("40001", assertThrows(SQLException.class, () -> repository.replace(connection,
            model(complete().sources(), complete().dataSourceViews(), complete().dimensions(), List.of(renamed)))).getSQLState());
    }
    @Test public void preservesAuthoredHierarchyAndUsageAttributeInJdbcSnapshot() throws Exception {
        setup(); populate();
        stored.put("cubitus_hierarchy", List.of(Map.of("id", HIERARCHY, "dimension_id", DIMENSION,
            "assl_id", "Customers", "name", "Customers", "has_all", true, "all_member_name", "All Customers")));
        stored.put("cubitus_dimension_usage", List.of(Map.of("id", new UUID(2, 11), "measure_group_id", GROUP,
            "dimension_id", DIMENSION, "assl_id", "Customer", "name", "Customer", "foreign_key", "customer_id", "attribute_id", ATTRIBUTE)));
        ManagedModel model = repository.load(connection, DB).orElseThrow();
        assertEquals("All Customers", model.dimensions().get(0).hierarchies().get(0).allMemberName());
        assertEquals(ATTRIBUTE, model.cubes().get(0).measureGroups().get(0).dimensionUsages().get(0).attributeId());
        repository.replace(connection, Optional.empty(), model);
        verify(statement, atLeastOnce()).setString(anyInt(), eq("All Customers"));
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(ATTRIBUTE));
    }
    @Test public void nameColumnTypeRoundTripsThroughJdbcAndPublicDiscovery() throws Exception {
        setup(); populate();
        var attribute = new HashMap<>(stored.get("cubitus_dimension_attribute").get(0));
        attribute.put("data_type", "Integer");
        attribute.put("name_column_data_type", "String");
        stored.put("cubitus_dimension_attribute", List.of(attribute));
        ManagedModel model = repository.load(connection, DB).orElseThrow();
        String xml = new org.cubitus.server.xmla.AsslMetadataSerializer().serialize(model,
            new org.cubitus.server.xmla.ManagedDiscoveryRequest(
                new org.cubitus.server.ddl.AsslObjectPath(List.of(
                    new org.cubitus.server.ddl.AsslObjectPath.Segment(org.cubitus.server.ddl.AsslObjectType.DATABASE, "Database"))),
                org.cubitus.server.xmla.ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
        assertTrue(xml.contains("<KeyColumn><DataType>Integer</DataType>"));
        assertTrue(xml.contains("<NameColumn><DataType>String</DataType>"));
        repository.replace(connection, Optional.empty(), model);
        verify(connection).prepareStatement(argThat(sql -> sql.startsWith("INSERT INTO cubitus_dimension_attribute ")
            && sql.contains("name_column_data_type")));
        verify(statement).setString(11, "String");
    }

    private void populate() {
        stored.put("cubitus_cube", List.of(Map.of("id", CUBE, "database_id", DB, "assl_id", "Sales", "name", "Sales", "dsv_id", DSV, "definition_version", 0L)));
        stored.put("cubitus_measure_group", List.of(Map.of("id", GROUP, "cube_id", CUBE, "assl_id", "SalesGroup", "name", "SalesGroup",
            "datasource_id", SOURCE, "dsv_id", DSV, "fact_relation_id", FACT, "grain_column", "id", "definition_version", 0L)));
        stored.put("cubitus_measure", List.of(Map.of("id", new UUID(1, 11), "measure_group_id", GROUP, "assl_id", "Revenue", "name", "Revenue",
            "relation_id", FACT, "column_name", "amount", "aggregator", "sum", "data_type", "Numeric", "format_string", "#,##0.00")));
        stored.put("cubitus_dimension", List.of(Map.of("id", DIMENSION, "database_id", DB, "assl_id", "Customer", "name", "Customer",
            "dsv_id", DSV, "relation_id", CUSTOMER, "key_column", "id", "definition_version", 0L)));
        stored.put("cubitus_dimension_attribute", List.of(Map.of("id", ATTRIBUTE, "dimension_id", DIMENSION, "assl_id", "CustomerName", "name", "Customer name",
            "relation_id", CUSTOMER, "key_column", "id", "name_column", "name", "data_type", "String")));
        stored.put("cubitus_hierarchy", List.of(Map.of("id", HIERARCHY, "dimension_id", DIMENSION, "assl_id", "Customers", "name", "Customers", "has_all", true, "all_member_name", "All")));
        stored.put("cubitus_level", List.of(Map.of("id", id(15), "hierarchy_id", HIERARCHY, "assl_id", "CustomerLevel", "name", "Customer", "attribute_id", ATTRIBUTE, "ordinal", 0)));
        stored.put("cubitus_dimension_usage", List.of(Map.of("id", new UUID(2, 11), "measure_group_id", GROUP, "dimension_id", DIMENSION, "assl_id", "Customer", "name", "Customer", "foreign_key", "customer_id", "attribute_id", ATTRIBUTE)));
    }
    @Test public void migrationManifestIncludesNormalizedMultidimensionalModel() {
        var migrations = new MetadataMigrationSource().load();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), migrations.stream().map(m -> m.version()).toList());
        assertEquals("multidimensional_model", migrations.get(5).description());
    }
    private static int indexOf(List<String> values, String... fragments) {
        for (int i = 0; i < values.size(); i++) {
            String value = values.get(i);
            if (Arrays.stream(fragments).allMatch(value::contains)) return i;
        }
        return -1;
    }
}
