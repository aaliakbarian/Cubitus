package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class MetadataTransactionManagerTest {
    @Test public void datasourceReadsSecretFileOnlyAtConnectionTimeAndRejectsInlinePasswords() throws Exception {
        java.nio.file.Path secret = java.nio.file.Files.createTempFile("cubitus-metadata-password-", ".txt");
        try {
            java.nio.file.Files.writeString(secret, "sensitive-password\n");
            var config = new org.cubitus.server.metadata.MetadataConfiguration(org.cubitus.server.metadata.MetadataMode.MANAGED,
                "jdbc:postgresql://invalid/db", "user", secret);
            DriverManagerDataSource dataSource = new DriverManagerDataSource(config);
            assertFalse(dataSource.toString().contains("sensitive-password"));
            assertFalse(config.toString().contains(secret.toString()));
            assertThrows(java.sql.SQLFeatureNotSupportedException.class, () -> dataSource.getConnection("user", "inline"));
            java.nio.file.Files.delete(secret);
            SQLException failure = assertThrows(SQLException.class, dataSource::getConnection);
            assertFalse(failure.toString().contains(secret.toString()));
        } finally {
            java.nio.file.Files.deleteIfExists(secret);
        }
    }
    @Test public void successfulWriteCommitsOnceAndClosesConnection() throws Exception {
        DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(source.getConnection()).thenReturn(connection);
        assertEquals("value", MetadataTransactionManager.jdbc(source).write(c -> { assertSame(connection, c); return "value"; }));
        verify(connection).setAutoCommit(false);
        verify(connection).commit();
        verify(connection, never()).rollback();
        verify(connection).close();
    }
    @Test public void rollsBackCheckedRuntimeAndErrorFailuresAndPreservesSuppressedRollback() throws Exception {
        for (Throwable failure : new Throwable[] {new SQLException("failure"), new IllegalStateException("failure"), new AssertionError("failure")}) {
            DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
            Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
            when(source.getConnection()).thenReturn(connection);
            doThrow(new SQLException("rollback failed")).when(connection).rollback();
            Throwable thrown = assertThrows(Throwable.class, () -> MetadataTransactionManager.jdbc(source).write(c -> {
                if (failure instanceof SQLException sql) throw sql;
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw (Error) failure;
            }));
            assertTrue(thrown == failure || thrown.getCause() == failure);
            assertEquals(1, failure.getSuppressed().length);
            verify(connection, never()).commit();
            verify(connection).close();
        }
    }
    @Test public void failedCommitRollsBackAndReadUsesAnExplicitReadOnlyTransaction() throws Exception {
        DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(source.getConnection()).thenReturn(connection);
        doThrow(new SQLException("commit failed")).when(connection).commit();
        assertThrows(IllegalStateException.class, () -> MetadataTransactionManager.jdbc(source).write(c -> null));
        verify(connection).rollback();
        reset(connection);
        assertEquals(Integer.valueOf(42), MetadataTransactionManager.jdbc(source).read(c -> 42));
        verify(connection).setReadOnly(true);
        verify(connection).setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        verify(connection).setAutoCommit(false);
        verify(connection).commit();
        verify(connection, never()).rollback();
        verify(connection).close();
    }
    @Test public void failedReadRollsBackItsReadOnlyTransactionAndCloses() throws Exception {
        DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(source.getConnection()).thenReturn(connection);
        IllegalStateException failure = new IllegalStateException("read failed");

        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> MetadataTransactionManager.jdbc(source).read(c -> { throw failure; })));

        verify(connection).setReadOnly(true);
        verify(connection).setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        verify(connection).setAutoCommit(false);
        verify(connection).rollback();
        verify(connection, never()).commit();
        verify(connection).close();
    }
}
