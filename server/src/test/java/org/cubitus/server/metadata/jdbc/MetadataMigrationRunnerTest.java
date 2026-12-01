package org.cubitus.server.metadata.jdbc;

import java.sql.*;
import javax.sql.DataSource;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class MetadataMigrationRunnerTest {
    private static final String ROOT = "org/cubitus/server/metadata/migrations/";
    private final DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final Statement statement = mock(Statement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement history = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private MetadataMigrationRunner runner(String... names) throws Exception {
        when(source.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.prepareStatement(anyString())).thenReturn(history);
        when(history.executeQuery()).thenReturn(rows);
        return new MetadataMigrationRunner(new MetadataMigrationSource(getClass().getClassLoader(),
            java.util.Arrays.stream(names).map(n -> ROOT + n).toList()));
    }
    @Test public void commitsMigrationAndHistoryTogetherUnderAdvisoryLock() throws Exception {
        runner("V001__first.sql").migrate(source);
        InOrder order = inOrder(connection, statement, history);
        order.verify(statement).executeQuery(contains("pg_advisory_lock"));
        order.verify(connection).setAutoCommit(false);
        order.verify(statement).execute(contains("CREATE TABLE IF NOT EXISTS cubitus_schema_history"));
        order.verify(connection).commit();
        order.verify(statement).execute("SELECT 1;\n");
        order.verify(history).setInt(1, 1);
        order.verify(history).executeUpdate();
        order.verify(connection).commit();
        order.verify(statement).executeQuery(contains("pg_advisory_unlock"));
        order.verify(connection).close();
    }
    @Test public void checksumMismatchFailsBeforeMigrationExecution() throws Exception {
        MetadataMigrationRunner runner = runner("V001__first.sql");
        when(rows.next()).thenReturn(true, false);
        when(rows.getInt("version")).thenReturn(1);
        when(rows.getString("checksum")).thenReturn("changed");
        assertThrows(IllegalStateException.class, () -> runner.migrate(source));
        verify(statement, never()).execute("SELECT 1;\n");
        verify(connection).rollback();
        verify(statement).executeQuery(contains("pg_advisory_unlock"));
        verify(connection).close();
    }
    @Test public void failedSqlRollsBackMigrationWithoutHistoryAndReleasesLock() throws Exception {
        MetadataMigrationRunner runner = runner("V001__first.sql", "V002__rollback.sql");
        doThrow(new SQLException("unsafe database detail")).when(statement).execute(contains("missing_table"));
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> runner.migrate(source));
        assertFalse(failure.getMessage().contains("unsafe"));
        verify(connection).rollback();
        verify(history, times(1)).executeUpdate();
        verify(statement).executeQuery(contains("pg_advisory_unlock"));
        verify(connection).close();
    }
    @Test public void rejectsUnknownOrNoncontiguousAppliedHistory() throws Exception {
        MetadataMigrationRunner runner = runner("V001__first.sql");
        when(rows.next()).thenReturn(true, false);
        when(rows.getInt("version")).thenReturn(2);
        assertThrows(IllegalStateException.class, () -> runner.migrate(source));
        verify(statement, never()).execute("SELECT 1;\n");
    }
    @Test public void rollbackFailureNeverEnablesAutoCommitOnPartialMigration() throws Exception {
        MetadataMigrationRunner runner = runner("V001__first.sql", "V002__rollback.sql");
        doThrow(new SQLException("migration failed")).when(statement).execute(contains("missing_table"));
        doThrow(new SQLException("rollback failed")).when(connection).rollback();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> runner.migrate(source));
        assertEquals(1, failure.getCause().getSuppressed().length);
        // Enabling auto-commit after a failed rollback may commit the partial migration.
        verify(connection, times(1)).setAutoCommit(true);
        verify(connection).close();
    }
    @Test public void matchingAppliedChecksumSkipsMigrationSql() throws Exception {
        MetadataMigrationRunner runner = runner("V001__first.sql");
        when(rows.next()).thenReturn(true, false);
        when(rows.getInt("version")).thenReturn(1);
        when(rows.getString("checksum")).thenReturn("b4e0497804e46e0a0b0b8c31975b062152d551bac49c3c2e80932567b4085dcd");
        runner.migrate(source);
        verify(statement, never()).execute("SELECT 1;\n");
        verify(history, never()).executeUpdate();
        verify(connection).close();
    }
}
