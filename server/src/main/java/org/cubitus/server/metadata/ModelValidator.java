package org.cubitus.server.metadata;

import java.util.*;
import org.cubitus.server.model.CompiledModel;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.security.ManagedRole;

/** Validates one immutable managed model and, only when complete, its runtime projection. */
public final class ModelValidator {
    @FunctionalInterface public interface Compiler {
        CompiledModel compile(ManagedModel model, long modelVersion, List<ManagedRole> roles);
    }
    private final Compiler compiler;

    public ModelValidator(java.util.function.BiFunction<ManagedModel, Long, CompiledModel> compiler) {
        this((model, version, roles) -> compiler.apply(model, version));
    }
    public ModelValidator(Compiler compiler) { this.compiler = Objects.requireNonNull(compiler); }

    public ValidationResult validate(ManagedModel model) { return validate(model, List.of()); }
    public ValidationResult validate(ManagedModel model, List<ManagedRole> roles) {
        Objects.requireNonNull(model); roles = List.copyOf(roles);
        long version = model.database().modelVersion();
        CompiledModel compiled = Objects.requireNonNull(compiler.compile(model, version, roles));
        if (!compiled.databaseId().equals(model.database().id())
            || !compiled.catalogName().equals(model.database().name())
            || compiled.modelVersion() != version) {
            throw new IllegalArgumentException("Compiled model identity does not match the managed candidate");
        }
        return new ValidationResult(model, compiled.queryable(),
            compiled.queryable() ? Optional.of(compiled) : Optional.empty());
    }

    public record ValidationResult(ManagedModel model, boolean queryable,
        Optional<CompiledModel> compiledModel) {
        public ValidationResult {
            Objects.requireNonNull(model); Objects.requireNonNull(compiledModel);
            if (queryable != compiledModel.isPresent()) throw new IllegalArgumentException("Invalid validation result");
        }
    }
}
