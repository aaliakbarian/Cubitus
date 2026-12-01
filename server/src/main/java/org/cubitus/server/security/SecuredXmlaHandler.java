package org.cubitus.server.security;

import java.sql.SQLException;
import java.util.Objects;
import java.util.Properties;
import mondrian.olap.MondrianException;
import mondrian.xmla.XmlaException;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import mondrian.xmla.XmlaResponse;
import org.olap4j.OlapConnection;
import org.cubitus.server.runtime.ManagedConnectionScope;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.xmla.ManagedDiscoveryRequest;
import org.cubitus.server.xmla.ManagedDiscoveryService;
import org.cubitus.server.xmla.ManagedDiscoveryXmlaWriter;
import org.cubitus.server.xmla.ManagedPublicRowsets;
import java.util.Optional;
import java.util.function.Function;
import static mondrian.xmla.XmlaConstants.*;

/** Applies connectionless policy before entering the inherited XMLA implementation. */
public final class SecuredXmlaHandler extends XmlaHandler {
    private final XmlaRequestAuthorization authorization;
    private final org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes;
    private final java.util.function.Consumer<XmlaRequest> managedSecurity;
    private final ConnectionFactory connections;
    private final ManagedDiscoveryService discovery;
    private final Function<String, Optional<ManagedModel>> publicModels;
    private final org.cubitus.server.runtime.ManagedSessionRegistry sessions;

    public SecuredXmlaHandler(ConnectionFactory factory) {
        this(factory, new org.cubitus.server.model.ManagedCubeAccessPolicy(java.util.List.of()));
    }

    public SecuredXmlaHandler(ConnectionFactory factory, org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes) {
        this(factory, managedCubes, request -> { });
    }

    /** Task 9 installs current-generation checks, including for requests whose inherited XMLA session reuses a connection. */
    public SecuredXmlaHandler(ConnectionFactory factory, org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes,
        java.util.function.Consumer<XmlaRequest> managedSecurity) {
        this(factory, managedCubes, managedSecurity, null, null);
    }
    public SecuredXmlaHandler(ConnectionFactory factory, org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes,
        java.util.function.Consumer<XmlaRequest> managedSecurity, ManagedDiscoveryService discovery) {
        this(factory, managedCubes, managedSecurity, discovery, null);
    }
    public SecuredXmlaHandler(ConnectionFactory factory, org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes,
        java.util.function.Consumer<XmlaRequest> managedSecurity, ManagedDiscoveryService discovery,
        Function<String, Optional<ManagedModel>> publicModels) {
        this(factory, managedCubes, managedSecurity, discovery, publicModels, null);
    }
    public SecuredXmlaHandler(ConnectionFactory factory, org.cubitus.server.model.ManagedCubeAccessPolicy managedCubes,
        java.util.function.Consumer<XmlaRequest> managedSecurity, ManagedDiscoveryService discovery,
        Function<String, Optional<ManagedModel>> publicModels, org.cubitus.server.runtime.ManagedSessionRegistry sessions) {
        super(factory);
        connections = Objects.requireNonNull(factory);
        authorization = new XmlaRequestAuthorization(factory);
        this.managedCubes = java.util.Objects.requireNonNull(managedCubes);
        this.managedSecurity = java.util.Objects.requireNonNull(managedSecurity);
        this.discovery = discovery;
        this.publicModels = publicModels;
        this.sessions = sessions;
    }

