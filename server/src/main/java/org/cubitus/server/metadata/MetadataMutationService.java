package org.cubitus.server.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.cubitus.server.ddl.AsslParseException;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;
import org.cubitus.server.runtime.ManagedGeneration;

/** The sole transaction/publication boundary for managed metadata DDL. */
public final class MetadataMutationService {
    public interface MutationRepository {
        Optional<MutationRequest.Aggregate> lockCurrent(Connection connection, UUID databaseId) throws SQLException;
        MutationRequest.Aggregate persist(Connection connection, Optional<MutationRequest.Aggregate> previous,
            MutationRequest.Aggregate candidate, long nextModelVersion, boolean securityChanged, UUID generationId,
            ModelValidator.ValidationResult validation) throws SQLException;
        void delete(Connection connection, MutationRequest.Aggregate previous) throws SQLException;
        void appendChange(Connection connection, MetadataChange change) throws SQLException;
        void recordGeneration(Connection connection, ManagedGeneration generation) throws SQLException;
    }
    @FunctionalInterface public interface Publisher { void publish(ManagedGeneration generation); }

    private final MetadataTransactionManager transactions;
    private final MutationRepository repository;
    private final ModelValidator validator;
    private final Publisher publisher;
    private final Supplier<UUID> ids;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, ReentrantLock> databaseLocks = new ConcurrentHashMap<>();

    public MetadataMutationService(MetadataTransactionManager transactions, MutationRepository repository,
        ModelValidator validator, Publisher publisher, Supplier<UUID> ids, Clock clock) {
        this.transactions = Objects.requireNonNull(transactions); this.repository = Objects.requireNonNull(repository);
        this.validator = Objects.requireNonNull(validator); this.publisher = Objects.requireNonNull(publisher);
        this.ids = Objects.requireNonNull(ids); this.clock = Objects.requireNonNull(clock);
    }

    public MutationResult execute(MutationRequest request) {
        Objects.requireNonNull(request);
        ReentrantLock lock = databaseLocks.computeIfAbsent(request.databaseId(), ignored -> new ReentrantLock());
        lock.lock();
        try {
            MutationResult committed = transactions.write(connection -> mutate(connection, request));
            committed.generation().ifPresent(publisher::publish);
            return committed;
        } finally { lock.unlock(); }
    }

    private MutationResult mutate(Connection connection, MutationRequest request) throws SQLException {
        Optional<MutationRequest.Aggregate> current = repository.lockCurrent(connection, request.databaseId());
        checkSemantics(request.semantics(), current.isPresent());
        long oldModel = current.map(value -> value.model().database().modelVersion()).orElse(0L);
        long oldSecurity = current.map(value -> value.model().database().securityVersion()).orElse(0L);
        if (oldModel != request.expectedModelVersion() || oldSecurity != request.expectedSecurityVersion()) {
            throw new MutationConflictException();
        }
        MutationRequest.Candidate candidate = Objects.requireNonNull(
            request.editor().edit(current, request.objectExpansion()));
        long nextModel = Math.addExact(oldModel, 1);
        UUID generationId = ids.get();
        MutationRequest.ObjectChange object = candidate.change();
        boolean securityChanged = object.kinds().contains(MetadataChangeKind.SECURITY);
        MutationRequest.Aggregate persisted = null;
        ModelValidator.ValidationResult validation = null;
        Optional<ManagedGeneration> generation = Optional.empty();
        long newSecurity = oldSecurity;
        boolean queryable = false;

        if (request.semantics() == MutationRequest.Semantics.DELETE) {
            if (candidate.aggregate().isPresent()) throw new IllegalArgumentException("Delete must not retain its target aggregate");
            repository.delete(connection, current.orElseThrow());
        } else {
            MutationRequest.Aggregate proposed = candidate.aggregate().orElseThrow(
                () -> new IllegalArgumentException("Create or Alter requires a candidate aggregate"));
            if (!request.databaseId().equals(proposed.model().database().id())) {
                throw new IllegalArgumentException("Candidate Database identity changed");
            }
            var database = proposed.model().database();
            var versionedDatabase = new ManagedDatabase(database.id(), database.asslId(), database.name(), nextModel,
                database.definitionVersion(), database.securityVersion(), false, null);
            var versionedModel = new org.cubitus.server.model.ManagedModel(versionedDatabase,
                proposed.model().sources(), proposed.model().dataSourceViews(), proposed.model().dimensions(), proposed.model().cubes());
            MutationRequest.Aggregate versioned = new MutationRequest.Aggregate(
                versionedModel, proposed.roles(), proposed.credentials());
            validation = validator.validate(versioned.model(), versioned.roles());
            persisted = repository.persist(connection, current, versioned, nextModel, securityChanged, generationId, validation);
            if (persisted.model().database().modelVersion() != nextModel) {
                throw new IllegalStateException("Repository returned a non-authoritative model version");
            }
            newSecurity = persisted.model().database().securityVersion();
            queryable = validation.queryable();
            if (queryable) {
                ManagedGeneration value = new ManagedGeneration(generationId, persisted.model(), persisted.roles(),
                    validation.compiledModel().orElseThrow(), () -> { });
                repository.recordGeneration(connection, value); generation = Optional.of(value);
            }
        }
        MetadataChange change = new MetadataChange(ids.get(), request.databaseId(), oldModel, nextModel,
            oldSecurity, newSecurity, object.objectId(), object.objectType(), object.oldDefinitionVersion(),
            object.newDefinitionVersion(), object.kinds(), object.references(), request.actor().issuer(),
            request.actor().subject(), request.correlationId(), clock.instant());
        repository.appendChange(connection, change);
        return new MutationResult(nextModel, newSecurity, queryable,
            generation.map(ManagedGeneration::id), change, generation);
    }

    private static void checkSemantics(MutationRequest.Semantics semantics, boolean exists) {
        if (semantics == MutationRequest.Semantics.CREATE && exists)
            throw fault(AsslParseException.Category.ALREADY_EXISTS, "Object already exists");
        if ((semantics == MutationRequest.Semantics.ALTER || semantics == MutationRequest.Semantics.DELETE) && !exists)
            throw fault(AsslParseException.Category.NOT_FOUND, "Object not found");
    }
    private static AsslParseException fault(AsslParseException.Category category, String message) {
        return new AsslParseException(category, message);
    }
    public static final class MutationConflictException extends IllegalStateException {
        public String getSQLState() { return "40001"; }
    }
}
