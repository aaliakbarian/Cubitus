package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;

/** Run before exposing managed repositories. Each migration and its history row commit atomically. */
public final class MetadataMigrationRunner {
    private static final long LOCK_ID = 18934893192866131L;
    private static final String HISTORY = "CREATE TABLE IF NOT EXISTS cubitus_schema_history ("
        + "version integer PRIMARY KEY CHECK (version > 0), description text NOT NULL, "
        + "checksum varchar(64) NOT NULL CHECK (checksum ~ '^[a-f0-9]{64}$'), "
        + "installed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP)";
    private final MetadataMigrationSource source;

    public MetadataMigrationRunner() { this(new MetadataMigrationSource()); }
    public MetadataMigrationRunner(MetadataMigrationSource source) { this.source = java.util.Objects.requireNonNull(source); }

    public void migrate(DataSource dataSource) {
        List<MetadataMigration> migrations = source.load();
        try (Connection connection = dataSource.getConnection()) {
            boolean locked = false;
            Throwable failure = null;
            try {
                connection.setAutoCommit(true);
                advisory(connection, "pg_advisory_lock");
                locked = true;
                connection.setAutoCommit(false);
                try (Statement statement = connection.createStatement()) { statement.execute(HISTORY); }
                connection.commit();
                int applied = validateHistory(connection, migrations);
                for (MetadataMigration migration : migrations.subList(applied, migrations.size())) {
                    try (Statement statement = connection.createStatement()) { statement.execute(source.sql(migration)); }
                    try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO cubitus_schema_history (version, description, checksum) VALUES (?, ?, ?)")) {
                        insert.setInt(1, migration.version());
                        insert.setString(2, migration.description());
                        insert.setString(3, migration.checksum());
                        insert.executeUpdate();
                    }
                    connection.commit();
                }
                // Finish the validation-only read transaction when no migrations were pending.
                if (applied == migrations.size()) connection.commit();
            } catch (SQLException | RuntimeException | Error e) {
                failure = e;
                try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            } finally {
                if (locked) {
                    try {
                        // Never enable auto-commit here: a failed rollback must not commit partial work.
                        // If the connection cannot execute unlock, closing it releases the session lock.
                        advisory(connection, "pg_advisory_unlock");
                    } catch (SQLException unlock) {
                        if (failure != null) failure.addSuppressed(unlock); else throw unlock;
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Metadata migration failed", e);
        }
    }

    private static int validateHistory(Connection connection, List<MetadataMigration> migrations) throws SQLException {
        int applied = 0;
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT version, checksum FROM cubitus_schema_history ORDER BY version"); ResultSet rows = query.executeQuery()) {
            while (rows.next()) {
                int version = rows.getInt("version");
                if (version != applied + 1 || version > migrations.size()
                    || !migrations.get(version - 1).checksum().equals(rows.getString("checksum"))) {
                    throw new IllegalStateException("Metadata migration history or checksum mismatch");
                }
                applied++;
            }
        }
        return applied;
    }

    private static void advisory(Connection connection, String function) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet ignored = statement.executeQuery("SELECT " + function + "(" + LOCK_ID + ")")) {
            // Only fixed internal function names and the fixed lock identity enter this statement.
        }
    }
}
