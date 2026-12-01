package org.cubitus.server.security;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.xmla.XmlaHandler;
import org.olap4j.OlapConnection;
import org.cubitus.server.runtime.ManagedConnectionScope;

/** Installs catalog authorization before a delegate connection can leave this boundary. */
public final class SecuredConnectionFactory
    implements XmlaHandler.ConnectionFactory, ManagedConnectionScope {
    private final XmlaHandler.ConnectionFactory delegate;
    private final RoleResolver resolver;
    private final ManagedCatalogLookup managedCatalogs;
    public record ManagedCatalog(java.util.UUID databaseId, long securityVersion) {
        public ManagedCatalog { Objects.requireNonNull(databaseId); if (securityVersion < 0) throw new IllegalArgumentException("Invalid security generation"); }
    }
    /** Task 9 selects the runtime generation matching the current authoritative security version. */
    @FunctionalInterface public interface ManagedCatalogLookup {
        ManagedCatalog current(String dataSourceInfo, String catalog);
    }
    /** Task 9 adapts an existing XMLA/Mondrian session; false means its pinned runtime cannot be rebound safely. */
    public interface ManagedSession {
        CatalogRoleResolver.ResolvedAuthorization authorization();
        boolean rebind(CatalogRoleResolver.ResolvedAuthorization current);
        void invalidate();
    }
    /** Call before every authenticated request, including requests reusing a cached XMLA connection. */
    public static void refreshManagedSession(CatalogRoleResolver resolver, SecurityContext actor,
        long currentSecurityVersion, ManagedSession session) {
        Objects.requireNonNull(session);
        try {
            var previous = Objects.requireNonNull(session.authorization());
            if (actor == null || previous.roleNames().isEmpty()
                || !previous.identity().issuer().equals(actor.issuer()) || !previous.identity().subject().equals(actor.subject())
                || currentSecurityVersion < previous.securityVersion()) throw new AccessDeniedException("Catalog access denied");
            if (currentSecurityVersion == previous.securityVersion()) return;
            var current = resolver.resolve(actor, previous.databaseId(), currentSecurityVersion);
            if (!session.rebind(current)) throw new AccessDeniedException("Session security generation changed; reconnect required");
        } catch (RuntimeException | Error failure) {
            try { session.invalidate(); } catch (RuntimeException | Error invalidationFailure) {
                if (invalidationFailure != failure) failure.addSuppressed(invalidationFailure);
            }
            throw failure;
        }
    }

    public SecuredConnectionFactory(XmlaHandler.ConnectionFactory delegate, RoleResolver resolver) {
        this.delegate = Objects.requireNonNull(delegate);
        this.resolver = Objects.requireNonNull(resolver);
        managedCatalogs = null;
    }
    public SecuredConnectionFactory(XmlaHandler.ConnectionFactory delegate, CatalogRoleResolver resolver,
        ManagedCatalogLookup managedCatalogs) {
        this.delegate = Objects.requireNonNull(delegate); this.resolver = Objects.requireNonNull(resolver);
        this.managedCatalogs = Objects.requireNonNull(managedCatalogs);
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

        List<String> managedNames = null;
        if (managedCatalogs != null) {
            var current = managedCatalogs.current(catalog, schema);
            if (current == null) throw new AccessDeniedException("Catalog access denied");
            managedNames = ((CatalogRoleResolver) resolver).resolve(context, current.databaseId(), current.securityVersion()).roleNames();
        }
        OlapConnection intermediate = delegate.getConnection(catalog, schema, null, copied);
        try {
            MondrianOlap4jConnection connection = intermediate instanceof MondrianOlap4jConnection mondrian
                ? mondrian : intermediate.unwrap(MondrianOlap4jConnection.class);
            List<String> names = managedNames != null ? managedNames : resolver.resolve(context,
                connection.getMondrianConnection().getSchema().getXMLSchema());
            if (names == null || names.isEmpty()) {
                throw new AccessDeniedException("Catalog access denied");
            }
            if (managedNames != null) DeferredMemberGrants.apply(connection, names);
            else connection.setRoleNames(names);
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

    @Override public Scope openConnectionScope() {
        return delegate instanceof ManagedConnectionScope scoped
            ? scoped.openConnectionScope() : () -> { };
    }
}
