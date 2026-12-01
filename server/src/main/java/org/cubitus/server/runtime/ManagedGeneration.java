package org.cubitus.server.runtime;

import java.util.*;
import java.util.concurrent.atomic.*;
import org.cubitus.server.model.CompiledModel;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.security.ManagedRole;

/** Immutable derivative runtime generation. PostgreSQL metadata remains authoritative. */
public final class ManagedGeneration {
    private final UUID id;
    private final ManagedModel model;
    private final List<ManagedRole> roles;
    private final CompiledModel compiledModel;
    private final Runnable retirement;
    private final AtomicInteger leases = new AtomicInteger();
    private final AtomicBoolean retirementRequested = new AtomicBoolean(), retired = new AtomicBoolean();

    public ManagedGeneration(UUID id, ManagedModel model, List<ManagedRole> roles,
        CompiledModel compiledModel, Runnable retirement) {
        this.id = Objects.requireNonNull(id); this.model = Objects.requireNonNull(model);
        this.roles = List.copyOf(roles); this.compiledModel = Objects.requireNonNull(compiledModel);
        this.retirement = Objects.requireNonNull(retirement);
        if (!compiledModel.queryable() || !id.equals(model.database().currentGenerationId())
            || !model.database().id().equals(compiledModel.databaseId())
            || model.database().modelVersion() != compiledModel.modelVersion()
            || !model.database().name().equals(compiledModel.catalogName())) {
            throw new IllegalArgumentException("Invalid managed generation");
        }
    }
    public UUID id() { return id; }
    public UUID databaseId() { return model.database().id(); }
    public String catalogName() { return model.database().name(); }
    public long modelVersion() { return model.database().modelVersion(); }
    public long securityVersion() { return model.database().securityVersion(); }
    public ManagedModel model() { return model; }
    public List<ManagedRole> roles() { return roles; }
    public CompiledModel compiledModel() { return compiledModel; }

    void retain() {
        if (retirementRequested.get()) throw new IllegalStateException("Managed generation is retired");
        leases.incrementAndGet();
        if (retirementRequested.get()) { release(); throw new IllegalStateException("Managed generation is retired"); }
    }
    void release() {
        int remaining = leases.decrementAndGet();
        if (remaining < 0) throw new IllegalStateException("Managed generation lease underflow");
        retireIfReady(remaining);
    }
    void requestRetirement() {
        retirementRequested.set(true); retireIfReady(leases.get());
    }
    private void retireIfReady(int remaining) {
        if (retirementRequested.get() && remaining == 0 && retired.compareAndSet(false, true)) retirement.run();
    }
}
