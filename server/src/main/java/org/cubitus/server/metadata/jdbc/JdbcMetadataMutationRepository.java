package org.cubitus.server.metadata.jdbc;

import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.*;
import org.cubitus.server.metadata.MetadataMutationService.MutationRepository;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.runtime.ManagedGeneration;

/** JDBC aggregate persistence within the transaction owned by MetadataMutationService. */
public final class JdbcMetadataMutationRepository implements MutationRepository {
    private final JdbcManagedDatabaseRepository databases;
    private final DataSourceRepository sources;
    private final DataSourceViewRepository views;
    private final ManagedModelRepository models;
    private final ManagedSecurityRepository security;

    public JdbcMetadataMutationRepository(JdbcManagedDatabaseRepository databases,
        DataSourceRepository sources, DataSourceViewRepository views,
        ManagedModelRepository models, ManagedSecurityRepository security) {
        this.databases = Objects.requireNonNull(databases); this.sources = Objects.requireNonNull(sources);
        this.views = Objects.requireNonNull(views); this.models = Objects.requireNonNull(models);
        this.security = Objects.requireNonNull(security);
    }

    @Override public Optional<MutationRequest.Aggregate> lockCurrent(Connection connection, UUID databaseId)
        throws SQLException {
        Optional<ManagedDatabase> locked = databases.lockById(connection, databaseId);
        if (locked.isEmpty()) return Optional.empty();
        ManagedModel model = models.load(connection, databaseId).orElseThrow(
            () -> new SQLException("Managed Database model is missing", "02000"));
        if (!locked.get().equals(model.database())) throw new SQLException("Incoherent managed snapshot", "40001");
        Map<UUID, DataSourceCredential> credentials = new HashMap<>();
        for (ManagedDataSource source : model.sources()) {
            credentials.put(source.id(), sources.findCredential(connection, databaseId, source.id()).orElseThrow(
                () -> new SQLException("Managed DataSource credential is missing", "02000")));
        }
        return Optional.of(new MutationRequest.Aggregate(
            model, security.load(connection, databaseId), credentials));
    }

    @Override public MutationRequest.Aggregate persist(Connection connection,
        Optional<MutationRequest.Aggregate> previousValue, MutationRequest.Aggregate candidate,
        long nextModelVersion, boolean securityChanged, UUID generationId,
        ModelValidator.ValidationResult validation) throws SQLException {
        UUID databaseId = candidate.model().database().id();
        ManagedDatabase before;
        if (previousValue.isEmpty()) {
            ManagedDatabase requested = candidate.model().database();
            before = databases.create(connection, ManagedDatabase.create(
                requested.id(), requested.asslId(), requested.name()));
        } else {
            before = databases.findById(connection, databaseId).orElseThrow(
                () -> new SQLException("Managed Database not found", "02000"));
        }
        List<ManagedDataSource> previousSources = previousValue
            .map(value -> value.model().sources()).orElse(List.of());
        List<ManagedDataSourceView> previousViews = previousValue
            .map(value -> value.model().dataSourceViews()).orElse(List.of());
        upsertSources(connection, previousSources, candidate.model().sources(), candidate.credentials());
        upsertViews(connection, previousViews, candidate.model().dataSourceViews());
        models.replace(connection, previousValue.map(MutationRequest.Aggregate::model), candidate.model());
        deleteRemovedViews(connection, previousViews, candidate.model().dataSourceViews());
        deleteRemovedSources(connection, previousSources, candidate.model().sources());

        long securityVersion = before.securityVersion();
        boolean replaceSecurity = securityChanged || previousValue.isEmpty() && !candidate.roles().isEmpty();
        if (replaceSecurity) {
            securityVersion = security.replace(connection, databaseId, securityVersion, candidate.roles());
            before = databases.findById(connection, databaseId).orElseThrow(
                () -> new SQLException("Managed Database not found after security update", "02000"));
            if (before.securityVersion() != securityVersion) throw new SQLException("Incoherent security version", "40001");
        }
        ManagedDatabase requested = candidate.model().database();
        ManagedDatabase published = new ManagedDatabase(databaseId, requested.asslId(), requested.name(),
            nextModelVersion, requested.definitionVersion(), securityVersion, validation.queryable(),
            validation.queryable() ? generationId : null);
        databases.updateVersions(connection, before, published);
        ManagedModel persistedModel = new ManagedModel(published, candidate.model().sources(),
            candidate.model().dataSourceViews(), candidate.model().dimensions(), candidate.model().cubes());
        return new MutationRequest.Aggregate(persistedModel, candidate.roles(), candidate.credentials());
    }

