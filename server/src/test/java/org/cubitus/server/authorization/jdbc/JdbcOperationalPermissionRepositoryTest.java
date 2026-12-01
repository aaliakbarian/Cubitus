package org.cubitus.server.authorization.jdbc;

import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.cubitus.server.authorization.*;
import org.cubitus.server.metadata.jdbc.*;
import org.junit.Test;
import org.mockito.MockMakers;
import org.mockito.InOrder;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class JdbcOperationalPermissionRepositoryTest {
    private static final PrincipalIdentity BOOTSTRAP = new PrincipalIdentity("issuer", "bootstrap");
    private static final PrincipalIdentity OTHER = new PrincipalIdentity("Issuer", "sub ' OR 1=1");
    private static final UUID DATABASE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final DataSource source = mock(DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement query = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement lock = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement members = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement delete = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final PreparedStatement insert = mock(PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ResultSet rows = mock(ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
    private JdbcOperationalPermissionRepository repository() throws Exception {
        when(source.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(startsWith("SELECT p.permission"))).thenReturn(query);
        when(connection.prepareStatement(startsWith("LOCK TABLE"))).thenReturn(lock);
        when(connection.prepareStatement(contains("FOR UPDATE"))).thenReturn(members);
        when(connection.prepareStatement(startsWith("DELETE"))).thenReturn(delete);
        when(connection.prepareStatement(startsWith("INSERT"))).thenReturn(insert);
        when(query.executeQuery()).thenReturn(rows);
        when(members.executeQuery()).thenReturn(rows);
        return new JdbcOperationalPermissionRepository(MetadataTransactionManager.jdbc(source));
    }
    private void bootstrapRows() throws Exception {
        when(rows.next()).thenReturn(true, false);
        when(rows.getString("issuer")).thenReturn("issuer");
        when(rows.getString("subject")).thenReturn("bootstrap");
        when(rows.getBoolean("bootstrap")).thenReturn(true);
    }
    @Test public void exactIdentityAndStableDatabaseAreBoundWhileAllPermissionsIncludingProcessAreStored() throws Exception {
        var repository = repository();
        when(rows.next()).thenReturn(true, true, true, false);
        when(rows.getString("permission")).thenReturn("ADMINISTER", "READ_DEFINITION", "PROCESS");
        assertEquals(Set.of(OperationalPermission.ADMINISTER, OperationalPermission.READ_DEFINITION, OperationalPermission.PROCESS), repository.permissionsFor(OTHER, DATABASE));
        verify(query).setString(1, "Issuer");
        verify(query).setString(2, "sub ' OR 1=1");
        verify(query).setObject(3, DATABASE);
        verify(connection).prepareStatement(contains("p.database_id = m.database_id AND p.role_id = m.role_id"));
        verify(connection).prepareStatement(contains("m.issuer = ? AND m.subject = ?"));
    }
    @Test public void noMembershipReturnsEmptyAndUnknownPermissionFailsClosed() throws Exception {
        var repository = repository();
        when(rows.next()).thenReturn(false);
        assertTrue(repository.permissionsFor(OTHER, DATABASE).isEmpty());
        when(rows.next()).thenReturn(true, false);
        when(rows.getString("permission")).thenReturn("ROOT");
        assertThrows(IllegalArgumentException.class, () -> repository.permissionsFor(OTHER, DATABASE));
    }
    @Test public void replacementLocksBeforeRecheckingActorAndPreservesBootstrapRow() throws Exception {
        var repository = repository();
        bootstrapRows();
        repository.replaceAdministratorMembers(BOOTSTRAP, List.of(BOOTSTRAP, OTHER));
        InOrder order = inOrder(connection, lock, members, delete, insert);
        order.verify(connection).setAutoCommit(false);
        order.verify(lock).execute();
        order.verify(members).executeQuery();
        order.verify(delete).executeUpdate();
        order.verify(insert).setString(1, "issuer");
        order.verify(insert).setString(2, "bootstrap");
        order.verify(insert).executeUpdate();
        order.verify(insert).setString(1, "Issuer");
        order.verify(insert).setString(2, "sub ' OR 1=1");
        order.verify(insert).executeUpdate();
        order.verify(connection).commit();
        verify(connection).prepareStatement(contains("WHERE bootstrap = false"));
        verify(connection, never()).rollback();
    }
    @Test public void revokedActorAndMissingBootstrapRejectBeforeAnyWrite() throws Exception {
        var repository = repository();
        bootstrapRows();
        assertThrows(SecurityException.class, () -> repository.replaceAdministratorMembers(OTHER, List.of(BOOTSTRAP, OTHER)));
        verify(delete, never()).executeUpdate();
        verify(connection).rollback();
        reset(rows);
        bootstrapRows();
        assertThrows(IllegalArgumentException.class, () -> repository.replaceAdministratorMembers(BOOTSTRAP, List.of(OTHER)));
        verify(delete, never()).executeUpdate();
        verify(connection, times(2)).rollback();
    }
    @Test public void insertionFailureRollsBackDeletionAndNeverCommits() throws Exception {
        var repository = repository();
        bootstrapRows();
        when(insert.executeUpdate()).thenThrow(new SQLException("constraint violation", "23514"));
        assertThrows(IllegalStateException.class, () -> repository.replaceAdministratorMembers(BOOTSTRAP, List.of(BOOTSTRAP, OTHER)));
        verify(delete).executeUpdate();
        verify(connection).rollback();
        verify(connection, never()).commit();
    }
    @Test public void invalidReplacementIsRejectedBeforeOpeningTransaction() throws Exception {
        var repository = repository();
        assertThrows(IllegalArgumentException.class, () -> repository.replaceAdministratorMembers(BOOTSTRAP, Arrays.asList(BOOTSTRAP, OTHER, null)));
        assertThrows(IllegalArgumentException.class, () -> repository.replaceAdministratorMembers(BOOTSTRAP, List.of(BOOTSTRAP, OTHER, OTHER)));
        verify(source, never()).getConnection();
    }
    @Test public void manifestIncludesOperationalPermissionsAfterFoundationAndBootstrap() {
        var migrations = new MetadataMigrationSource().load();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), migrations.stream().map(MetadataMigration::version).toList());
        assertEquals("operational_permissions", migrations.get(2).description());
    }
}
