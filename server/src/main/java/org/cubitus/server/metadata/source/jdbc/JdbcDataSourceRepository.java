package org.cubitus.server.metadata.source.jdbc;

import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;
import org.cubitus.server.metadata.source.*;

/** Metadata PostgreSQL only. This class never opens or tests a warehouse connection. */
public final class JdbcDataSourceRepository implements DataSourceRepository {
    private static final String COLUMNS = "id, database_id, assl_id, name, jdbc_url, driver_class, definition_version, executable";
    private final CredentialCipher cipher;
    public JdbcDataSourceRepository(CredentialCipher cipher) { this.cipher = Objects.requireNonNull(cipher); }

    @Override public void create(Connection connection, ManagedDataSource source, DataSourceCredential credential) throws SQLException {
        if (source.definitionVersion() != 0) throw new IllegalArgumentException("New source version must be zero");
        validate(source.databaseId(), source.id(), credential);
        lockDatabase(connection, source.databaseId());
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO cubitus_datasource (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setObject(1, source.id()); insert.setObject(2, source.databaseId());
            insert.setString(3, source.asslId()); insert.setString(4, source.name());
            insert.setString(5, source.jdbcUrl()); insert.setString(6, source.driverClass());
            insert.setLong(7, source.definitionVersion()); insert.setBoolean(8, source.executable());
            insert.executeUpdate();
        }
        insertProperties(connection, source);
        saveCredential(connection, credential);
    }

