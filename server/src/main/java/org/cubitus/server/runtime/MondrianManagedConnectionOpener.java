package org.cubitus.server.runtime;

import java.sql.*;
import java.util.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.CompiledModel;
import org.olap4j.OlapConnection;

/** Opens a Mondrian connection from versioned in-memory CatalogContent and short-lived credentials. */
public final class MondrianManagedConnectionOpener implements ManagedConnectionFactory.ConnectionOpener {
    private final Driver driver;
    public MondrianManagedConnectionOpener(Driver driver) { this.driver = Objects.requireNonNull(driver); }

    @Override public OlapConnection open(CompiledModel model, ManagedDataSource source, char[] password,
        Properties properties) throws SQLException {
        if (model.catalogContent().isEmpty()) throw new ManagedConnectionFactory.NotExecutableException();
        Properties connectionProperties = new Properties();
        if (properties != null) connectionProperties.putAll(properties);
        for (Map.Entry<String, String> property : source.properties().entrySet()) {
            if (!property.getKey().equalsIgnoreCase("user") && !property.getKey().equalsIgnoreCase("password"))
                connectionProperties.setProperty(property.getKey(), property.getValue());
        }
        connectionProperties.setProperty("Jdbc", source.jdbcUrl());
        connectionProperties.setProperty("JdbcDrivers", source.driverClass());
        String user = source.properties().getOrDefault("user", source.properties().get("JdbcUser"));
        if (user != null && !user.isBlank()) connectionProperties.setProperty("JdbcUser", user);
        connectionProperties.setProperty("JdbcPassword", new String(password));
        connectionProperties.setProperty("CatalogContent", model.catalogContent().orElseThrow());
        // Member keys may reappear with a changed nameColumn; do not reuse a previous request's native member dictionary.
        if (org.cubitus.server.security.DeferredMemberGrants.requiresFreshSchema(model.catalogContent().orElseThrow())) {
            connectionProperties.keySet().removeIf(key -> key instanceof String name && name.equalsIgnoreCase("UseSchemaPool"));
            connectionProperties.setProperty("UseSchemaPool", "false");
        }
        connectionProperties.setProperty("CubitusModelVersion", Long.toString(model.modelVersion()));
        Connection connection = null;
        try {
            connection = driver.connect("jdbc:mondrian:", connectionProperties);
            if (connection == null) throw new SQLException("Mondrian driver rejected its managed URL");
            return connection.unwrap(MondrianOlap4jConnection.class);
        } catch (SQLException | RuntimeException failure) {
            if (connection != null) try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        } finally {
            connectionProperties.remove("JdbcPassword");
            connectionProperties.remove("password");
        }
    }
}
