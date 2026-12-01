package org.cubitus.server.metadata.source;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;
import org.cubitus.server.metadata.jdbc.*;
import org.cubitus.server.metadata.source.jdbc.JdbcDataSourceRepository;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.cubitus.server.metadata.crypto.AesGcmCredentialCipherTest.keys;

public class JdbcDataSourceRepositoryTest {
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private final UUID db = UUID.randomUUID(), id = UUID.randomUUID();
    private final AesGcmCredentialCipher cipher = new AesGcmCredentialCipher(keys((byte) 3));
    private final JdbcDataSourceRepository repository = new JdbcDataSourceRepository(cipher);
    private ManagedDataSource source(String name, long version) {
        return new ManagedDataSource(id, db, "stable", name, "jdbc:postgresql://offline.invalid/db",
            "org.postgresql.Driver", Map.of("user", "reader"), version, true);
    }
    private DataSourceCredential credential() {
        return new DataSourceCredential(db, id, "PASSWORD", cipher.encrypt("sensitive-password".toCharArray(),
            new CredentialIdentity(db, id, "PASSWORD", 1)));
    }
    private void setup() throws Exception {
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeUpdate()).thenReturn(1);
        when(statement.executeQuery()).thenReturn(rows);
    }
    @Test public void createsOfflineInCallerTransactionWithCiphertextOnlyAndScopedDeletion() throws Exception {
        setup();
        repository.create(connection, source("Original", 0), credential());
        verify(statement, never()).setString(anyInt(), eq("sensitive-password"));
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(db));
        verify(statement, atLeastOnce()).setObject(anyInt(), eq(id));
        verify(statement, atLeastOnce()).setBytes(anyInt(), any(byte[].class));
        repository.delete(connection, db, id);
        verify(connection).prepareStatement("DELETE FROM cubitus_datasource WHERE database_id = ? AND id = ?");
        verify(connection, never()).commit();
        verify(connection, never()).close();
    }
    @Test public void renamePreservesIdentityAndUsesOptimisticVersionWhileStaleWriteFails() throws Exception {
        setup();
        repository.update(connection, source("Original", 0), source("Renamed", 1), credential());
        verify(statement).setString(anyInt(), eq("Renamed"));
        when(statement.executeUpdate()).thenReturn(0);
        assertEquals("40001", assertThrows(SQLException.class, () -> repository.update(
            connection, source("Original", 0), source("Renamed", 1), credential())).getSQLState());
        assertThrows(IllegalArgumentException.class, () -> repository.update(connection, source("Original", 0),
            new ManagedDataSource(UUID.randomUUID(), db, "stable", "Renamed", source("Original", 0).jdbcUrl(),
                "org.postgresql.Driver", Map.of(), 1, true), credential()));
    }
    @Test public void missingLookupIsScopedAndUnreadableCredentialFailsBeforeWrite() throws Exception {
        setup();
        when(rows.next()).thenReturn(false);
        assertTrue(repository.findById(connection, db, id).isEmpty());
        verify(statement).setObject(1, db);
        verify(statement).setObject(2, id);
        clearInvocations(connection, statement);
        var moved = new DataSourceCredential(db, UUID.randomUUID(), "PASSWORD", credential().encrypted());
        assertThrows(IllegalArgumentException.class, () -> repository.create(connection, source("Name", 0), moved));
        verify(connection, never()).prepareStatement(anyString());
    }
    @Test public void manifestIncludesDatasourceMigration() {
        var migrations = new MetadataMigrationSource().load();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), migrations.stream().map(MetadataMigration::version).toList());
        assertEquals("managed_datasources", migrations.get(3).description());
    }
}
