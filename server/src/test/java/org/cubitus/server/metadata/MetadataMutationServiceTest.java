package org.cubitus.server.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.cubitus.server.ddl.AsslCommand;
import org.cubitus.server.ddl.AsslParseException;
import org.cubitus.server.metadata.MetadataMutationService.MutationRepository;
import org.cubitus.server.metadata.jdbc.MetadataTransactionManager;
import org.cubitus.server.model.ManagedModel;
import org.cubitus.server.model.security.ManagedRole;
import org.cubitus.server.runtime.ManagedGeneration;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetadataMutationServiceTest {
    private static final UUID DB = new UUID(0, 9101), OTHER_DB = new UUID(0, 9102);
    private static final UUID OBJECT = new UUID(0, 9103), TARGET = new UUID(0, 9104);
    private static final SecurityContext ACTOR = new SecurityContext("https://issuer.example", "subject-a");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T08:00:00Z"), ZoneOffset.UTC);

    @Test public void incrementalAndFullSubtreeCreateCommitOneVersionAndStructuredChange() {
        for (boolean queryable : List.of(false, true)) {
            FakeRepository repository = new FakeRepository();
            Fixture fixture = new Fixture(repository, queryable);
            MutationResult result = fixture.service.execute(request(DB, 0, 0, MutationRequest.Semantics.CREATE,
                Optional.empty(), fixed(aggregate(model(DB, 0, 0, "Catalog"), List.of()), false)));

            assertEquals(1, result.modelVersion());
            assertEquals(0, result.securityVersion());
            assertEquals(queryable, result.queryable());
            assertEquals(queryable, result.generationId().isPresent());
            assertEquals(Set.of(MetadataChangeKind.STRUCTURAL), result.change().kinds());
            assertEquals(List.of(new MetadataReference(OBJECT, "Cube", TARGET, "DataSourceView")),
                result.change().references());
            assertEquals(ACTOR.issuer(), result.change().actorIssuer());
            assertEquals(ACTOR.subject(), result.change().actorSubject());
            assertEquals(1, repository.persistCalls.get());
            assertEquals(1, repository.changeCalls.get());
            assertEquals(queryable ? 1 : 0, repository.generationCalls.get());
        }
    }

    @Test public void commandSemanticsUseTheLockedSnapshotAndPreserveExpansion() {
        FakeRepository repository = new FakeRepository();
        repository.put(aggregate(model(DB, 3, 0, "Catalog"), List.of()));
        Fixture fixture = new Fixture(repository, false);
        assertCategory(AsslParseException.Category.ALREADY_EXISTS, () -> fixture.service.execute(request(DB, 3, 0,
            MutationRequest.Semantics.CREATE, Optional.empty(), unchanged())));
        assertCategory(AsslParseException.Category.NOT_FOUND, () -> fixture.service.execute(request(OTHER_DB, 0, 0,
            MutationRequest.Semantics.ALTER, Optional.of(AsslCommand.ObjectExpansion.ExpandFull), unchanged())));
        assertCategory(AsslParseException.Category.NOT_FOUND, () -> fixture.service.execute(request(OTHER_DB, 0, 0,
            MutationRequest.Semantics.DELETE, Optional.empty(), unchanged())));

        List<Optional<AsslCommand.ObjectExpansion>> observed = new ArrayList<>();
        MutationRequest.CandidateEditor editor = (current, expansion) -> {
            observed.add(expansion);
            return renamedCandidate(current.orElseThrow(), expansion.orElseThrow().name());
        };
        assertEquals(4, fixture.service.execute(request(DB, 3, 0, MutationRequest.Semantics.CREATE_OR_REPLACE,
            Optional.of(AsslCommand.ObjectExpansion.ObjectProperties), editor)).modelVersion());
        assertEquals(1, fixture.service.execute(request(OTHER_DB, 0, 0, MutationRequest.Semantics.ALTER_OR_CREATE,
            Optional.of(AsslCommand.ObjectExpansion.ExpandFull),
            fixed(aggregate(model(OTHER_DB, 0, 0, "Other"), List.of()), false))).modelVersion());
        assertEquals(List.of(Optional.of(AsslCommand.ObjectExpansion.ObjectProperties)), observed);
    }

    @Test public void staleValidationCompilerAndPersistenceFailuresLeaveNoPartialState() {
        FakeRepository repository = new FakeRepository();
        repository.put(aggregate(model(DB, 5, 2, "Catalog"), List.of()));
        Fixture fixture = new Fixture(repository, true);
        assertEquals("40001", assertThrows(MetadataMutationService.MutationConflictException.class,
            () -> fixture.service.execute(request(DB, 4, 2, MutationRequest.Semantics.ALTER,
                Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Stale")))).getSQLState());
        assertUnchanged(repository, 5, "Catalog");

        IllegalArgumentException compilerFailure = new IllegalArgumentException("compile failed");
        fixture.validatorFailure = compilerFailure;
        assertSame(compilerFailure, assertThrows(IllegalArgumentException.class,
            () -> fixture.service.execute(request(DB, 5, 2, MutationRequest.Semantics.ALTER,
                Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Rejected")))));
        assertUnchanged(repository, 5, "Catalog");
        assertEquals(0, repository.persistCalls.get());

        fixture.validatorFailure = null;
        repository.failAfterPersist = true;
        assertThrows(IllegalStateException.class, () -> fixture.service.execute(request(DB, 5, 2,
            MutationRequest.Semantics.ALTER, Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Rejected"))));
        assertUnchanged(repository, 5, "Catalog");
        assertTrue(repository.changes.isEmpty());
        assertTrue(repository.generations.isEmpty());
    }

    @Test public void referencedDataSourceDeleteRollsBackWithoutVersionAuditOrPublication() {
        var source = new org.cubitus.server.metadata.source.ManagedDataSource(OBJECT, DB, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/db", "org.postgresql.Driver", Map.of(), 0, true);
        var view = new org.cubitus.server.model.relational.ManagedDataSourceView(TARGET, DB, "Dsv", "Dsv",
            OBJECT, 0, List.of(), List.of(), List.of(), List.of());
        ManagedModel base = model(DB, 5, 2, "Catalog");
        var before = aggregate(new ManagedModel(base.database(), List.of(source), List.of(view), List.of(), List.of()), List.of());
        FakeRepository repository = new FakeRepository(); repository.put(before);
        Fixture fixture = new Fixture(repository, false);
        var target = new org.cubitus.server.ddl.AsslObjectPath(List.of(
            new org.cubitus.server.ddl.AsslObjectPath.Segment(org.cubitus.server.ddl.AsslObjectType.DATABASE, "Database"),
            new org.cubitus.server.ddl.AsslObjectPath.Segment(org.cubitus.server.ddl.AsslObjectType.DATA_SOURCE, "Warehouse")));
        var command = new AsslCommand.Delete(org.cubitus.server.ddl.AsslCommandParser.ENGINE_NAMESPACE, target);
        var cipher = new org.cubitus.server.metadata.crypto.CredentialCipher() {
            public org.cubitus.server.metadata.crypto.EncryptedCredential encrypt(char[] text,
                org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity identity) { throw new AssertionError("unexpected encryption"); }
            public char[] decrypt(org.cubitus.server.metadata.crypto.EncryptedCredential value,
                org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity identity) { throw new AssertionError("unexpected decryption"); }
        };
        MutationRequest.CandidateEditor editor = (current, expansion) -> {
            var transaction = new ManagedAsslAggregateTransaction(command, current, cipher, () -> UUID.randomUUID());
            transaction.mutate(command, org.cubitus.server.ddl.AsslCommandDispatcher.Action.DELETED);
            return transaction.candidate();
        };
        assertCategory(AsslParseException.Category.DEPENDENCY, () -> fixture.service.execute(request(
            DB, 5, 2, MutationRequest.Semantics.ALTER, Optional.empty(), editor)));
        assertEquals(before, repository.state.get(DB));
        assertEquals(5, repository.state.get(DB).model().database().modelVersion());
        assertEquals(2, repository.state.get(DB).model().database().securityVersion());
        assertEquals(0, repository.persistCalls.get());
        assertTrue(repository.changes.isEmpty());
        assertTrue(repository.generations.isEmpty());
        assertTrue(fixture.events.isEmpty());
    }

    @Test public void securityMutationConsumesTask8AuthoritativeVersionWithoutDoubleIncrement() {
        FakeRepository repository = new FakeRepository();
        repository.put(aggregate(model(DB, 6, 4, "Catalog"), List.of()));
        Fixture fixture = new Fixture(repository, false);
        ManagedRole role = new ManagedRole(new UUID(0, 9199), DB, "Readers", "Readers", 0,
            List.of(), Optional.empty(), List.of(), List.of());
        MutationResult result = fixture.service.execute(request(DB, 6, 4, MutationRequest.Semantics.ALTER,
            Optional.of(AsslCommand.ObjectExpansion.ExpandFull),
            fixed(aggregate(model(DB, 6, 4, "Catalog"), List.of(role)), true)));

        assertEquals(7, result.modelVersion());
        assertEquals(5, result.securityVersion());
        assertEquals(5, result.change().newSecurityVersion());
        assertEquals(1, repository.securityAdvances.get());
        assertEquals(5, repository.lastPersistedSecurityVersion);
    }

    @Test public void postCommitPublicationFailureKeepsCommittedPostgresState() {
        FakeRepository repository = new FakeRepository();
        repository.put(aggregate(model(DB, 9, 1, "Catalog"), List.of()));
        Fixture fixture = new Fixture(repository, true);
        fixture.publisherFailure = new IllegalStateException("cache publication failed");
        assertSame(fixture.publisherFailure, assertThrows(IllegalStateException.class,
            () -> fixture.service.execute(request(DB, 9, 1, MutationRequest.Semantics.ALTER,
                Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Committed")))));
        assertEquals(10, repository.state.get(DB).model().database().modelVersion());
        assertEquals("Committed", repository.state.get(DB).model().database().name());
        assertEquals(1, repository.changes.size());
        assertEquals(1, repository.generations.size());
        assertEquals(List.of("commit", "publish"), fixture.events);
    }

    @Test public void sameDatabaseSerializesWhileDifferentDatabasesProceedConcurrently() throws Exception {
        FakeRepository repository = new FakeRepository();
        repository.put(aggregate(model(DB, 1, 0, "Catalog"), List.of()));
        repository.put(aggregate(model(OTHER_DB, 1, 0, "Other"), List.of()));
        repository.blockDatabase = DB;
        Fixture fixture = new Fixture(repository, false);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            Future<?> first = executor.submit(() -> fixture.service.execute(request(DB, 1, 0,
                MutationRequest.Semantics.ALTER, Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("First"))));
            assertTrue(repository.firstLocked.await(5, TimeUnit.SECONDS));
            Future<?> same = executor.submit(() -> fixture.service.execute(request(DB, 1, 0,
                MutationRequest.Semantics.ALTER, Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Second"))));
            Future<?> other = executor.submit(() -> fixture.service.execute(request(OTHER_DB, 1, 0,
                MutationRequest.Semantics.ALTER, Optional.of(AsslCommand.ObjectExpansion.ExpandFull), renamed("Other2"))));
            assertTrue(repository.otherLocked.await(5, TimeUnit.SECONDS));
            assertEquals("same database must not reach repository while first is blocked", 1, repository.blockedEntries.get());
            repository.releaseFirst.countDown();
            first.get(5, TimeUnit.SECONDS);
            other.get(5, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> same.get(5, TimeUnit.SECONDS));
            assertEquals("First", repository.state.get(DB).model().database().name());
            assertEquals("Other2", repository.state.get(OTHER_DB).model().database().name());
        } finally {
            repository.releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    private static MutationRequest request(UUID id, long modelVersion, long securityVersion,
        MutationRequest.Semantics semantics, Optional<AsslCommand.ObjectExpansion> expansion,
        MutationRequest.CandidateEditor editor) {
        return new MutationRequest(id, modelVersion, securityVersion, ACTOR, new UUID(0, 9120 + modelVersion),
            semantics, expansion, editor);
    }
    private static MutationRequest.CandidateEditor unchanged() {
        return (current, expansion) -> candidate(current.orElseThrow(), false);
    }
    private static MutationRequest.CandidateEditor renamed(String name) {
        return (current, expansion) -> renamedCandidate(current.orElseThrow(), name);
    }
    private static MutationRequest.Candidate renamedCandidate(MutationRequest.Aggregate before, String name) {
        ManagedDatabase old = before.model().database();
        return candidate(aggregate(model(old.id(), old.modelVersion(), old.securityVersion(), name), before.roles()), false);
    }
    private static MutationRequest.CandidateEditor fixed(MutationRequest.Aggregate aggregate, boolean security) {
        MutationRequest.Candidate result = candidate(aggregate, security);
        return (current, expansion) -> result;
    }
    private static MutationRequest.Candidate candidate(MutationRequest.Aggregate aggregate, boolean security) {
        return new MutationRequest.Candidate(Optional.of(aggregate), new MutationRequest.ObjectChange(OBJECT, "Cube", 0, 1,
            security ? Set.of(MetadataChangeKind.SECURITY) : Set.of(MetadataChangeKind.STRUCTURAL),
            List.of(new MetadataReference(OBJECT, "Cube", TARGET, "DataSourceView"))));
    }
    private static MutationRequest.Aggregate aggregate(ManagedModel model, List<ManagedRole> roles) {
        return new MutationRequest.Aggregate(model, roles);
    }
    private static ManagedModel model(UUID id, long modelVersion, long securityVersion, String name) {
        return ModelValidatorTest.model(id, modelVersion, 0, securityVersion, name);
    }
    private static void assertCategory(AsslParseException.Category category, Runnable action) {
        assertEquals(category, assertThrows(AsslParseException.class, action::run).category());
    }
    private static void assertUnchanged(FakeRepository repository, long version, String name) {
        assertEquals(version, repository.state.get(DB).model().database().modelVersion());
        assertEquals(name, repository.state.get(DB).model().database().name());
    }

    private static final class Fixture {
        final FakeRepository repository;
        final List<String> events = new ArrayList<>();
        final MetadataMutationService service;
        RuntimeException validatorFailure, publisherFailure;
        Fixture(FakeRepository repository, boolean queryable) {
            this.repository = repository;
            AtomicInteger ids = new AtomicInteger(9200);
            Supplier<UUID> idSource = () -> new UUID(0, ids.getAndIncrement());
            ModelValidator validator = new ModelValidator((model, version) -> {
                if (validatorFailure != null) throw validatorFailure;
                return ModelValidatorTest.compiled(model, version,
                    queryable ? Optional.of("<Schema name='" + model.database().name() + "'/>") : Optional.empty());
            });
            service = new MetadataMutationService(new SnapshotTransactions(repository, events), repository, validator,
                generation -> { events.add("publish"); if (publisherFailure != null) throw publisherFailure; },
                idSource, CLOCK);
        }
    }

    private static final class SnapshotTransactions implements MetadataTransactionManager {
        private final FakeRepository repository; private final List<String> events;
        SnapshotTransactions(FakeRepository repository, List<String> events) { this.repository = repository; this.events = events; }
        public <T> T read(SqlWork<T> work) { try { return work.execute(null); } catch (SQLException e) { throw new IllegalStateException(e); } }
        public <T> T write(SqlWork<T> work) {
            Map<UUID,MutationRequest.Aggregate> state = new HashMap<>(repository.state);
            List<MetadataChange> changes = new ArrayList<>(repository.changes);
            List<ManagedGeneration> generations = new ArrayList<>(repository.generations);
            try { T result = work.execute(null); events.add("commit"); return result; }
            catch (SQLException e) { restore(state, changes, generations); throw new IllegalStateException(e); }
            catch (RuntimeException | Error e) { restore(state, changes, generations); throw e; }
        }
        private void restore(Map<UUID,MutationRequest.Aggregate> state, List<MetadataChange> changes,
            List<ManagedGeneration> generations) {
            repository.state.clear(); repository.state.putAll(state);
            repository.changes.clear(); repository.changes.addAll(changes);
            repository.generations.clear(); repository.generations.addAll(generations);
        }
    }

    private static final class FakeRepository implements MutationRepository {
        final Map<UUID,MutationRequest.Aggregate> state = new ConcurrentHashMap<>();
        final List<MetadataChange> changes = Collections.synchronizedList(new ArrayList<>());
        final List<ManagedGeneration> generations = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger persistCalls = new AtomicInteger(), changeCalls = new AtomicInteger();
        final AtomicInteger generationCalls = new AtomicInteger(), securityAdvances = new AtomicInteger();
        final AtomicInteger blockedEntries = new AtomicInteger();
        final CountDownLatch firstLocked = new CountDownLatch(1), otherLocked = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        volatile UUID blockDatabase; volatile boolean failAfterPersist; volatile long lastPersistedSecurityVersion;
        void put(MutationRequest.Aggregate aggregate) { state.put(aggregate.model().database().id(), aggregate); }
        public Optional<MutationRequest.Aggregate> lockCurrent(Connection connection, UUID databaseId) {
            if (databaseId.equals(blockDatabase)) {
                blockedEntries.incrementAndGet(); firstLocked.countDown();
                try { if (!releaseFirst.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("latch timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            } else if (blockDatabase != null) otherLocked.countDown();
            return Optional.ofNullable(state.get(databaseId));
        }
        public MutationRequest.Aggregate persist(Connection connection, Optional<MutationRequest.Aggregate> previous,
            MutationRequest.Aggregate candidate, long nextModelVersion, boolean securityChanged, UUID generationId,
            ModelValidator.ValidationResult validation) {
            persistCalls.incrementAndGet();
            ManagedDatabase db = candidate.model().database();
            long security = previous.map(a -> a.model().database().securityVersion()).orElse(0L);
            if (securityChanged) { security++; securityAdvances.incrementAndGet(); }
            lastPersistedSecurityVersion = security;
            ManagedDatabase advanced = new ManagedDatabase(db.id(), db.asslId(), db.name(), nextModelVersion,
                db.definitionVersion(), security, validation.queryable(), validation.queryable() ? generationId : null);
            MutationRequest.Aggregate persisted = new MutationRequest.Aggregate(new ManagedModel(advanced,
                candidate.model().sources(), candidate.model().dataSourceViews(), candidate.model().dimensions(),
                candidate.model().cubes()), candidate.roles());
            state.put(db.id(), persisted);
            if (failAfterPersist) throw new IllegalStateException("persistence failed after write");
            return persisted;
        }
        public void delete(Connection connection, MutationRequest.Aggregate previous) {
            state.remove(previous.model().database().id());
        }
        public void appendChange(Connection connection, MetadataChange change) {
            changeCalls.incrementAndGet(); changes.add(change);
        }
        public void recordGeneration(Connection connection, ManagedGeneration generation) {
            generationCalls.incrementAndGet(); generations.add(generation);
        }
    }
}
