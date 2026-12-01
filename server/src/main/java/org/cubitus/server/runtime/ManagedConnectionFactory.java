package org.cubitus.server.runtime;

import java.sql.SQLException;
import java.util.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.xmla.XmlaHandler;
import org.cubitus.server.metadata.crypto.CredentialCipher;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;
import org.cubitus.server.metadata.source.DataSourceCredential;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.CompiledModel;
import org.olap4j.OlapConnection;

/** Opens only the current public managed catalog and holds its generation lease until close. */
public final class ManagedConnectionFactory
    implements XmlaHandler.ConnectionFactory, ManagedConnectionScope {
    @FunctionalInterface public interface CatalogResolver {
        Optional<UUID> resolve(String dataSourceInfo, String catalogName);
    }
    @FunctionalInterface public interface CredentialLoader {
        DataSourceCredential load(UUID databaseId, UUID dataSourceId);
    }
    @FunctionalInterface public interface ConnectionOpener {
        OlapConnection open(CompiledModel model, ManagedDataSource source, char[] password,
            Properties properties) throws SQLException;
    }

    private final ManagedSchemaRegistry registry;
    private final CatalogResolver catalogs;
    private final CredentialLoader credentials;
    private final CredentialCipher cipher;
    private final ConnectionOpener opener;
    private final ManagedSessionRegistry sessions;
    private final ThreadLocal<RequestConnections> requestConnections = new ThreadLocal<>();

    public ManagedConnectionFactory(ManagedSchemaRegistry registry, CatalogResolver catalogs,
        CredentialLoader credentials, CredentialCipher cipher, ConnectionOpener opener) {
        this(registry, catalogs, credentials, cipher, opener, null);
    }
    public ManagedConnectionFactory(ManagedSchemaRegistry registry, CatalogResolver catalogs,
        CredentialLoader credentials, CredentialCipher cipher, ConnectionOpener opener, ManagedSessionRegistry sessions) {
        this.registry = Objects.requireNonNull(registry); this.catalogs = Objects.requireNonNull(catalogs);
        this.credentials = Objects.requireNonNull(credentials); this.cipher = Objects.requireNonNull(cipher);
        this.opener = Objects.requireNonNull(opener);
        this.sessions = sessions;
    }

    @Override public OlapConnection getConnection(String dataSourceInfo, String catalogName,
        String roleName, Properties properties) throws SQLException {
        RequestConnections request = requestConnections.get();
        if (request == null) throw new IllegalStateException("Managed connection requested outside XMLA request scope");
        if (roleName != null) throw new UnknownCatalogException();
        UUID databaseId = sessions == null
            ? catalogs.resolve(dataSourceInfo, catalogName).orElseThrow(UnknownCatalogException::new)
            : sessions.select(catalogName).databaseId();
        ManagedSchemaRegistry.GenerationLease lease = sessions == null ? registry.acquireCurrent(databaseId) : null;
        boolean transferred = false;
        try {
            ManagedGeneration generation = lease == null ? sessions.select(catalogName) : lease.generation();
            CompiledModel compiled = generation.compiledModel();
            if (!catalogName.equals(generation.catalogName())
                || compiled.backingCubeNames().contains(catalogName)) {
                throw new UnknownCatalogException();
            }
            List<ManagedDataSource> executable = generation.model().sources().stream()
                .filter(ManagedDataSource::executable).toList();
            ManagedDataSource source = compiled.runtimeSource().orElseThrow(NotExecutableException::new);
            if (executable.size() != 1 || !source.equals(executable.get(0))
                || !databaseId.equals(source.databaseId())) {
                throw new NotExecutableException();
            }
            DataSourceCredential credential = Objects.requireNonNull(credentials.load(databaseId, source.id()));
            if (!databaseId.equals(credential.databaseId()) || !source.id().equals(credential.dataSourceId())) {
                throw new IllegalStateException("Credential identity does not match the executable DataSource");
            }
            CredentialIdentity identity = new CredentialIdentity(databaseId, source.id(),
                credential.credentialType(), credential.encrypted().formatVersion());
            char[] plaintext = cipher.decrypt(credential.encrypted(), identity);
            if (plaintext == null) throw new IllegalStateException("Credential decryption returned no plaintext");
            try {
                Properties copied = new Properties();
                if (properties != null) {
                    copied.putAll(properties);
                    for (String name : properties.stringPropertyNames()) copied.setProperty(name, properties.getProperty(name));
                }
                OlapConnection opened = Objects.requireNonNull(opener.open(compiled, source, plaintext, copied));
                if (!(opened instanceof MondrianOlap4jConnection connection)) {
                    IllegalStateException incompatible = new IllegalStateException(
                        "Managed Mondrian opener returned an incompatible connection");
                    try { opened.close(); }
                    catch (SQLException | RuntimeException close) { incompatible.addSuppressed(close); }
                    throw incompatible;
                }
                request.add(connection, generation, lease);
                if (sessions != null) sessions.opened();
                transferred = true;
                return connection;
            } finally {
                Arrays.fill(plaintext, '\0');
            }
        } finally {
            if (!transferred && lease != null) lease.close();
        }
    }

    @Override public Map<String, Object> getPreConfiguredDiscoverDatasourcesResponse() { return null; }

    @Override public Scope openConnectionScope() {
        if (requestConnections.get() != null) {
            throw new IllegalStateException("Managed connection scopes cannot be nested");
        }
        RequestConnections request = new RequestConnections(Thread.currentThread());
        requestConnections.set(request);
        return new Scope() {
            @Override public Optional<org.cubitus.server.model.ManagedModel> publicModel(String catalog) {
                if (request.owner != Thread.currentThread() || requestConnections.get() != request)
                    throw new IllegalStateException("Managed connection scope accessed by the wrong request");
                return request.publicModel(catalog);
            }
            @Override public void close() {
                if (request.owner != Thread.currentThread() || requestConnections.get() != request) {
                    throw new IllegalStateException("Managed connection scope closed by the wrong request");
                }
                requestConnections.remove();
                request.close();
            }
        };
    }

    private static final class RequestConnections {
        private final Thread owner;
        private final List<OpenedConnection> opened = new ArrayList<>();
        private boolean closed;
        private RequestConnections(Thread owner) { this.owner = owner; }
        private void add(MondrianOlap4jConnection connection, ManagedGeneration generation,
            ManagedSchemaRegistry.GenerationLease lease) {
            if (closed) throw new IllegalStateException("Managed connection scope is closed");
            opened.add(new OpenedConnection(connection, generation, lease));
        }
        private Optional<org.cubitus.server.model.ManagedModel> publicModel(String catalog) {
            // XMLA's three projected rowsets each open one connection. If that invariant ever
            // changes, fail closed on mixed generations instead of projecting with the wrong one.
            ManagedGeneration selected = null;
            for (OpenedConnection value : opened) {
                ManagedGeneration generation = value.generation;
                if (!generation.catalogName().equals(catalog)) continue;
                if (selected != null && selected != generation) return Optional.empty();
                selected = generation;
            }
            return selected == null ? Optional.empty() : Optional.of(selected.model());
        }
        private void close() {
            if (closed) return;
            closed = true;
            RuntimeException failure = null;
            for (int index = opened.size() - 1; index >= 0; index--) {
                OpenedConnection value = opened.get(index);
                try { value.connection.close(); }
                catch (SQLException | RuntimeException close) {
                    RuntimeException wrapped = new IllegalStateException("Unable to close managed Mondrian connection", close);
                    if (failure == null) failure = wrapped; else failure.addSuppressed(wrapped);
                } finally {
                    try { if (value.lease != null) value.lease.close(); }
                    catch (RuntimeException close) {
                        if (failure == null) failure = close; else failure.addSuppressed(close);
                    }
                }
            }
            if (failure != null) throw failure;
        }
    }
    private record OpenedConnection(MondrianOlap4jConnection connection, ManagedGeneration generation,
        ManagedSchemaRegistry.GenerationLease lease) { }

    public static final class UnknownCatalogException extends IllegalArgumentException { }
    public static final class NotExecutableException extends IllegalStateException { }
}
