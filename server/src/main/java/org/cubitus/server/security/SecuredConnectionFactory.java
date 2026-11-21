package org.cubitus.server.security;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.xmla.XmlaHandler;
import org.olap4j.OlapConnection;

/** Installs catalog authorization before a delegate connection can leave this boundary. */
public final class SecuredConnectionFactory implements XmlaHandler.ConnectionFactory {
    private final XmlaHandler.ConnectionFactory delegate;
    private final RoleResolver resolver;

    public SecuredConnectionFactory(XmlaHandler.ConnectionFactory delegate, RoleResolver resolver) {
        this.delegate = Objects.requireNonNull(delegate);
        this.resolver = Objects.requireNonNull(resolver);
    }

    @Override public OlapConnection getConnection(
        String catalog, String schema, String roleName, Properties properties) throws SQLException {
        SecurityContext context = RequestSecurityContext.require();
        Properties copied = new Properties();
        if (properties != null) {
            copied.putAll(properties);
            // Flatten defaults too: neither inspection nor the delegate should retain caller-owned defaults.
            for (String name : properties.stringPropertyNames()) {
                copied.setProperty(name, properties.getProperty(name));
            }
        }
        if (roleName != null) {
            throw new AccessDeniedException("Client role selection is not supported");
        }
        for (Object key : copied.keySet()) {
            if (key instanceof String name && (name.equalsIgnoreCase("JdbcUser")
                || name.equalsIgnoreCase("JdbcPassword") || name.equalsIgnoreCase("user")
                || name.equalsIgnoreCase("password"))) {
                throw new AccessDeniedException("Request JDBC credentials are not supported");
            }
        }

        OlapConnection intermediate = delegate.getConnection(catalog, schema, null, copied);
        try {
            MondrianOlap4jConnection connection = intermediate instanceof MondrianOlap4jConnection mondrian
                ? mondrian : intermediate.unwrap(MondrianOlap4jConnection.class);
            List<String> names = resolver.resolve(context,
                connection.getMondrianConnection().getSchema().getXMLSchema());
            if (names == null || names.isEmpty()) {
                throw new AccessDeniedException("Catalog access denied");
            }
            connection.setRoleNames(names);
            return intermediate;
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                intermediate.close();
            } catch (SQLException | RuntimeException | Error closeFailure) {
                if (closeFailure != failure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
    }

    @Override public Map<String, Object> getPreConfiguredDiscoverDatasourcesResponse() {
        return delegate.getPreConfiguredDiscoverDatasourcesResponse();
    }
}
