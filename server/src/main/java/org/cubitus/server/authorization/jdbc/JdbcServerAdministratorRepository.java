package org.cubitus.server.authorization.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.cubitus.server.authorization.PrincipalIdentity;
import org.cubitus.server.authorization.ServerAdministrator;
import org.cubitus.server.authorization.ServerAdministratorRepository;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;

public final class JdbcServerAdministratorRepository implements ServerAdministratorRepository {
    private static final String COLUMNS = "issuer, subject, bootstrap, created_at, updated_at";
    private final MetadataTransactionManager transactions;

    public JdbcServerAdministratorRepository(MetadataTransactionManager transactions) {
        this.transactions = Objects.requireNonNull(transactions);
    }

    @Override public Optional<ServerAdministrator> findBootstrap() {
        return transactions.read(JdbcServerAdministratorRepository::findBootstrap);
    }

    @Override public boolean isAdministrator(PrincipalIdentity identity) {
        return transactions.read(connection -> {
            try (PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM cubitus_server_administrator WHERE issuer = ? AND subject = ?")) {
                query.setString(1, identity.issuer());
                query.setString(2, identity.subject());
                try (ResultSet rows = query.executeQuery()) { return rows.next(); }
            }
        });
    }

    @Override public List<ServerAdministrator> list() {
        return transactions.read(connection -> {
            try (PreparedStatement query = connection.prepareStatement("SELECT " + COLUMNS
                + " FROM cubitus_server_administrator ORDER BY issuer, subject");
                ResultSet rows = query.executeQuery()) {
                List<ServerAdministrator> administrators = new ArrayList<>();
                while (rows.next()) administrators.add(map(rows));
                return List.copyOf(administrators);
            }
        });
    }

    @Override public ServerAdministrator insertBootstrapIfAbsent(PrincipalIdentity identity) {
        return transactions.write(connection -> {
            // The partial unique index serializes competing inserts. Never update the winning identity.
            try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO cubitus_server_administrator (issuer, subject, bootstrap) VALUES (?, ?, true) ON CONFLICT DO NOTHING")) {
                insert.setString(1, identity.issuer());
                insert.setString(2, identity.subject());
                insert.executeUpdate();
            }
            return findBootstrap(connection).orElseThrow(() -> new SQLException("Bootstrap identity conflict", "23505"));
        });
    }

    private static Optional<ServerAdministrator> findBootstrap(Connection connection) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT " + COLUMNS
            + " FROM cubitus_server_administrator WHERE bootstrap = true");
            ResultSet rows = query.executeQuery()) {
            return rows.next() ? Optional.of(map(rows)) : Optional.empty();
        }
    }

    private static ServerAdministrator map(ResultSet rows) throws SQLException {
        return new ServerAdministrator(new PrincipalIdentity(rows.getString("issuer"), rows.getString("subject")),
            rows.getBoolean("bootstrap"), rows.getTimestamp("created_at").toInstant(), rows.getTimestamp("updated_at").toInstant());
    }
}
