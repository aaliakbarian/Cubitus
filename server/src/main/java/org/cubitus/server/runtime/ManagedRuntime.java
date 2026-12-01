package org.cubitus.server.runtime;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.model.ManagedCubeAccessPolicy;
import org.cubitus.server.security.CatalogRoleResolver;
import org.cubitus.server.security.SecuredConnectionFactory;
import org.cubitus.server.security.SecurityContext;
import org.cubitus.server.xmla.ManagedDiscoveryService;
import org.cubitus.server.model.ManagedModel;
import java.util.function.Function;

/** Owns managed-mode startup, current-generation reload, and deterministic shutdown. */
public final class ManagedRuntime implements AutoCloseable {
    public interface Lifecycle extends AutoCloseable {
        void migrate();
        void bootstrap();
        List<UUID> databaseIds();
        long currentSecurityVersion(UUID databaseId);
        @Override void close();
    }

    private final Lifecycle lifecycle;
    private final ManagedSchemaRegistry registry;
    private final CatalogRoleResolver roles;
    private final XmlaHandler.ConnectionFactory connections;
    private final AsslCommandDispatcher commands;
    private final ManagedCubeAccessPolicy cubes;
    private final Consumer<XmlaRequest> requestSecurity;
    private final ManagedDiscoveryService discovery;
    private final Function<String, Optional<ManagedModel>> publicModels;
    private final ManagedSessionRegistry sessions;
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean();

    public ManagedRuntime(Lifecycle lifecycle, ManagedSchemaRegistry registry, CatalogRoleResolver roles,
        XmlaHandler.ConnectionFactory connections, AsslCommandDispatcher commands) {
        this(lifecycle, registry, roles, connections, commands,
            new ManagedCubeAccessPolicy(List.of()), request -> { });
    }

    public ManagedRuntime(Lifecycle lifecycle, ManagedSchemaRegistry registry, CatalogRoleResolver roles,
        XmlaHandler.ConnectionFactory connections, AsslCommandDispatcher commands,
        ManagedCubeAccessPolicy cubes, Consumer<XmlaRequest> requestSecurity) {
        this(lifecycle, registry, roles, connections, commands, cubes, requestSecurity, null, ignored -> Optional.empty());
    }
    public ManagedRuntime(Lifecycle lifecycle, ManagedSchemaRegistry registry, CatalogRoleResolver roles,
        XmlaHandler.ConnectionFactory connections, AsslCommandDispatcher commands,
        ManagedCubeAccessPolicy cubes, Consumer<XmlaRequest> requestSecurity,
        ManagedDiscoveryService discovery, Function<String, Optional<ManagedModel>> publicModels) {
        this(lifecycle, registry, roles, connections, commands, cubes, requestSecurity, discovery, publicModels,
            new ManagedSessionRegistry(registry, ignored -> Optional.empty(), lifecycle::currentSecurityVersion, roles));
    }
    public ManagedRuntime(Lifecycle lifecycle, ManagedSchemaRegistry registry, CatalogRoleResolver roles,
        XmlaHandler.ConnectionFactory connections, AsslCommandDispatcher commands,
        ManagedCubeAccessPolicy cubes, Consumer<XmlaRequest> requestSecurity,
        ManagedDiscoveryService discovery, Function<String, Optional<ManagedModel>> publicModels,
        ManagedSessionRegistry sessions) {
        this.lifecycle = Objects.requireNonNull(lifecycle); this.registry = Objects.requireNonNull(registry);
        this.roles = Objects.requireNonNull(roles); this.connections = Objects.requireNonNull(connections);
        this.commands = Objects.requireNonNull(commands); this.cubes = Objects.requireNonNull(cubes);
        this.requestSecurity = Objects.requireNonNull(requestSecurity);
        this.discovery = discovery; this.publicModels = Objects.requireNonNull(publicModels);
        this.sessions = Objects.requireNonNull(sessions);
    }

    public ManagedRuntime start() {
        ensureOpen();
        if (!started.compareAndSet(false, true)) return this;
        lifecycle.migrate();
        lifecycle.bootstrap();
        reloadCurrent();
        return this;
    }

    /** Rebuilds derivative generations from authoritative PostgreSQL; incomplete models remain valid metadata. */
    public void reloadCurrent() {
        ensureOpen();
        for (UUID databaseId : List.copyOf(lifecycle.databaseIds())) {
            try (ManagedSchemaRegistry.GenerationLease ignored = registry.acquireCurrent(databaseId)) {
                // Acquisition performs the authoritative compare/rebuild; the registry owns the cached generation.
            } catch (ManagedSchemaRegistry.NotQueryableException ignored) {
                // Incrementally authored Databases are valid but cannot yet accept OLAP connections.
            }
        }
    }

    public XmlaHandler.ConnectionFactory connectionFactory() { ensureOpen(); return connections; }
    public AsslCommandDispatcher commandDispatcher() { ensureOpen(); return commands; }
    public ManagedCubeAccessPolicy cubeAccessPolicy() { ensureOpen(); return cubes; }
    public void validateRequest(XmlaRequest request) { ensureOpen(); requestSecurity.accept(request); }
    public ManagedDiscoveryService discovery() { ensureOpen(); return discovery; }
    public Optional<ManagedModel> publicModel(String catalog) { ensureOpen(); return publicModels.apply(catalog); }
    public ManagedSessionRegistry sessions() { ensureOpen(); return sessions; }

    /** Bearer identity and current security_version are re-evaluated for every session request. */
    public void refreshManagedSession(SecurityContext actor, SecuredConnectionFactory.ManagedSession session) {
        Objects.requireNonNull(session);
        UUID databaseId = Objects.requireNonNull(session.authorization()).databaseId();
        SecuredConnectionFactory.refreshManagedSession(roles, actor,
            lifecycle.currentSecurityVersion(databaseId), session);
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        RuntimeException failure = null;
        try { sessions.close(); }
        catch (RuntimeException caught) { failure = caught; }
        try { registry.close(); }
        catch (RuntimeException caught) { if (failure == null) failure = caught; else failure.addSuppressed(caught); }
        try { lifecycle.close(); }
        catch (RuntimeException caught) {
            if (failure == null) failure = caught; else failure.addSuppressed(caught);
        }
        if (failure != null) throw failure;
    }

    private void ensureOpen() {
        if (closed.get()) throw new IllegalStateException("Managed runtime is closed");
    }
}
