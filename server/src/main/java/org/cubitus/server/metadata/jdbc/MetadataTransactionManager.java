package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;

public interface MetadataTransactionManager {
    <T> T read(SqlWork<T> work);
    <T> T write(SqlWork<T> work);

    interface SqlWork<T> { T execute(Connection connection) throws SQLException; }

    static MetadataTransactionManager jdbc(DataSource source) {
        Objects.requireNonNull(source);
        return new MetadataTransactionManager() {
            @Override public <T> T read(SqlWork<T> work) {
                try (Connection connection = source.getConnection()) {
                    connection.setReadOnly(true);
                    connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                    connection.setAutoCommit(false);
                    try {
                        T result = work.execute(connection);
                        connection.commit();
                        return result;
                    } catch (SQLException | RuntimeException | Error failure) {
                        try { connection.rollback(); }
                        catch (SQLException rollback) { failure.addSuppressed(rollback); }
                        throw failure;
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException("Metadata read failed", e);
                }
            }

            @Override public <T> T write(SqlWork<T> work) {
                try (Connection connection = source.getConnection()) {
                    try {
                        connection.setAutoCommit(false);
                        T result = work.execute(connection);
                        connection.commit();
                        return result;
                    } catch (SQLException | RuntimeException | Error failure) {
                        try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                        throw failure;
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException("Metadata write failed", e);
                }
            }
        };
    }
}
