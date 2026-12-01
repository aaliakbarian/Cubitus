package org.cubitus.server.runtime;

import java.util.*;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.cubitus.server.security.*;

/** Server-owned session pins. A request borrows a pin without retaining a retired generation. */
public final class ManagedSessionRegistry implements AutoCloseable {
    private final ManagedSchemaRegistry registry;
    private final Function<String, Optional<UUID>> catalogs;
    private final ToLongFunction<UUID> versions;
    private final CatalogRoleResolver roles;
    private final Map<String, Session> sessions = new HashMap<>();
    private final ThreadLocal<Request> request = new ThreadLocal<>();
    private boolean closed;

    public ManagedSessionRegistry(ManagedSchemaRegistry registry, Function<String, Optional<UUID>> catalogs,
        ToLongFunction<UUID> versions, CatalogRoleResolver roles) {
        this.registry = Objects.requireNonNull(registry); this.catalogs = Objects.requireNonNull(catalogs);
        this.versions = Objects.requireNonNull(versions); this.roles = Objects.requireNonNull(roles);
    }
    public synchronized void begin(String id, SecurityContext actor) {
        ensureOpen(); Objects.requireNonNull(id); Objects.requireNonNull(actor);
        if (sessions.putIfAbsent(id, new Session(actor)) != null) throw new IllegalStateException("Duplicate XMLA session");
    }
    public synchronized boolean contains(String id) { return !closed && sessions.containsKey(id); }
    public synchronized void requireOwner(String id, SecurityContext actor) {
        ensureOpen(); Session session = sessions.get(id);
        if (session == null || !session.actor.equals(actor)) throw denied();
    }
    public synchronized void end(String id, SecurityContext actor) {
        requireOwner(id, actor); invalidate(id, sessions.get(id));
    }
    public RequestScope open(String id, SecurityContext actor) {
        Objects.requireNonNull(actor);
        synchronized (this) {
            ensureOpen();
            if (request.get() != null) throw new IllegalStateException("Nested managed request");
            Session session = id == null ? null : sessions.get(id);
            if (id != null && (session == null || !session.actor.equals(actor))) throw denied();
            Request value = new Request(id, actor, session); request.set(value);
            return () -> closeRequest(value);
        }
    }
    public synchronized ManagedGeneration select(String catalog) {
        ensureOpen(); Request value = Objects.requireNonNull(request.get(), "Managed request scope required");
        if (catalog == null || catalog.isBlank()) throw new ManagedConnectionFactory.UnknownCatalogException();
        if (value.generation != null) {
            if (!value.generation.catalogName().equals(catalog)) throw new ManagedConnectionFactory.UnknownCatalogException();
            return value.generation;
        }
        Session session = value.session;
        if (session != null && (session.closed || sessions.get(value.id) != session)) throw denied();
        UUID db = session == null ? null : session.pins.values().stream().map(pin -> pin.lease.generation())
            .filter(generation -> generation.catalogName().equals(catalog)).map(ManagedGeneration::databaseId)
            .findFirst().orElse(null);
        if (db == null) db = catalogs.apply(catalog).orElseThrow(ManagedConnectionFactory.UnknownCatalogException::new);
        Pin pin = session == null ? null : session.pins.get(db);
        ManagedSchemaRegistry.GenerationLease lease = null;
        try {
            if (pin == null) {
                lease = registry.acquireCurrent(db);
                if (!catalog.equals(lease.generation().catalogName())) throw new ManagedConnectionFactory.UnknownCatalogException();
                pin = new Pin(lease);
            }
            ManagedGeneration generation = pin.lease.generation();
            if (!catalog.equals(generation.catalogName())) throw new ManagedConnectionFactory.UnknownCatalogException();
            if (versions.applyAsLong(db) != generation.securityVersion()) throw denied();
            roles.resolve(value.actor, db, generation.securityVersion());
            if (session == null) value.ephemeral = pin.lease;
            else {
                if (lease != null) session.pins.put(db, pin);
                pin.users++; value.pin = pin;
            }
            value.generation = generation; lease = null;
            return generation;
        } catch (RuntimeException | Error failure) {
            if (lease != null) lease.close();
            if (session != null) invalidate(value.id, session);
            throw failure;
        }
    }
    public synchronized void opened() {
        Request value = Objects.requireNonNull(request.get(), "Managed request scope required");
        if (value.pin != null) value.pin.opened = true;
    }
    private synchronized void closeRequest(Request value) {
        if (request.get() != value) throw new IllegalStateException("Wrong managed request scope");
        request.remove();
        if (value.pin != null && !value.pin.opened && value.session != null) invalidate(value.id, value.session);
        if (value.ephemeral != null) value.ephemeral.close();
        if (value.pin != null && --value.pin.users == 0 && value.pin.closed) value.pin.lease.close();
    }
    private void invalidate(String id, Session session) {
        if (!sessions.remove(id, session)) return;
        session.closed = true;
        for (Pin pin : session.pins.values()) {
            pin.closed = true; if (pin.users == 0) pin.lease.close();
        }
    }
    @Override public synchronized void close() {
        if (closed) return; closed = true;
        for (var entry : new ArrayList<>(sessions.entrySet())) invalidate(entry.getKey(), entry.getValue());
    }
    private void ensureOpen() { if (closed) throw new IllegalStateException("Managed sessions are closed"); }
    private static AccessDeniedException denied() { return new AccessDeniedException("Session access denied"); }
    @FunctionalInterface public interface RequestScope extends AutoCloseable { @Override void close(); }
    private static final class Session {
        final SecurityContext actor; final Map<UUID, Pin> pins = new HashMap<>(); boolean closed;
        Session(SecurityContext actor) { this.actor = actor; }
    }
    private static final class Pin {
        final ManagedSchemaRegistry.GenerationLease lease; int users; boolean closed, opened;
        Pin(ManagedSchemaRegistry.GenerationLease lease) { this.lease = lease; }
    }
    private static final class Request {
        final String id; final SecurityContext actor; final Session session;
        ManagedGeneration generation; ManagedSchemaRegistry.GenerationLease ephemeral; Pin pin;
        Request(String id, SecurityContext actor, Session session) { this.id = id; this.actor = actor; this.session = session; }
    }
}
