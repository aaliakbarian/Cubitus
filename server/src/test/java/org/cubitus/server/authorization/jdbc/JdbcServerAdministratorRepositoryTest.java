package org.cubitus.server.authorization.jdbc;

import java.sql.*;
import java.time.Instant;
import javax.sql.DataSource;
import org.cubitus.server.authorization.*;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;
import org.cubitus.server.metadata.jdbc.MetadataMigrationSource;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class JdbcServerAdministratorRepositoryTest {
    private final DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement statement = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PrincipalIdentity identity = new PrincipalIdentity("issuer", "sub ' OR 1=1");
    private JdbcServerAdministratorRepository repository() throws Exception {
        when(source.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.getString("issuer")).thenReturn("issuer");
        when(rows.getString("subject")).thenReturn("sub ' OR 1=1");
        when(rows.getBoolean("bootstrap")).thenReturn(true);
        when(rows.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.EPOCH));
        when(rows.getTimestamp("updated_at")).thenReturn(Timestamp.from(Instant.EPOCH));
        return new JdbcServerAdministratorRepository(MetadataTransactionManager.jdbc(source));
    }

    @Test public void insertsBootstrapAtomicallyAndReturnsWinningIdentityWithoutReplacement() throws Exception {
        var repository = repository();
        when(rows.next()).thenReturn(true);
        assertEquals(identity, repository.insertBootstrapIfAbsent(new PrincipalIdentity("changed", "replacement")).identity());
        verify(connection).prepareStatement(contains("ON CONFLICT DO NOTHING"));
        verify(statement).setString(1, "changed");
        verify(statement).setString(2, "replacement");
        verify(connection).commit();
        verify(connection, never()).prepareStatement(contains("UPDATE"));
    }

    @Test public void exactIssuerAndSubjectAreBoundAndRowsMapAllPersistedFields() throws Exception {
        var repository = repository();
        when(rows.next()).thenReturn(true, false, true, false, true, false);
        var bootstrap = repository.findBootstrap().orElseThrow();
        assertEquals(identity, bootstrap.identity());
        assertTrue(bootstrap.bootstrap());
        assertEquals(Instant.EPOCH, bootstrap.createdAt());
        assertEquals(Instant.EPOCH, bootstrap.updatedAt());
        assertFalse(repository.isAdministrator(new PrincipalIdentity("Issuer", "sub ' OR 1=1")));
        verify(statement).setString(1, "Issuer");
        verify(statement).setString(2, "sub ' OR 1=1");
        assertEquals(1, repository.list().size());
        verify(connection, atLeastOnce()).prepareStatement(contains("issuer = ? AND subject = ?"));
    }

    @Test public void manifestRegistersOrderedFoundationAndAdministratorMigration() {
        assertEquals(java.util.List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), new MetadataMigrationSource().load().stream().map(m -> m.version()).toList());
        assertEquals("server_administrators", new MetadataMigrationSource().load().get(1).description());
    }
}
