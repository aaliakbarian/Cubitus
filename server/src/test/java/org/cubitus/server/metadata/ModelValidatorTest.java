package org.cubitus.server.metadata;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.cubitus.server.model.CompiledModel;
import org.cubitus.server.model.ManagedModel;
import org.junit.Test;
import static org.junit.Assert.*;

public class ModelValidatorTest {
    static final UUID DB = new UUID(0, 9001);

    @Test public void incrementalAndQueryableModelsAreClassifiedFromValidatedCompilation() {
        AtomicInteger calls = new AtomicInteger();
        ManagedModel incremental = model(4, 2, 1, "Catalog");
        ModelValidator incomplete = new ModelValidator((candidate, version) -> {
            calls.incrementAndGet();
            return compiled(candidate, version, Optional.empty());
        });
        ModelValidator.ValidationResult first = incomplete.validate(incremental);
        assertSame(incremental, first.model());
        assertFalse(first.queryable());
        assertEquals(1, calls.get());

        ManagedModel complete = model(8, 3, 2, "Sales");
        ModelValidator.ValidationResult second = new ModelValidator((candidate, version) ->
            compiled(candidate, version, Optional.of("<Schema name='Sales'/>"))).validate(complete);
        assertTrue(second.queryable());
        assertEquals(DB, second.compiledModel().orElseThrow().databaseId());
        assertEquals("Sales", second.compiledModel().orElseThrow().catalogName());
        assertEquals(8, second.compiledModel().orElseThrow().modelVersion());
    }

    @Test public void mismatchedCompilationAndCompilerFailureNeverProduceAResult() {
        ManagedModel model = model(8, 3, 2, "Sales");
        for (CompiledModel invalid : List.of(
            new CompiledModel(new UUID(0, 9999), "Sales", 8, Optional.empty(), Set.of(), Set.of(), Optional.empty()),
            new CompiledModel(DB, "Other", 8, Optional.empty(), Set.of(), Set.of(), Optional.empty()),
            new CompiledModel(DB, "Sales", 7, Optional.empty(), Set.of(), Set.of(), Optional.empty()))) {
            assertThrows(IllegalArgumentException.class,
                () -> new ModelValidator((candidate, version) -> invalid).validate(model));
        }
        IllegalArgumentException failure = new IllegalArgumentException("unsupported mapping");
        assertSame(failure, assertThrows(IllegalArgumentException.class,
            () -> new ModelValidator((candidate, version) -> { throw failure; }).validate(model)));
    }

    static ManagedModel model(long modelVersion, long definitionVersion, long securityVersion, String name) {
        return model(DB, modelVersion, definitionVersion, securityVersion, name);
    }

    static ManagedModel model(UUID id, long modelVersion, long definitionVersion, long securityVersion, String name) {
        return new ManagedModel(new ManagedDatabase(id, id.equals(DB) ? "Database" : "OtherDatabase", name,
            modelVersion, definitionVersion, securityVersion, false, null),
            List.of(), List.of(), List.of(), List.of());
    }

    static CompiledModel compiled(ManagedModel model, long version, Optional<String> content) {
        return new CompiledModel(model.database().id(), model.database().name(), version, content,
            content.isPresent() ? Set.of("Sales") : Set.of(), Set.of(), Optional.empty());
    }
}