    @Override public void process(XmlaRequest request, XmlaResponse response) throws XmlaException {
        SecurityContext actor = RequestSecurityContext.require();
        try (org.cubitus.server.runtime.ManagedSessionRegistry.RequestScope sessionScope = sessions == null
                ? () -> { } : sessions.open(request.getSessionId(), actor)) {
        ManagedConnectionScope.Scope connectionScope = connections instanceof ManagedConnectionScope scoped
            ? scoped.openConnectionScope() : () -> { };
        try (connectionScope) {
            try {
                if (discovery != null && request.getMethod() == org.olap4j.metadata.XmlaConstants.Method.DISCOVER
                    && "DISCOVER_XML_METADATA".equals(request.getRequestType())) {
                    managedDiscovery(request, response);
                    return;
                }
                var requirement = authorization.classify(request);
                if (sessions == null || requirement.level() != XmlaRequestAuthorization.Level.PROVIDER_LEVEL)
                    managedSecurity.accept(request);
            if (request.getMethod() == org.olap4j.metadata.XmlaConstants.Method.EXECUTE
                && request instanceof mondrian.xmla.impl.DefaultXmlaRequest command
                && "STATEMENT".equalsIgnoreCase(command.getCommand())) {
                managedCubes.validateStatement(request.getProperties().get("Catalog"), request.getStatement());
            }
            if (requirement.level() == XmlaRequestAuthorization.Level.CATALOG_PREFLIGHT) {
                Properties properties = new Properties();
                if (request.getUsername() != null) {
                    properties.setProperty("user", request.getUsername());
                }
                if (request.getPassword() != null) {
                    properties.setProperty("password", request.getPassword());
                }
                // The inherited seam takes DataSourceInfo first and XMLA Catalog second.
                try (OlapConnection connection = getConnection(request.getProperties().get("DataSourceInfo"),
                    requirement.catalog(), request.getRoleName(), properties)) {
                    // Opening through the secured factory applies roles before returning.
                } catch (XmlaException e) {
                    throw e;
                } catch (SQLException | MondrianException e) {
                    throw new XmlaException(CLIENT_FAULT_FC, HSB_CONNECTION_DATA_SOURCE_CODE,
                        HSB_CONNECTION_DATA_SOURCE_FAULT_FS, e);
                }
            }
                boolean project = publicModels != null && request.getMethod() == org.olap4j.metadata.XmlaConstants.Method.DISCOVER
                    && java.util.Set.of("MDSCHEMA_CUBES", "MDSCHEMA_MEASURES", "MDSCHEMA_MEASUREGROUPS")
                        .contains(request.getRequestType());
                super.process(request, project ? new ManagedPublicRowsets(response, request, connectionScope::publicModel) : response);
            } catch (AccessDeniedException e) {
                throw new XmlaException(CLIENT_FAULT_FC, HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS, e);
            }
        }
        } catch (AccessDeniedException e) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS, e);
        } catch (org.cubitus.server.runtime.ManagedConnectionFactory.UnknownCatalogException unknown) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_CONNECTION_DATA_SOURCE_CODE,
                HSB_CONNECTION_DATA_SOURCE_FAULT_FS, new MondrianException("Unknown catalog"));
        }
    }

    private void managedDiscovery(XmlaRequest request, XmlaResponse response) {
        if (request.getRoleName() != null || request.getUsername() != null || request.getPassword() != null
            || request.getProperties().keySet().stream().anyMatch(key -> key.equalsIgnoreCase("JdbcUser")
                || key.equalsIgnoreCase("JdbcPassword") || key.equalsIgnoreCase("user") || key.equalsIgnoreCase("password")))
            throw new AccessDeniedException("Client credentials and role selection are not supported");
        String format = request.getProperties().getOrDefault("Format", "Tabular");
        if (!format.equals("Tabular")) throw new XmlaException(CLIENT_FAULT_FC, HSB_DISCOVER_FORMAT_CODE,
            HSB_DISCOVER_FORMAT_FAULT_FS, new IllegalArgumentException("Managed discovery requires Tabular format"));
        String content = request.getProperties().getOrDefault("Content", org.olap4j.metadata.XmlaConstants.Content.DEFAULT.name());
        try {
            if (!java.util.Set.of("Data", "Schema", "SchemaData", "None").contains(content))
                throw new org.cubitus.server.xmla.ManagedDiscoveryClientException();
            ManagedDiscoveryRequest parsed;
            try { parsed = ManagedDiscoveryRequest.from(request); }
            catch (IllegalArgumentException invalid) { throw new org.cubitus.server.xmla.ManagedDiscoveryClientException(); }
            String metadata = discovery.discover(RequestSecurityContext.require(), parsed, request.getProperties().get("Catalog"));
            new ManagedDiscoveryXmlaWriter().write(response, metadata, content);
        } catch (SecurityException denied) {
            if (denied instanceof AccessDeniedException access) throw access;
            throw new AccessDeniedException("Managed metadata discovery denied");
        } catch (org.cubitus.server.xmla.ManagedDiscoveryClientException invalid) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_BAD_RESTRICTIONS_CODE, HSB_BAD_RESTRICTIONS_FAULT_FS,
                new IllegalArgumentException("Invalid or unsupported managed discovery request"));
        } catch (XmlaException fault) {
            throw fault;
        } catch (RuntimeException failure) {
            throw new XmlaException(SERVER_FAULT_FC, HSB_PROCESS_CODE, HSB_PROCESS_FAULT_FS,
                new IllegalStateException("Managed discovery failed"));
        }
    }
}
