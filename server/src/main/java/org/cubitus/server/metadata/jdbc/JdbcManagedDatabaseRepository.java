package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.cubitus.server.metadata.ManagedDatabase;

/** The caller owns the connection and transaction. Identity fields are never updated. */
public final class JdbcManagedDatabaseRepository {
    private static final String COLUMNS = "id, assl_id, name, model_version, definition_version, security_version, queryable, current_generation_id";

    public ManagedDatabase create(Connection connection, ManagedDatabase database) throws SQLException {
        if (database.modelVersion() != 0 || database.definitionVersion() != 0 || database.securityVersion() != 0) {
            throw new IllegalArgumentException("New Database semantic versions must start at zero");
        }
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO cubitus_database (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setObject(1, database.id());
            insert.setString(2, database.asslId());
            insert.setString(3, database.name());
            insert.setLong(4, database.modelVersion());
            insert.setLong(5, database.definitionVersion());
            insert.setLong(6, database.securityVersion());
            insert.setBoolean(7, database.queryable());
            insert.setObject(8, database.currentGenerationId());
            insert.executeUpdate();
            return database;
        }
    }

    public Optional<ManagedDatabase> findById(Connection connection, UUID id) throws SQLException {
        return find(connection, "id", id, false);
    }
    public Optional<ManagedDatabase> findByAsslId(Connection connection, String asslId) throws SQLException {
        return find(connection, "assl_id", asslId, false);
    }
    public Optional<ManagedDatabase> findByName(Connection connection, String name) throws SQLException {
        return find(connection, "name", name, false);
    }
    public Optional<ManagedDatabase> lockById(Connection connection, UUID id) throws SQLException {
        return find(connection, "id", id, true);
    }
    public List<ManagedDatabase> list(Connection connection) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM cubitus_database ORDER BY assl_id");
             ResultSet rows = query.executeQuery()) {
            List<ManagedDatabase> result = new ArrayList<>();
            while (rows.next()) result.add(map(rows));
            return List.copyOf(result);
        }
    }
    public void delete(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM cubitus_database WHERE id = ?")) {
            delete.setObject(1, id);
            if (delete.executeUpdate() != 1) throw new SQLException("Managed Database not found", "02000");
        }
    }

    private Optional<ManagedDatabase> find(Connection connection, String column, Object value, boolean lock) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT " + COLUMNS + " FROM cubitus_database WHERE "
            + column + " = ?" + (lock ? " FOR UPDATE" : ""))) {
            query.setObject(1, value);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        }
    }
    private static ManagedDatabase map(ResultSet rows) throws SQLException {
        return new ManagedDatabase(rows.getObject("id", UUID.class), rows.getString("assl_id"),
            rows.getString("name"), rows.getLong("model_version"), rows.getLong("definition_version"),
            rows.getLong("security_version"), rows.getBoolean("queryable"),
            rows.getObject("current_generation_id", UUID.class));
    }

    /** Compare all semantic versions so a stale writer cannot overwrite a committed mutation. */
    public void updateVersions(Connection connection, ManagedDatabase previous, ManagedDatabase next) throws SQLException {
        if (!previous.id().equals(next.id()) || !previous.asslId().equals(next.asslId())
            || next.modelVersion() < previous.modelVersion() || next.definitionVersion() < previous.definitionVersion()
            || next.securityVersion() < previous.securityVersion()) {
            throw new IllegalArgumentException("Database identities are stable and versions cannot decrease");
        }
        try (PreparedStatement update = connection.prepareStatement("UPDATE cubitus_database SET name = ?, model_version = ?, "
            + "definition_version = ?, security_version = ?, queryable = ?, current_generation_id = ?"
            + " WHERE id = ? AND model_version = ? AND definition_version = ? AND security_version = ?")) {
            update.setString(1, next.name());
            update.setLong(2, next.modelVersion());
            update.setLong(3, next.definitionVersion());
            update.setLong(4, next.securityVersion());
            update.setBoolean(5, next.queryable());
            update.setObject(6, next.currentGenerationId());
            update.setObject(7, previous.id());
            update.setLong(8, previous.modelVersion());
            update.setLong(9, previous.definitionVersion());
            update.setLong(10, previous.securityVersion());
            if (update.executeUpdate() != 1) throw new SQLException("Managed Database changed concurrently", "40001");
        }
    }
}
