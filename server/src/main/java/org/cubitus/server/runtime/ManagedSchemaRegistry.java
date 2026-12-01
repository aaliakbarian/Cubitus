package org.cubitus.server.runtime;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Version-sensitive cache of derivative runtime generations backed by authoritative metadata. */
public final class ManagedSchemaRegistry implements AutoCloseable {
    public interface Authority {
        Optional<CurrentState> current(UUID databaseId);
        ManagedGeneration rebuild(CurrentState expected);
    }

    public record CurrentState(UUID generationId, UUID databaseId, String catalogName,
        long modelVersion, long securityVersion, boolean queryable) {
        public CurrentState {
            Objects.requireNonNull(databaseId);
            if (catalogName == null || catalogName.isBlank() || modelVersion < 0 || securityVersion < 0
                || queryable != (generationId != null)) {
                throw new IllegalArgumentException("Invalid authoritative generation state");
            }
        }
    }

    private final Authority authority;
    private final ConcurrentHashMap<UUID, ManagedGeneration> current = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> locks = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();

    public ManagedSchemaRegistry(Authority authority) {
        this.authority = Objects.requireNonNull(authority);
    }

    /** Consults PostgreSQL authority on every acquisition; a stale cached generation is never leased. */
    public GenerationLease acquireCurrent(UUID databaseId) {
        Objects.requireNonNull(databaseId);
        lifecycle.readLock().lock();
        try {
            synchronized (lock(databaseId)) {
                ensureOpen();
                CurrentState expected = authority.current(databaseId).orElse(null);
                ManagedGeneration cached = current.get(databaseId);
                if (expected == null) {
                    discard(databaseId, cached);
                    throw new UnknownDatabaseException();
                }
                if (!databaseId.equals(expected.databaseId())) {
                    discard(databaseId, cached);
                    throw new IllegalStateException("Authority returned the wrong managed Database");
                }
                rejectRegression(databaseId, cached, expected);
                if (!expected.queryable()) {
                    discard(databaseId, cached);
                    throw new NotQueryableException();
                }
                if (!matches(cached, expected)) {
                    discard(databaseId, cached);
                    ManagedGeneration rebuilt = Objects.requireNonNull(authority.rebuild(expected));
                    if (!matches(rebuilt, expected)) {
                        rebuilt.requestRetirement();
                        throw new IllegalStateException("Rebuilt generation does not match authoritative metadata");
                    }
                    current.put(databaseId, rebuilt);
                    cached = rebuilt;
                }
                cached.retain();
                return new GenerationLease(cached);
            }
        } finally { lifecycle.readLock().unlock(); }
    }

    /** Installs a committed generation without allowing late publication to regress the current cache. */
    public void publish(ManagedGeneration generation) {
        Objects.requireNonNull(generation);
        UUID databaseId = generation.databaseId();
        lifecycle.readLock().lock();
        try {
            synchronized (lock(databaseId)) {
                ensureOpen();
                ManagedGeneration cached = current.get(databaseId);
                if (cached == generation) return;
                int order = compare(generation, cached);
                if (cached != null && order <= 0) {
                    generation.requestRetirement();
                    return;
                }
                current.put(databaseId, generation);
                if (cached != null) cached.requestRetirement();
            }
        } finally { lifecycle.readLock().unlock(); }
    }

    public Optional<ManagedGeneration> current(UUID databaseId) {
        Objects.requireNonNull(databaseId);
        return closed.get() ? Optional.empty() : Optional.ofNullable(current.get(databaseId));
    }

    @Override public void close() {
        lifecycle.writeLock().lock();
        try {
            if (!closed.compareAndSet(false, true)) return;
            for (ManagedGeneration generation : current.values()) generation.requestRetirement();
            current.clear();
            locks.clear();
        } finally { lifecycle.writeLock().unlock(); }
    }

    private Object lock(UUID databaseId) { return locks.computeIfAbsent(databaseId, ignored -> new Object()); }
    private void ensureOpen() { if (closed.get()) throw new IllegalStateException("Managed schema registry is closed"); }
    private void discard(UUID databaseId, ManagedGeneration expected) {
        if (expected != null && current.remove(databaseId, expected)) expected.requestRetirement();
    }
    private static boolean matches(ManagedGeneration generation, CurrentState state) {
        return generation != null && state.generationId().equals(generation.id())
            && state.databaseId().equals(generation.databaseId())
            && state.catalogName().equals(generation.catalogName())
            && state.modelVersion() == generation.modelVersion()
            && state.securityVersion() == generation.securityVersion();
    }
    private static int compare(ManagedGeneration candidate, ManagedGeneration cached) {
        if (cached == null) return 1;
        int model = Long.compare(candidate.modelVersion(), cached.modelVersion());
        return model != 0 ? model : Long.compare(candidate.securityVersion(), cached.securityVersion());
    }
    private void rejectRegression(UUID databaseId, ManagedGeneration cached, CurrentState expected) {
        if (cached == null) return;
        boolean lower = expected.modelVersion() < cached.modelVersion()
            || (expected.modelVersion() == cached.modelVersion()
                && expected.securityVersion() < cached.securityVersion());
        boolean contradictory = expected.modelVersion() == cached.modelVersion()
            && expected.securityVersion() == cached.securityVersion()
            && (!Objects.equals(expected.generationId(), cached.id())
                || expected.queryable() != cached.compiledModel().queryable()
                || !expected.catalogName().equals(cached.catalogName()));
        if (lower || contradictory) {
            discard(databaseId, cached);
            throw new AuthorityRegressionException();
        }
    }

    public static final class GenerationLease implements AutoCloseable {
        private final ManagedGeneration generation;
        private final AtomicBoolean closed = new AtomicBoolean();
        private GenerationLease(ManagedGeneration generation) { this.generation = generation; }
        public ManagedGeneration generation() { return generation; }
        @Override public void close() { if (closed.compareAndSet(false, true)) generation.release(); }
    }
    public static final class UnknownDatabaseException extends IllegalStateException { }
    public static final class NotQueryableException extends IllegalStateException { }
    public static final class AuthorityRegressionException extends IllegalStateException { }
}
