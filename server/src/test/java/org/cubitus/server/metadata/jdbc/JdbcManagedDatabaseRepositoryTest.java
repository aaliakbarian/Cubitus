package org.cubitus.server.metadata.jdbc;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class JdbcManagedDatabaseRepositoryTest {
    private final JdbcManagedDatabaseRepository repository = new JdbcManagedDatabaseRepository();
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet result = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private final UUID id = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private void setup() throws Exception {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(statement.executeUpdate()).thenReturn(1);
        when(result.next()).thenReturn(true);
        when(result.getObject("id", UUID.class)).thenReturn(id);
        when(result.getString("assl_id")).thenReturn("stable-assl");
        when(result.getString("name")).thenReturn("Renamed database");
        when(result.getLong("model_version")).thenReturn(3L);
        when(result.getLong("definition_version")).thenReturn(2L);
        when(result.getLong("security_version")).thenReturn(1L);
    }
    @Test public void createsDatabaseWithStableIdentityAndPropagatesDatabaseUniquenessFailure() throws Exception {
        setup();
        ManagedDatabase value = ManagedDatabase.create(id, "assl", "name ' OR 1=1");
        repository.create(connection, value);
        verify(statement).setObject(1, id);
        verify(statement).setString(2, "assl");
        verify(statement).setString(3, "name ' OR 1=1");
        doThrow(new SQLException("duplicate", "23505")).when(statement).executeUpdate();
        assertEquals("23505", assertThrows(SQLException.class, () -> repository.create(connection, value)).getSQLState());
        verify(connection, never()).commit();
    }
    @Test public void mapsEveryColumnAndOnlyExplicitLockLookupUsesForUpdate() throws Exception {
        // Existing persisted rows must continue to map their advanced semantic versions.
        setup();
        ManagedDatabase database = repository.findById(connection, id).orElseThrow();
        assertEquals(id, database.id());
        assertEquals("stable-assl", database.asslId());
        assertEquals("Renamed database", database.name());
        assertEquals(3, database.modelVersion());
        assertEquals(2, database.definitionVersion());
        assertEquals(1, database.securityVersion());
        assertFalse(database.queryable());
        assertNull(database.currentGenerationId());
        repository.findByAsslId(connection, "stable-assl");
        repository.findByName(connection, "Renamed database");
        repository.lockById(connection, id);
        ArgumentCaptor<String> queries = ArgumentCaptor.forClass(String.class);
        verify(connection, times(4)).prepareStatement(queries.capture());
        assertTrue(queries.getAllValues().subList(0, 3).stream().noneMatch(q -> q.contains("FOR UPDATE")));
        assertTrue(queries.getAllValues().get(3).endsWith(" FOR UPDATE"));
        when(result.next()).thenReturn(false);
        assertTrue(repository.findByName(connection, "missing").isEmpty());
    }
    @Test public void creationRejectsNonzeroInitialSemanticVersionsBeforeWriting() throws Exception {
        setup();
        for (long[] versions : new long[][] {{7, 0, 0}, {0, 0, 4}, {0, 2, 0}, {7, 2, 4}}) {
            ManagedDatabase database = new ManagedDatabase(id, "assl", "New database",
                versions[0], versions[1], versions[2], false, null);
            assertThrows(IllegalArgumentException.class, () -> repository.create(connection, database));
        }
        verify(connection, never()).prepareStatement(anyString());
        verify(statement, never()).executeUpdate();
    }
    @Test public void versionsAdvanceWithoutChangingIdentityAndRejectStaleOrDecreasingValues() throws Exception {
        setup();
        ManagedDatabase old = repository.findById(connection, id).orElseThrow();
        ManagedDatabase next = new ManagedDatabase(id, old.asslId(), "New name", 4, 3, 2, false, null);
        repository.updateVersions(connection, old, next);
        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(connection, times(2)).prepareStatement(query.capture());
        assertFalse(query.getValue().substring(0, query.getValue().indexOf(" WHERE")).contains("assl_id"));
        assertThrows(IllegalArgumentException.class, () -> repository.updateVersions(connection, old,
            new ManagedDatabase(id, "different", old.name(), 4, 3, 2, false, null)));
        assertThrows(IllegalArgumentException.class, () -> repository.updateVersions(connection, old,
            new ManagedDatabase(id, old.asslId(), old.name(), 2, 2, 1, false, null)));
        when(statement.executeUpdate()).thenReturn(0);
        assertThrows(SQLException.class, () -> repository.updateVersions(connection, old, next));
    }
    @Test public void listsAllManagedDatabasesInStableAsslOrderWithoutLocking() throws Exception {
        setup();
        UUID second = UUID.fromString("22222222-2222-2222-2222-222222222222");
        when(result.next()).thenReturn(true, true, false);
        when(result.getObject("id", UUID.class)).thenReturn(id, second);
        when(result.getString("assl_id")).thenReturn("a", "b");
        when(result.getString("name")).thenReturn("A", "B");

        List<ManagedDatabase> databases = repository.list(connection);

        assertEquals(List.of(id, second), databases.stream().map(ManagedDatabase::id).toList());
        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(query.capture());
        assertTrue(query.getValue().endsWith(" ORDER BY assl_id"));
        assertFalse(query.getValue().contains("FOR UPDATE"));
    }
}