    private void upsertSources(Connection connection, List<ManagedDataSource> previous,
        List<ManagedDataSource> next, Map<UUID, DataSourceCredential> credentials) throws SQLException {
        Map<UUID, ManagedDataSource> old = byId(previous);
        for (ManagedDataSource source : next) {
            DataSourceCredential credential = Objects.requireNonNull(credentials.get(source.id()),
                "Every managed DataSource requires an encrypted credential");
            ManagedDataSource existing = old.get(source.id());
            if (existing == null) sources.create(connection, source, credential);
            else if (!existing.equals(source)) sources.update(connection, existing, source, credential);
        }
    }
    private void upsertViews(Connection connection, List<ManagedDataSourceView> previous,
        List<ManagedDataSourceView> next) throws SQLException {
        Map<UUID, ManagedDataSourceView> old = byId(previous);
        for (ManagedDataSourceView view : next) {
            ManagedDataSourceView existing = old.get(view.id());
            if (existing == null) views.create(connection, view);
            else if (!existing.equals(view)) views.update(connection, existing, view);
        }
    }
    private void deleteRemovedViews(Connection connection, List<ManagedDataSourceView> previous,
        List<ManagedDataSourceView> next) throws SQLException {
        Set<UUID> retained = byId(next).keySet();
        for (ManagedDataSourceView view : previous) if (!retained.contains(view.id()))
            views.delete(connection, view.databaseId(), view.id());
    }
    private void deleteRemovedSources(Connection connection, List<ManagedDataSource> previous,
        List<ManagedDataSource> next) throws SQLException {
        Set<UUID> retained = byId(next).keySet();
        for (ManagedDataSource source : previous) if (!retained.contains(source.id()))
            sources.delete(connection, source.databaseId(), source.id());
    }
    private static <T> Map<UUID, T> byId(List<T> values) {
        Map<UUID, T> result = new LinkedHashMap<>();
        for (T value : values) {
            UUID id = value instanceof ManagedDataSource source ? source.id()
                : ((ManagedDataSourceView) value).id();
            if (result.put(id, value) != null) throw new IllegalArgumentException("Duplicate managed identity");
        }
        return result;
    }

    @Override public void delete(Connection connection, MutationRequest.Aggregate previous) throws SQLException {
        databases.delete(connection, previous.model().database().id());
    }
    @Override public void appendChange(Connection connection, MetadataChange change) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
            "INSERT INTO cubitus_metadata_change (id, database_id, old_model_version, new_model_version,"
            + " old_security_version, new_security_version, object_id, object_type, old_definition_version,"
            + " new_definition_version, change_kinds, actor_issuer, actor_subject, correlation_id, committed_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setObject(1, change.id()); insert.setObject(2, change.databaseId());
            insert.setLong(3, change.oldModelVersion()); insert.setLong(4, change.newModelVersion());
            insert.setLong(5, change.oldSecurityVersion()); insert.setLong(6, change.newSecurityVersion());
            insert.setObject(7, change.objectId()); insert.setString(8, change.objectType());
            insert.setLong(9, change.oldDefinitionVersion()); insert.setLong(10, change.newDefinitionVersion());
            insert.setArray(11, connection.createArrayOf("text", change.kinds().stream().map(Enum::name).toArray()));
            insert.setString(12, change.actorIssuer()); insert.setString(13, change.actorSubject());
            insert.setObject(14, change.correlationId()); insert.setTimestamp(15, Timestamp.from(change.committedAt()));
            insert.executeUpdate();
        }
        int ordinal = 0;
        for (MetadataReference reference : change.references()) {
            UUID id = UUID.nameUUIDFromBytes((change.id() + ":" + ordinal++).getBytes(StandardCharsets.UTF_8));
            try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO cubitus_metadata_change_reference (id, change_id, source_id, source_type, target_id, target_type)"
                + " VALUES (?, ?, ?, ?, ?, ?)")) {
                insert.setObject(1, id); insert.setObject(2, change.id());
                insert.setObject(3, reference.sourceId()); insert.setString(4, reference.sourceType());
                insert.setObject(5, reference.targetId()); insert.setString(6, reference.targetType());
                insert.executeUpdate();
            }
        }
    }
    @Override public void recordGeneration(Connection connection, ManagedGeneration generation) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
            "INSERT INTO cubitus_published_generation (id, database_id, model_version, security_version)"
            + " VALUES (?, ?, ?, ?)")) {
            insert.setObject(1, generation.id()); insert.setObject(2, generation.databaseId());
            insert.setLong(3, generation.modelVersion()); insert.setLong(4, generation.securityVersion());
            insert.executeUpdate();
        }
    }
}
