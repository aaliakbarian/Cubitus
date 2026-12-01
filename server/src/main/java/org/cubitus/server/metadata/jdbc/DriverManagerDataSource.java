package org.cubitus.server.metadata.jdbc;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.cubitus.server.metadata.MetadataConfiguration;
import org.cubitus.server.metadata.MetadataMode;

/** Unpooled JDBC source. The password is read only when opening a connection. */
public final class DriverManagerDataSource implements DataSource {
    private final MetadataConfiguration configuration;

    public DriverManagerDataSource(MetadataConfiguration configuration) {
        if (configuration.mode() != MetadataMode.MANAGED) throw new IllegalArgumentException("Managed metadata is required");
        this.configuration = configuration;
    }

    @Override public Connection getConnection() throws SQLException {
        Properties properties = new Properties();
        try {
            String password = Files.readString(configuration.passwordFile());
            if (password.endsWith("\n")) password = password.substring(0, password.length() - 1);
            if (password.endsWith("\r")) password = password.substring(0, password.length() - 1);
            if (password.isEmpty() || password.indexOf('\n') >= 0 || password.indexOf('\r') >= 0) {
                throw new SQLException("Invalid metadata password file");
            }
            properties.setProperty("user", configuration.jdbcUser());
            properties.setProperty("password", password);
            // DriverManager may have initialized before the webapp class loader existed.
            Class.forName("org.postgresql.Driver");
            return DriverManager.getConnection(configuration.jdbcUrl(), properties);
        } catch (IOException e) {
            throw new SQLException("Cannot read metadata password file");
        } catch (ClassNotFoundException e) {
            throw new SQLException("PostgreSQL JDBC driver is unavailable", e);
        } finally {
            properties.clear();
        }
    }

    @Override public Connection getConnection(String username, String password) throws SQLException {
        throw new SQLFeatureNotSupportedException("Use the configured metadata password file");
    }
    @Override public PrintWriter getLogWriter() { return null; }
    @Override public void setLogWriter(PrintWriter writer) throws SQLException {
        throw new SQLFeatureNotSupportedException("JDBC logging is disabled");
    }
    @Override public int getLoginTimeout() { return DriverManager.getLoginTimeout(); }
    @Override public void setLoginTimeout(int seconds) { DriverManager.setLoginTimeout(seconds); }
    @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean isWrapperFor(Class<?> type) { return type != null && type.isInstance(this); }
    @Override public <T> T unwrap(Class<T> type) throws SQLException {
        if (isWrapperFor(type)) return type.cast(this);
        throw new SQLException("Unsupported metadata DataSource wrapper");
    }
}