    @Override public Optional<ManagedDataSource> findById(Connection connection, UUID databaseId, UUID id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT " + COLUMNS + " FROM cubitus_datasource WHERE database_id = ? AND id = ?")) {
            query.setObject(1, databaseId); query.setObject(2, id);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? Optional.of(map(connection, rows)) : Optional.empty();
            }
        }
    }

    @Override public List<ManagedDataSource> list(Connection connection, UUID databaseId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT " + COLUMNS + " FROM cubitus_datasource WHERE database_id = ? ORDER BY assl_id")) {
            query.setObject(1, databaseId);
            try (ResultSet rows = query.executeQuery()) {
                List<ManagedDataSource> result = new ArrayList<>();
                while (rows.next()) result.add(map(connection, rows));
                return List.copyOf(result);
            }
        }
    }

    @Override public Optional<DataSourceCredential> findCredential(Connection connection, UUID databaseId, UUID id) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT credential_type, algorithm, format_version, key_version, ciphertext, nonce, tag"
            + " FROM cubitus_datasource_credential WHERE database_id = ? AND datasource_id = ?")) {
            query.setObject(1, databaseId); query.setObject(2, id);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                DataSourceCredential credential = new DataSourceCredential(databaseId, id, rows.getString("credential_type"),
                    new EncryptedCredential(rows.getString("algorithm"), rows.getInt("format_version"), rows.getInt("key_version"),
                        rows.getBytes("ciphertext"), rows.getBytes("nonce"), rows.getBytes("tag")));
                validate(databaseId, id, credential);
                return Optional.of(credential);
            }
        }
    }

    @Override public void update(Connection connection, ManagedDataSource previous, ManagedDataSource next,
        DataSourceCredential credential) throws SQLException {
        if (!previous.id().equals(next.id()) || !previous.databaseId().equals(next.databaseId())
            || !previous.asslId().equals(next.asslId()) || next.definitionVersion() != previous.definitionVersion() + 1) {
            throw new IllegalArgumentException("Source identities are immutable and version must advance once");
        }
        validate(next.databaseId(), next.id(), credential);
        lockDatabase(connection, next.databaseId());
        try (PreparedStatement update = connection.prepareStatement(
            "UPDATE cubitus_datasource SET name = ?, jdbc_url = ?, driver_class = ?, definition_version = ?, executable = ?"
            + " WHERE database_id = ? AND id = ? AND definition_version = ?")) {
            update.setString(1, next.name()); update.setString(2, next.jdbcUrl()); update.setString(3, next.driverClass());
            update.setLong(4, next.definitionVersion()); update.setBoolean(5, next.executable());
            update.setObject(6, next.databaseId()); update.setObject(7, next.id()); update.setLong(8, previous.definitionVersion());
            if (update.executeUpdate() != 1) throw new SQLException("Managed DataSource changed concurrently", "40001");
        }
        try (PreparedStatement delete = connection.prepareStatement(
            "DELETE FROM cubitus_datasource_property WHERE database_id = ? AND datasource_id = ?")) {
            delete.setObject(1, next.databaseId()); delete.setObject(2, next.id()); delete.executeUpdate();
        }
        insertProperties(connection, next);
        saveCredential(connection, credential);
    }

    @Override public void delete(Connection connection, UUID databaseId, UUID id) throws SQLException {
        lockDatabase(connection, databaseId);
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM cubitus_datasource WHERE database_id = ? AND id = ?")) {
            delete.setObject(1, databaseId); delete.setObject(2, id); delete.executeUpdate();
        }
    }

    private ManagedDataSource map(Connection connection, ResultSet row) throws SQLException {
        UUID db = row.getObject("database_id", UUID.class), id = row.getObject("id", UUID.class);
        Map<String, String> properties = new HashMap<>();
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT property_name, property_value FROM cubitus_datasource_property WHERE database_id = ? AND datasource_id = ?")) {
            query.setObject(1, db); query.setObject(2, id);
            try (ResultSet values = query.executeQuery()) {
                while (values.next()) properties.put(values.getString("property_name"), values.getString("property_value"));
            }
        }
        return new ManagedDataSource(id, db, row.getString("assl_id"), row.getString("name"),
            row.getString("jdbc_url"), row.getString("driver_class"), properties, row.getLong("definition_version"), row.getBoolean("executable"));
    }

    private void validate(UUID databaseId, UUID id, DataSourceCredential credential) {
        if (credential == null || !databaseId.equals(credential.databaseId()) || !id.equals(credential.dataSourceId())) {
            throw new IllegalArgumentException("Invalid DataSource credential identity");
        }
        char[] plaintext = cipher.decrypt(credential.encrypted(),
            new CredentialIdentity(databaseId, id, credential.credentialType(), credential.encrypted().formatVersion()));
        Arrays.fill(plaintext, '\0');
    }

    private static void lockDatabase(Connection connection, UUID databaseId) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement("SELECT id FROM cubitus_database WHERE id = ? FOR UPDATE")) {
            lock.setObject(1, databaseId);
            try (ResultSet ignored = lock.executeQuery()) { /* Serialize source mutations within this database. */ }
        }
    }

    private static void insertProperties(Connection connection, ManagedDataSource source) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
            "INSERT INTO cubitus_datasource_property (database_id, datasource_id, property_name, property_value) VALUES (?, ?, ?, ?)")) {
            for (Map.Entry<String, String> property : source.properties().entrySet()) {
                insert.setObject(1, source.databaseId()); insert.setObject(2, source.id());
                insert.setString(3, property.getKey()); insert.setString(4, property.getValue()); insert.executeUpdate();
            }
        }
    }

    private static void saveCredential(Connection connection, DataSourceCredential credential) throws SQLException {
        EncryptedCredential value = credential.encrypted();
        try (PreparedStatement insert = connection.prepareStatement(
            "INSERT INTO cubitus_datasource_credential (database_id, datasource_id, credential_type, algorithm,"
            + " format_version, key_version, ciphertext, nonce, tag) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT (database_id, datasource_id, credential_type) DO UPDATE SET algorithm = EXCLUDED.algorithm,"
            + " format_version = EXCLUDED.format_version, key_version = EXCLUDED.key_version, ciphertext = EXCLUDED.ciphertext,"
            + " nonce = EXCLUDED.nonce, tag = EXCLUDED.tag")) {
            insert.setObject(1, credential.databaseId()); insert.setObject(2, credential.dataSourceId());
            insert.setString(3, credential.credentialType()); insert.setString(4, value.algorithm());
            insert.setInt(5, value.formatVersion()); insert.setInt(6, value.keyVersion());
            insert.setBytes(7, value.ciphertext()); insert.setBytes(8, value.nonce()); insert.setBytes(9, value.tag());
            insert.executeUpdate();
        }
    }
}
