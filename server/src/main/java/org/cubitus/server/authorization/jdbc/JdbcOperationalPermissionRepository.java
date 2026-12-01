package org.cubitus.server.authorization.jdbc;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.cubitus.server.authorization.OperationalPermission;
import org.cubitus.server.authorization.BootstrapAdministratorProtectedException;
import org.cubitus.server.authorization.OperationalPermissionRepository;
import org.cubitus.server.authorization.PrincipalIdentity;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;

public final class JdbcOperationalPermissionRepository implements OperationalPermissionRepository {
    private final MetadataTransactionManager transactions;

    public JdbcOperationalPermissionRepository(MetadataTransactionManager transactions) {
        this.transactions = Objects.requireNonNull(transactions);
    }

    @Override public Set<OperationalPermission> permissionsFor(PrincipalIdentity identity, UUID databaseId) {
        Objects.requireNonNull(identity);
        Objects.requireNonNull(databaseId);
        return transactions.read(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT p.permission FROM cubitus_database_permission p JOIN cubitus_role_member m"
                + " ON p.database_id = m.database_id AND p.role_id = m.role_id"
                + " WHERE m.issuer = ? AND m.subject = ? AND p.database_id = ?")) {
                query.setString(1, identity.issuer());
                query.setString(2, identity.subject());
                query.setObject(3, databaseId);
                try (ResultSet rows = query.executeQuery()) {
                    Set<OperationalPermission> result = EnumSet.noneOf(OperationalPermission.class);
                    while (rows.next()) result.add(OperationalPermission.valueOf(rows.getString("permission")));
                    return Set.copyOf(result);
                }
            }
        });
    }

    @Override public void replaceAdministratorMembers(PrincipalIdentity actor, List<PrincipalIdentity> members) {
        Objects.requireNonNull(actor);
        if (members == null || members.stream().anyMatch(Objects::isNull)
            || new HashSet<>(members).size() != members.size()) {
            throw new IllegalArgumentException("Administrator membership must contain unique valid identities");
        }
        List<PrincipalIdentity> replacement = List.copyOf(members);
        transactions.write(connection -> {
            // Serializes replacements, including changes to an actor who passed an earlier request check.
            // This also conflicts with bootstrap inserts so the complete membership cannot change under us.
            try (PreparedStatement lock = connection.prepareStatement(
                "LOCK TABLE cubitus_server_administrator IN SHARE ROW EXCLUSIVE MODE")) {
                lock.execute();
            }
            boolean authorized = false;
            PrincipalIdentity bootstrap = null;
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT issuer, subject, bootstrap FROM cubitus_server_administrator FOR UPDATE");
                ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    PrincipalIdentity identity = new PrincipalIdentity(rows.getString("issuer"), rows.getString("subject"));
                    if (identity.equals(actor)) authorized = true;
                    if (rows.getBoolean("bootstrap")) bootstrap = identity;
                }
            }
            if (!authorized) throw new SecurityException("Operational permission denied");
            if (bootstrap == null) throw new IllegalStateException("Bootstrap administrator is unavailable");
            if (!replacement.contains(bootstrap)) throw new BootstrapAdministratorProtectedException();
            try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM cubitus_server_administrator WHERE bootstrap = false")) {
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO cubitus_server_administrator (issuer, subject, bootstrap) VALUES (?, ?, false) ON CONFLICT DO NOTHING")) {
                for (PrincipalIdentity identity : replacement) {
                    insert.setString(1, identity.issuer());
                    insert.setString(2, identity.subject());
                    insert.executeUpdate();
                }
            }
            return null;
        });
    }
}
