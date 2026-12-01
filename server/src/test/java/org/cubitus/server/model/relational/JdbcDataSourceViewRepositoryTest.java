package org.cubitus.server.model.relational;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.jdbc.*;
import org.cubitus.server.model.relational.jdbc.JdbcDataSourceViewRepository;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.cubitus.server.model.relational.RelationalFixtures.*;

public class JdbcDataSourceViewRepositoryTest {
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private final DataSourceViewRepository repository = new JdbcDataSourceViewRepository();
    private void setup() throws Exception {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeUpdate()).thenReturn(1);
        when(statement.executeQuery()).thenReturn(rows);
    }
    @Test public void persistsRelationsColumnsKeysJoinsAndBindingsInCallerTransaction() throws Exception {
        setup(); repository.create(connection, valid());
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sql.capture());
        for (String table : List.of("cubitus_dsv", "cubitus_dsv_relation", "cubitus_dsv_column", "cubitus_dsv_primary_key",
            "cubitus_dsv_relationship", "cubitus_dsv_binding")) {
            assertTrue("missing insert: " + table, sql.getAllValues().stream().anyMatch(s -> s.startsWith("INSERT INTO " + table + " (")));
        }
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(DB));
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(DSV));
        verify(statement, atLeastOnce()).setString(anyInt(), eq("VIEW"));
        verify(statement, atLeastOnce()).setString(anyInt(), eq("INNER"));
        verify(connection, never()).commit(); verify(connection, never()).rollback(); verify(connection, never()).close();
    }
    @Test public void immutableIdentityAndOptimisticVersionProtectReplacementAndScopedDelete() throws Exception {
        setup(); var old = valid();
        var next = new ManagedDataSourceView(DSV, DB, old.asslId(), "Renamed", SOURCE, 1,
            old.relations(), old.primaryKeys(), old.relationships(), old.bindings());
        repository.update(connection, old, next);
        verify(statement, atLeastOnce()).setString(anyInt(), eq("Renamed"));
        when(statement.executeUpdate()).thenReturn(0);
        assertEquals("40001", assertThrows(SQLException.class, () -> repository.update(connection, old, next)).getSQLState());
        assertThrows(IllegalArgumentException.class, () -> repository.update(connection, old,
            new ManagedDataSourceView(new UUID(0, 99), DB, old.asslId(), "Renamed", SOURCE, 1,
                old.relations(), old.primaryKeys(), old.relationships(), old.bindings())));
        repository.delete(connection, DB, DSV);
        verify(connection).prepareStatement("DELETE FROM cubitus_dsv WHERE database_id = ? AND id = ?");
    }
    @Test public void writesAuthoredXsdTypes() throws Exception {
        setup(); var old = valid(); var relation = old.relations().stream().filter(r -> r.id().equals(SALES)).findFirst().orElseThrow();
        var typed = new PhysicalTable(relation.id(), relation.dataSourceId(), relation.asslId(), relation.schema(),
            relation.name(), relation.alias(), relation.columns(), Map.of("id", "int", "amount", "decimal", "customer_id", "string"));
        var relations = new ArrayList<ManagedRelation>(old.relations()); relations.remove(relation); relations.add(typed);
        var view = new ManagedDataSourceView(old.id(), old.databaseId(), old.asslId(), old.name(), old.dataSourceId(),
            old.definitionVersion(), relations, old.primaryKeys(), old.relationships(), old.bindings());
        repository.create(connection, view);
        verify(statement, atLeastOnce()).setString(anyInt(), eq("int"));
        verify(statement, atLeastOnce()).setString(anyInt(), eq("decimal"));
    }
    @Test public void absentLookupIsScopedAndNonTransactionalWriteIsRejected() throws Exception {
        setup(); when(rows.next()).thenReturn(false);
        assertTrue(repository.findById(connection, DB, DSV).isEmpty());
        verify(statement).setObject(1, DB); verify(statement).setObject(2, DSV);
        when(connection.getAutoCommit()).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> repository.create(connection, valid()));
    }
    @Test public void migrationManifestIncludesV005() {
        var migrations = new MetadataMigrationSource().load();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), migrations.stream().map(MetadataMigration::version).toList());
        assertEquals("datasource_views", migrations.get(4).description());
    }
    @Test public void readsAllStoredChildKindsAndDeclaredColumnsWithStableIdentities() throws Exception {
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            PreparedStatement query = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
            List<Map<String, Object>> data;
            if (sql.contains("FROM cubitus_dsv_column")) data = List.of(
                Map.of("relation_id", SALES, "column_name", "id"), Map.of("relation_id", SALES, "column_name", "customer_id"),
                Map.of("relation_id", SALES, "column_name", "amount"), Map.of("relation_id", CUSTOMER, "column_name", "id"),
                Map.of("relation_id", CUSTOMER, "column_name", "country_id"), Map.of("relation_id", CUSTOMER, "column_name", "name"));
            else if (sql.contains("FROM cubitus_dsv_relation WHERE")) data = List.of(
                Map.of("id", SALES, "datasource_id", SOURCE, "assl_id", "Sales", "relation_type", "TABLE", "schema_name", "public", "relation_name", "sales", "alias", "s"),
                Map.of("id", CUSTOMER, "datasource_id", SOURCE, "assl_id", "Customer", "relation_type", "VIEW", "schema_name", "public", "relation_name", "customer_view", "alias", "c"));
            else if (sql.contains("FROM cubitus_dsv_primary_key")) data = List.of(Map.of("id", new UUID(0, 7), "assl_id", "CustomerPk", "relation_id", CUSTOMER, "column_name", "id"));
            else if (sql.contains("FROM cubitus_dsv_relationship")) data = List.of(Map.of("id", new UUID(0, 8), "assl_id", "SalesCustomer", "join_type", "INNER",
                "left_relation_id", SALES, "left_column", "customer_id", "right_relation_id", CUSTOMER, "right_column", "id"));
            else if (sql.contains("FROM cubitus_dsv_binding")) {
                var fact = new HashMap<String, Object>();
                fact.put("id", new UUID(0, 9)); fact.put("object_id", "SalesFact"); fact.put("usage", "FACT"); fact.put("relation_id", SALES);
                data = List.of(fact, Map.of("id", new UUID(0, 10), "object_id", "Revenue", "usage", "MEASURE", "relation_id", SALES, "column_name", "amount"),
                    Map.of("id", new UUID(0, 11), "object_id", "CustomerName", "usage", "LEVEL", "relation_id", CUSTOMER, "column_name", "name"));
            } else data = List.of(Map.of("id", DSV, "database_id", DB, "assl_id", "SalesDsv", "name", "Sales DSV", "datasource_id", SOURCE, "definition_version", 0L));
            ResultSet result = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY)); int[] cursor = {-1};
            when(result.next()).thenAnswer(ignored -> ++cursor[0] < data.size());
            when(result.getObject(anyString(), eq(UUID.class))).thenAnswer(get -> data.get(cursor[0]).get(get.getArgument(0)));
            when(result.getString(anyString())).thenAnswer(get -> {
                if ("xsd_type".equals(get.getArgument(0))) return "string";
                return data.get(cursor[0]).get(get.getArgument(0));
            });
            when(result.getLong(anyString())).thenAnswer(get -> data.get(cursor[0]).get(get.getArgument(0)));
            when(query.executeQuery()).thenReturn(result);
            return query;
        });
        assertEquals(valid(), repository.findById(connection, DB, DSV).orElseThrow());
        assertEquals(List.of(valid()), repository.list(connection, DB));
    }
}
