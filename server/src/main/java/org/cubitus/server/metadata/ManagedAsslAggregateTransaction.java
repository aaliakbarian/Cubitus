package org.cubitus.server.metadata;

import java.util.*;
import java.util.function.Supplier;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.crypto.CredentialCipher;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;

/** Aggregate-aware transaction view used only inside {@link MetadataMutationService}. */
public final class ManagedAsslAggregateTransaction implements AsslCommandDispatcher.Transaction {
    private final AsslCommand command;
    private final Optional<MutationRequest.Aggregate> current;
    private final CredentialCipher cipher;
    private final Supplier<UUID> ids;
    private final UUID proposedDatabaseId;
    private final AsslSecurityMapper securityMapper;
    private MutationRequest.Candidate candidate;

    public ManagedAsslAggregateTransaction(AsslCommand command,
        Optional<MutationRequest.Aggregate> current, CredentialCipher cipher, Supplier<UUID> ids) {
        this(command, current, cipher, ids, null, null);
    }

    public ManagedAsslAggregateTransaction(AsslCommand command,
        Optional<MutationRequest.Aggregate> current, CredentialCipher cipher, Supplier<UUID> ids,
        UUID proposedDatabaseId) {
        this(command, current, cipher, ids, proposedDatabaseId, null);
    }

    public ManagedAsslAggregateTransaction(AsslCommand command,
        Optional<MutationRequest.Aggregate> current, CredentialCipher cipher, Supplier<UUID> ids,
        UUID proposedDatabaseId, AsslSecurityMapper securityMapper) {
        this.command = Objects.requireNonNull(command);
        this.current = Objects.requireNonNull(current);
        this.cipher = Objects.requireNonNull(cipher);
        this.ids = Objects.requireNonNull(ids);
        this.proposedDatabaseId = proposedDatabaseId;
        this.securityMapper = securityMapper;
    }

    @Override public Optional<UUID> databaseIdentity(AsslObjectPath path) {
        Objects.requireNonNull(path);
        if (current.isEmpty() || path.databaseId().isEmpty()) return Optional.empty();
        ManagedDatabase database = current.orElseThrow().model().database();
        return path.databaseId().orElseThrow().equals(database.asslId())
            ? Optional.of(database.id()) : Optional.empty();
    }

    @Override public boolean exists(AsslObjectPath path) {
        Objects.requireNonNull(path);
        if (current.isEmpty() || databaseIdentity(path).isEmpty()) return false;
        MutationRequest.Aggregate aggregate = current.orElseThrow();
        return switch (path.last().type()) {
        case DATABASE -> path.segments().size() == 1;
        case DATA_SOURCE -> aggregate.model().sources().stream()
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case DATA_SOURCE_VIEW -> aggregate.model().dataSourceViews().stream()
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case DIMENSION -> aggregate.model().dimensions().stream()
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case CUBE -> aggregate.model().cubes().stream()
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case MEASURE_GROUP -> findMeasureGroup(aggregate.model(), path).isPresent();
        case MEASURE -> findMeasure(aggregate.model(), path).isPresent();
        case ROLE -> aggregate.roles().stream()
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case DATABASE_PERMISSION -> aggregate.roles().stream().flatMap(role -> role.databasePermission().stream())
            .anyMatch(value -> value.asslId().equals(path.last().id()));
        case CUBE_PERMISSION -> aggregate.roles().stream().flatMap(role -> role.cubePermissions().stream())
            .anyMatch(value -> value.asslId().equals(path.last().id())
                && value.cubeId().equals(findCube(aggregate.model(), path).map(ManagedCube::id).orElse(null)));
        case DIMENSION_PERMISSION -> aggregate.roles().stream()
            .flatMap(role -> role.dimensionPermissions().stream())
            .anyMatch(value -> value.asslId().equals(path.last().id())
                && value.dimensionUsageId() == null
                && value.dimensionId().equals(
                    findDimension(aggregate.model(), path).map(ManagedDimension::id).orElse(null)));
        default -> false;
        };
    }

    @Override public void mutate(AsslCommand value, AsslCommandDispatcher.Action action) {
        requireCommand(value);
        switch (value.target().last().type()) {
        case DATABASE -> mutateDatabase(value, action);
        case DATA_SOURCE -> mutateDataSource(value, action);
        case DATA_SOURCE_VIEW -> mutateDataSourceView(value, action);
        case DIMENSION -> mutateDimension(value, action);
        case CUBE -> mutateCube(value, action);
        case MEASURE_GROUP -> mutateMeasureGroup(value, action);
        case MEASURE -> mutateMeasure(value, action);
        default -> throw unsupported();
        }
    }

    @Override public void mutate(AsslCommandDispatcher.MappedMutation mutation) {
        Objects.requireNonNull(mutation);
        requireCommand(mutation.command());
        AsslObjectType type = mutation.command().target().last().type();
        if (mutation.action() == AsslCommandDispatcher.Action.DELETED) {
            switch (type) {
            case ROLE -> mutateRole(null, mutation.action());
            case DATABASE_PERMISSION -> mutateDatabasePermission(null, mutation.action());
            case CUBE_PERMISSION -> mutateCubePermission(null, mutation.action());
            case DIMENSION_PERMISSION -> mutateDimensionPermission(null, mutation.action());
            default -> throw unsupported();
            }
            return;
        }
        AsslCommandDispatcher.Definition definition = mutation.definition().orElseThrow(
            ManagedAsslAggregateTransaction::unsupported);
        switch (type) {
        case ROLE -> {
            if (!(definition instanceof AsslSecurityMapper.RoleDefinition role)) throw unsupported();
            mutateRole(role, mutation.action());
        }
        case DATABASE_PERMISSION -> {
            if (!(definition instanceof AsslSecurityMapper.DatabasePermissionDefinition permission)) throw unsupported();
            mutateDatabasePermission(permission, mutation.action());
        }
        case CUBE_PERMISSION -> {
            if (!(definition instanceof AsslSecurityMapper.CubePermissionDefinition permission)) throw unsupported();
            mutateCubePermission(permission, mutation.action());
        }
        case DIMENSION_PERMISSION -> {
            if (!(definition instanceof AsslSecurityMapper.DimensionPermissionDefinition permission)
                || permission.cubeScoped()) throw unsupported();
            mutateDimensionPermission(permission, mutation.action());
        }
        // A CubeDimensionPermission is supported only inside its owning CubePermission in Phase 3.
        case CUBE_DIMENSION_PERMISSION -> throw unsupported();
        default -> throw unsupported();
        }
    }

    public MutationRequest.Candidate candidate() {
        return Objects.requireNonNull(candidate, "Managed mutation has not been applied");
    }

    private void mutateDatabase(AsslCommand value, AsslCommandDispatcher.Action action) {
        UUID objectId;
        long oldVersion = 0, nextVersion = 0;
        if (action == AsslCommandDispatcher.Action.DELETED) {
            MutationRequest.Aggregate previous = current.orElseThrow();
            objectId = previous.model().database().id();
            oldVersion = previous.model().database().definitionVersion();
            candidate = candidate(Optional.empty(), objectId, "Database", oldVersion,
                oldVersion + 1, MetadataChangeKind.STRUCTURAL);
            return;
        }
        AsslElement definition = definition(value);
        String asslId = required(definition, "ID");
        String name = optional(definition, "Name").orElse(asslId);
        MutationRequest.Aggregate replacement;
        if (current.isEmpty()) {
            objectId = proposedDatabaseId == null ? nextId() : proposedDatabaseId;
            ManagedDatabase database = ManagedDatabase.create(objectId, asslId, name);
            replacement = mapDatabaseSubtree(definition, database, Optional.empty());
        } else {
            MutationRequest.Aggregate previous = current.orElseThrow();
            ManagedDatabase database = previous.model().database();
            if (!database.asslId().equals(asslId)) throw unsupported();
            objectId = database.id(); oldVersion = database.definitionVersion(); nextVersion = oldVersion + 1;
            ManagedDatabase changed = new ManagedDatabase(database.id(), database.asslId(), name,
                database.modelVersion(), nextVersion, database.securityVersion(), false, null);
            boolean propertiesOnly = value instanceof AsslCommand.Alter alter
                && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties;
            replacement = propertiesOnly
                ? replaceModel(previous, new ManagedModel(changed, previous.model().sources(),
                    previous.model().dataSourceViews(), previous.model().dimensions(), previous.model().cubes()))
                : mapDatabaseSubtree(definition, changed, Optional.of(previous));
        }
        boolean propertiesOnly = current.isPresent() && value instanceof AsslCommand.Alter alter
            && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties;
        EnumSet<MetadataChangeKind> kinds = EnumSet.of(propertiesOnly
            ? MetadataChangeKind.PRESENTATION : MetadataChangeKind.STRUCTURAL);
        if (definition.children().stream().anyMatch(child ->
            Set.of("DataSources", "DataSourceViews", "Dimensions", "Cubes")
                .contains(child.name().getLocalPart()))) {
            kinds.addAll(Set.of(MetadataChangeKind.SOURCE, MetadataChangeKind.BINDING,
                MetadataChangeKind.SEMANTIC));
        }
        replacement = ManagedAggregateVersioning.normalize(replacement, current);
        List<ManagedRole> replacementRoles = replacement.roles();
        if (current.map(previous -> !previous.roles().equals(replacementRoles))
            .orElse(!replacementRoles.isEmpty())) {
            kinds.add(MetadataChangeKind.SECURITY);
        }
        candidate = candidate(Optional.of(replacement), objectId, "Database", oldVersion,
            nextVersion, kinds,
            aggregateReferences(replacement));
    }

    private MutationRequest.Aggregate mapDatabaseSubtree(AsslElement definition, ManagedDatabase database,
        Optional<MutationRequest.Aggregate> prior) {
        requireShape(definition, "Database", Set.of("ID", "Name", "DataSources", "DataSourceViews",
            "Dimensions", "Cubes", "Roles", "DatabasePermissions"));
        ManagedModel oldModel = prior.map(MutationRequest.Aggregate::model).orElse(null);
        Map<String, ManagedDataSource> oldSources = index(
            oldModel == null ? List.of() : oldModel.sources(), ManagedDataSource::asslId);
        List<AsslElement> sourceDefinitions = collectionOptional(definition, "DataSources", "DataSource");
        List<ManagedDataSource> sources = new ArrayList<>();
        Map<UUID, DataSourceCredential> credentials = new HashMap<>();
        String executableSource = oldSources.values().stream().filter(ManagedDataSource::executable)
            .map(ManagedDataSource::asslId).filter(id -> sourceDefinitions.stream()
                .anyMatch(element -> id.equals(required(element, "ID"))))
            .findFirst().orElseGet(() -> sourceDefinitions.isEmpty() ? null
                : required(sourceDefinitions.get(0), "ID"));
        for (AsslElement sourceDefinition : sourceDefinitions) {
            String sourceAsslId = required(sourceDefinition, "ID");
            ManagedDataSource old = oldSources.get(sourceAsslId);
            UUID sourceId = old == null ? nextId() : old.id();
            long version = old == null ? 0 : old.definitionVersion() + 1;
            boolean executable = sourceAsslId.equals(executableSource);
            DataSourceDefinitionMapper.MappedDefinition mapped;
            try {
                mapped = new DataSourceDefinitionMapper(cipher).map(database.id(), sourceId,
                    sourceDefinition, version, executable);
            } catch (IllegalArgumentException invalid) {
                throw unsupported();
            }
            sources.add(mapped.source()); credentials.put(sourceId, mapped.credential());
        }
        if (sources.stream().filter(ManagedDataSource::executable).count() > 1) throw unsupported();

        Map<String, ManagedDataSourceView> oldViews = index(oldModel == null ? List.of()
            : oldModel.dataSourceViews(), ManagedDataSourceView::asslId);
        List<ManagedDataSourceView> views = new ArrayList<>();
        for (AsslElement viewDefinition : collectionOptional(definition, "DataSourceViews", "DataSourceView")) {
            String viewAsslId = required(viewDefinition, "ID");
            ManagedDataSourceView old = oldViews.get(viewAsslId);
            try {
                views.add(new DataSourceViewDefinitionMapper().map(database.id(),
                    old == null ? nextId() : old.id(), viewDefinition,
                    old == null ? 0 : old.definitionVersion() + 1, sources));
            } catch (IllegalArgumentException invalid) {
                throw unsupported();
            }
        }

        ManagedModel partial = new ManagedModel(database, sources, views, List.of(), List.of());
        Map<String, ManagedDimension> oldDimensions = index(oldModel == null ? List.of()
            : oldModel.dimensions(), ManagedDimension::asslId);
        List<ManagedDimension> dimensions = new ArrayList<>();
        for (AsslElement dimensionDefinition : collectionOptional(definition, "Dimensions", "Dimension")) {
            String dimensionAsslId = required(dimensionDefinition, "ID");
            ManagedDimension old = oldDimensions.get(dimensionAsslId);
            dimensions.add(mapDimension(dimensionDefinition, partial, old == null ? nextId() : old.id(),
                old == null ? 0 : old.definitionVersion() + 1, old));
        }

        partial = new ManagedModel(database, sources, views, dimensions, List.of());
        Map<String, ManagedCube> oldCubes = index(oldModel == null ? List.of()
            : oldModel.cubes(), ManagedCube::asslId);
        List<ManagedCube> cubes = new ArrayList<>();
        for (AsslElement cubeDefinition : collectionOptional(definition, "Cubes", "Cube")) {
            String cubeAsslId = required(cubeDefinition, "ID");
            ManagedCube old = oldCubes.get(cubeAsslId);
            cubes.add(mapCube(cubeDefinition, partial, old == null ? nextId() : old.id(),
                old == null ? 0 : old.definitionVersion() + 1, old));
        }
        ManagedModel model = new ManagedModel(database, sources, views, dimensions, cubes);
        List<ManagedRole> roles = mapDatabaseSecurity(definition, database,
            prior.map(MutationRequest.Aggregate::roles).orElse(List.of()), model);
        return new MutationRequest.Aggregate(model, roles, credentials);
    }

    private List<ManagedRole> mapDatabaseSecurity(AsslElement definition, ManagedDatabase database,
        List<ManagedRole> oldRoles, ManagedModel model) {
        List<AsslElement> roleDefinitions = collectionOptional(definition, "Roles", "Role");
        List<AsslElement> permissionDefinitions = collectionOptional(
            definition, "DatabasePermissions", "DatabasePermission");
        if (roleDefinitions.isEmpty() && permissionDefinitions.isEmpty()) return List.of();
        if (securityMapper == null) throw unsupported();
        Map<String, ManagedRole> oldById = index(oldRoles, ManagedRole::asslId);
        List<ManagedRole> roles = new ArrayList<>();
        for (AsslElement element : roleDefinitions) {
            AsslSecurityMapper.RoleDefinition mapped = (AsslSecurityMapper.RoleDefinition)
                securityMapper.map(AsslObjectType.ROLE, element);
            ManagedRole old = oldById.get(mapped.id());
            roles.add(new ManagedRole(old == null ? nextId() : old.id(), database.id(), mapped.id(), mapped.name(),
                old == null ? 0 : old.definitionVersion() + 1, mapped.members(), Optional.empty(), List.of(), List.of()));
        }
        for (AsslElement element : permissionDefinitions) {
            AsslSecurityMapper.DatabasePermissionDefinition mapped =
                (AsslSecurityMapper.DatabasePermissionDefinition) securityMapper.map(
                    AsslObjectType.DATABASE_PERMISSION, element);
            ManagedRole role = roleByAsslId(roles, mapped.roleId());
            ManagedDatabasePermission old = oldById.getOrDefault(mapped.roleId(), role)
                .databasePermission().filter(value -> value.asslId().equals(mapped.id())).orElse(null);
            ManagedDatabasePermission permission = new ManagedDatabasePermission(
                old == null ? nextId() : old.id(), mapped.id(), mapped.name(),
                old == null ? 0 : old.definitionVersion() + 1, mapped.administer(),
                mapped.readDefinition(), mapped.process());
            replaceRole(roles, role, withDatabasePermission(role, Optional.of(permission)));
        }
        mapDatabaseDimensionPermissions(definition, model, oldById, roles);
        mapDatabaseCubePermissions(definition, model, oldById, roles);
        return List.copyOf(roles);
    }

    private void mapDatabaseDimensionPermissions(AsslElement definition, ManagedModel model,
        Map<String, ManagedRole> oldById, List<ManagedRole> roles) {
        for (AsslElement dimensionDefinition : collectionOptional(definition, "Dimensions", "Dimension")) {
            mapDimensionPermissions(dimensionDefinition, model, oldById, roles);
        }
    }

    private void mapDimensionPermissions(AsslElement dimensionDefinition, ManagedModel model,
        Map<String, ManagedRole> oldById, List<ManagedRole> roles) {
        ManagedDimension dimension = model.dimensions().stream()
            .filter(value -> value.asslId().equals(required(dimensionDefinition, "ID"))).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        for (AsslElement element : collectionOptional(
            dimensionDefinition, "DimensionPermissions", "DimensionPermission")) {
            AsslSecurityMapper.DimensionPermissionDefinition mapped =
                (AsslSecurityMapper.DimensionPermissionDefinition) securityMapper.map(
                    AsslObjectType.DIMENSION_PERMISSION, element);
            if (mapped.cubeScoped()) throw unsupported();
            ManagedRole role = roleByAsslId(roles, mapped.roleId());
            ManagedRole oldRole = oldById.get(mapped.roleId());
            ManagedDimensionPermission old = oldRole == null ? null : oldRole.dimensionPermissions().stream()
                .filter(value -> value.asslId().equals(mapped.id())
                    && value.dimensionId().equals(dimension.id())).findFirst().orElse(null);
            ManagedDimensionPermission permission = mapDatabaseDimensionPermission(mapped,
                old == null ? nextId() : old.id(), old == null ? 0 : old.definitionVersion() + 1,
                old, dimension);
            List<ManagedDimensionPermission> permissions = new ArrayList<>(role.dimensionPermissions());
            permissions.removeIf(value -> value.asslId().equals(mapped.id())
                && value.dimensionId().equals(dimension.id()));
            permissions.add(permission);
            replaceRole(roles, role, new ManagedRole(role.id(), role.databaseId(), role.asslId(), role.name(),
                role.definitionVersion() + 1, role.members(), role.databasePermission(),
                role.cubePermissions(), permissions));
        }
    }

    private ManagedDimensionPermission mapDatabaseDimensionPermission(
        AsslSecurityMapper.DimensionPermissionDefinition definition, UUID permissionId, long version,
        ManagedDimensionPermission stored, ManagedDimension dimension) {
        Map<String, ManagedAttributePermission> oldAttributes = index(stored == null ? List.of()
            : stored.attributes(), ManagedAttributePermission::asslId);
        List<ManagedAttributePermission> attributes = new ArrayList<>();
        for (AsslSecurityMapper.AttributePermissionDefinition mapped : definition.attributes()) {
            ManagedDimensionAttribute target = dimension.attributes().stream()
                .filter(value -> value.asslId().equals(mapped.attributeId())).findFirst()
                .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            ManagedAttributePermission old = oldAttributes.get(mapped.id());
            var value = new ManagedAttributePermission(old == null ? nextId() : old.id(),
                mapped.id(), mapped.name(), old == null ? 0 : old.definitionVersion() + 1,
                target.id(), mapped.read(), mapped.allowedSet(), mapped.deniedSet(), mapped.visualTotals());
            attributes.add(value.bind(dimension.name(), target.name()));
        }
        return new ManagedDimensionPermission(permissionId, definition.id(), definition.name(), version,
            dimension.id(), null, definition.read(), attributes);
    }

    private void mapDatabaseCubePermissions(AsslElement definition, ManagedModel model,
        Map<String, ManagedRole> oldById, List<ManagedRole> roles) {
        for (AsslElement cubeDefinition : collectionOptional(definition, "Cubes", "Cube")) {
            mapCubePermissions(cubeDefinition, model, oldById, roles);
        }
    }

    private void mapCubePermissions(AsslElement cubeDefinition, ManagedModel model,
        Map<String, ManagedRole> oldById, List<ManagedRole> roles) {
        ManagedCube cube = model.cubes().stream()
            .filter(value -> value.asslId().equals(required(cubeDefinition, "ID"))).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        for (AsslElement element : collectionOptional(cubeDefinition, "CubePermissions", "CubePermission")) {
            AsslSecurityMapper.CubePermissionDefinition mapped =
                (AsslSecurityMapper.CubePermissionDefinition) securityMapper.map(
                    AsslObjectType.CUBE_PERMISSION, element);
            ManagedRole role = roleByAsslId(roles, mapped.roleId());
            ManagedRole oldRole = oldById.get(mapped.roleId());
            ManagedCubePermission old = oldRole == null ? null : oldRole.cubePermissions().stream()
                .filter(value -> value.asslId().equals(mapped.id()) && value.cubeId().equals(cube.id()))
                .findFirst().orElse(null);
            ManagedCubePermission permission = mapCubePermission(mapped,
                old == null ? nextId() : old.id(), old == null ? 0 : old.definitionVersion() + 1,
                old, cube, model);
            List<ManagedCubePermission> permissions = new ArrayList<>(role.cubePermissions());
            permissions.removeIf(value -> value.asslId().equals(mapped.id())
                && value.cubeId().equals(cube.id()));
            permissions.add(permission);
            replaceRole(roles, role, new ManagedRole(role.id(), role.databaseId(), role.asslId(), role.name(),
                role.definitionVersion() + 1, role.members(), role.databasePermission(), permissions,
                role.dimensionPermissions()));
        }
    }

    private void mutateDataSource(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        String asslId = value.target().last().id();
        ManagedDataSource stored = model.sources().stream().filter(source -> source.asslId().equals(asslId))
            .findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedDataSource> sources = new ArrayList<>(model.sources());
        Map<UUID, DataSourceCredential> credentials = new HashMap<>(previous.credentials());
        if (action == AsslCommandDispatcher.Action.DELETED) {
            if (stored == null) throw unsupported();
            if (model.dataSourceViews().stream().anyMatch(view -> view.dataSourceId().equals(stored.id()))
                || model.cubes().stream().flatMap(cube -> cube.measureGroups().stream())
                    .anyMatch(group -> group.dataSourceId().equals(stored.id()))) {
                throw new AsslParseException(AsslParseException.Category.DEPENDENCY,
                    "DataSource is referenced by managed metadata");
            }
            sources.remove(stored); credentials.remove(stored.id());
        } else {
            long version = stored == null ? 0 : oldVersion + 1;
            boolean executable = stored == null
                ? model.sources().stream().noneMatch(ManagedDataSource::executable) : stored.executable();
            var mapped = new DataSourceDefinitionMapper(cipher).map(model.database().id(), objectId,
                definition(value), version, executable);
            if (!mapped.source().asslId().equals(asslId)) throw unsupported();
            if (stored != null) sources.remove(stored);
            sources.add(mapped.source()); credentials.put(objectId, mapped.credential());
        }
        ManagedModel changed = new ManagedModel(model.database(), sources, model.dataSourceViews(),
            model.dimensions(), model.cubes());
        MutationRequest.Aggregate replacement = new MutationRequest.Aggregate(changed, previous.roles(), credentials);
        candidate = candidate(Optional.of(replacement), objectId, "DataSource", oldVersion,
            action == AsslCommandDispatcher.Action.DELETED ? oldVersion + 1
                : stored == null ? 0 : oldVersion + 1,
            MetadataChangeKind.SOURCE);
    }

    private void mutateRole(AsslSecurityMapper.RoleDefinition definition,
        AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        String asslId = command.target().last().id();
        ManagedRole stored = previous.roles().stream().filter(role -> role.asslId().equals(asslId))
            .findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        if (stored != null) roles.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            if (definition == null || !asslId.equals(definition.id())) throw unsupported();
            roles.add(new ManagedRole(objectId, previous.model().database().id(), definition.id(),
                definition.name(), stored == null ? 0 : oldVersion + 1, definition.members(),
                stored == null ? Optional.empty() : stored.databasePermission(),
                stored == null ? List.of() : stored.cubePermissions(),
                stored == null ? List.of() : stored.dimensionPermissions()));
        }
        MutationRequest.Aggregate replacement = new MutationRequest.Aggregate(previous.model(), roles,
            previous.credentials());
        candidate = candidate(Optional.of(replacement), objectId, "Role", oldVersion,
            action == AsslCommandDispatcher.Action.DELETED ? oldVersion + 1
                : stored == null ? 0 : oldVersion + 1,
            MetadataChangeKind.SECURITY);
    }

    private void mutateDatabasePermission(AsslSecurityMapper.DatabasePermissionDefinition definition,
        AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        ManagedRole owner = definition == null ? roles.stream()
            .filter(role -> role.databasePermission().map(value -> value.asslId()
                .equals(command.target().last().id())).orElse(false)).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported)
            : roleByAsslId(roles, definition.roleId());
        ManagedDatabasePermission stored = owner.databasePermission().orElse(null);
        if (stored != null && !stored.asslId().equals(command.target().last().id())) stored = null;
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        Optional<ManagedDatabasePermission> replacement = Optional.empty();
        if (action != AsslCommandDispatcher.Action.DELETED) {
            if (definition == null || !definition.id().equals(command.target().last().id())) throw unsupported();
            replacement = Optional.of(new ManagedDatabasePermission(objectId, definition.id(), definition.name(),
                stored == null ? 0 : oldVersion + 1, definition.administer(), definition.readDefinition(),
                definition.process()));
        } else if (stored == null) throw unsupported();
        replaceRole(roles, owner, withDatabasePermission(owner, replacement));
        securityCandidate(previous, roles, objectId, "DatabasePermission", oldVersion,
            stored == null ? 0 : oldVersion + 1, List.of(new MetadataReference(objectId,
                "DatabasePermission", owner.id(), "Role")));
    }

    private void mutateCubePermission(AsslSecurityMapper.CubePermissionDefinition definition,
        AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        ManagedCube cube = findCube(previous.model(), command.target())
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        ManagedRole owner = definition == null ? roles.stream().filter(role -> role.cubePermissions().stream()
            .anyMatch(value -> value.asslId().equals(command.target().last().id())
                && value.cubeId().equals(cube.id()))).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported)
            : roleByAsslId(roles, definition.roleId());
        ManagedCubePermission stored = owner.cubePermissions().stream()
            .filter(value -> value.asslId().equals(command.target().last().id())
                && value.cubeId().equals(cube.id())).findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedCubePermission> permissions = new ArrayList<>(owner.cubePermissions());
        if (stored != null) permissions.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            if (definition == null || !definition.id().equals(command.target().last().id())) throw unsupported();
            permissions.add(mapCubePermission(definition, objectId, stored == null ? 0 : oldVersion + 1,
                stored, cube, previous.model()));
        } else if (stored == null) throw unsupported();
        ManagedRole changed = new ManagedRole(owner.id(), owner.databaseId(), owner.asslId(), owner.name(),
            owner.definitionVersion() + 1, owner.members(), owner.databasePermission(), permissions,
            owner.dimensionPermissions());
        replaceRole(roles, owner, changed);
        securityCandidate(previous, roles, objectId, "CubePermission", oldVersion,
            stored == null ? 0 : oldVersion + 1, securityReferences(changed));
    }

    private void mutateDimensionPermission(AsslSecurityMapper.DimensionPermissionDefinition definition,
        AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedDimension dimension = findDimension(previous.model(), command.target())
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        ManagedRole owner = definition == null ? roles.stream().filter(role -> role.dimensionPermissions().stream()
            .anyMatch(value -> value.asslId().equals(command.target().last().id())
                && value.dimensionUsageId() == null && value.dimensionId().equals(dimension.id()))).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported)
            : roleByAsslId(roles, definition.roleId());
        ManagedDimensionPermission stored = owner.dimensionPermissions().stream()
            .filter(value -> value.asslId().equals(command.target().last().id())
                && value.dimensionUsageId() == null && value.dimensionId().equals(dimension.id()))
            .findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedDimensionPermission> permissions = new ArrayList<>(owner.dimensionPermissions());
        if (stored != null) permissions.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            if (definition == null || definition.cubeScoped()
                || !definition.id().equals(command.target().last().id())) throw unsupported();
            permissions.add(mapDatabaseDimensionPermission(definition, objectId,
                stored == null ? 0 : oldVersion + 1, stored, dimension));
        } else if (stored == null) throw unsupported();
        ManagedRole changed = new ManagedRole(owner.id(), owner.databaseId(), owner.asslId(), owner.name(),
            owner.definitionVersion() + 1, owner.members(), owner.databasePermission(), owner.cubePermissions(),
            permissions);
        replaceRole(roles, owner, changed);
        securityCandidate(previous, roles, objectId, "DimensionPermission", oldVersion,
            stored == null ? 0 : oldVersion + 1, securityReferences(changed));
    }

    private ManagedCubePermission mapCubePermission(AsslSecurityMapper.CubePermissionDefinition definition,
        UUID permissionId, long version, ManagedCubePermission stored, ManagedCube cube, ManagedModel model) {
        Map<String, ManagedDimensionPermission> oldDimensions = index(
            stored == null ? List.of() : stored.dimensions(), ManagedDimensionPermission::asslId);
        List<ManagedDimensionPermission> dimensions = new ArrayList<>();
        for (AsslSecurityMapper.DimensionPermissionDefinition mapped : definition.dimensions()) {
            if (!mapped.cubeScoped()) throw unsupported();
            List<ManagedDimensionUsage> usages = cube.measureGroups().stream()
                .flatMap(group -> group.dimensionUsages().stream())
                .filter(usage -> usage.asslId().equals(mapped.dimensionId())).toList();
            if (usages.isEmpty()) throw unsupported();
            ManagedDimensionUsage representative = usages.get(0);
            if (usages.stream().anyMatch(value -> !value.dimensionId().equals(representative.dimensionId())
                || !value.name().equals(representative.name()))) throw unsupported();
            ManagedDimensionPermission old = oldDimensions.get(mapped.id());
            ManagedDimensionUsage usage = old == null
                ? usages.stream().min(Comparator.comparing(ManagedDimensionUsage::id)).orElseThrow()
                : usages.stream().filter(value -> value.id().equals(old.dimensionUsageId()))
                    .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            if (old != null && !old.dimensionId().equals(usage.dimensionId())) throw unsupported();
            ManagedDimension dimension = model.dimensions().stream()
                .filter(value -> value.id().equals(usage.dimensionId())).findFirst()
                .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            Map<String, ManagedAttributePermission> oldAttributes = index(old == null ? List.of()
                : old.attributes(), ManagedAttributePermission::asslId);
            List<ManagedAttributePermission> attributes = new ArrayList<>();
            for (AsslSecurityMapper.AttributePermissionDefinition attribute : mapped.attributes()) {
                ManagedDimensionAttribute target = dimension.attributes().stream()
                    .filter(value -> value.asslId().equals(attribute.attributeId())).findFirst()
                    .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
                ManagedAttributePermission oldAttribute = oldAttributes.get(attribute.id());
                var value = new ManagedAttributePermission(oldAttribute == null ? nextId() : oldAttribute.id(),
                    attribute.id(), attribute.name(), oldAttribute == null ? 0 : oldAttribute.definitionVersion() + 1,
                    target.id(), attribute.read(), attribute.allowedSet(), attribute.deniedSet(),
                    attribute.visualTotals());
                attributes.add(value.bind(usage.name(), target.name()));
            }
            dimensions.add(new ManagedDimensionPermission(old == null ? nextId() : old.id(), mapped.id(),
                mapped.name(), old == null ? 0 : old.definitionVersion() + 1, dimension.id(), usage.id(),
                mapped.read(), attributes));
        }
        return new ManagedCubePermission(permissionId, definition.id(), definition.name(), version,
            cube.id(), definition.read(), dimensions);
    }

    private void securityCandidate(MutationRequest.Aggregate previous, List<ManagedRole> roles,
        UUID objectId, String objectType, long oldVersion, long newVersion) {
        securityCandidate(previous, roles, objectId, objectType, oldVersion, newVersion, List.of());
    }
    private void securityCandidate(MutationRequest.Aggregate previous, List<ManagedRole> roles,
        UUID objectId, String objectType, long oldVersion, long newVersion,
        List<MetadataReference> references) {
        candidate = candidate(Optional.of(new MutationRequest.Aggregate(previous.model(), roles,
            previous.credentials())), objectId, objectType, oldVersion, newVersion,
            Set.of(MetadataChangeKind.SECURITY), references);
    }
    private static ManagedRole roleByAsslId(List<ManagedRole> roles, String id) {
        return roles.stream().filter(role -> role.asslId().equals(id)).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
    }
    private static ManagedRole withDatabasePermission(ManagedRole role,
        Optional<ManagedDatabasePermission> permission) {
        return new ManagedRole(role.id(), role.databaseId(), role.asslId(), role.name(),
            role.definitionVersion() + 1, role.members(), permission, role.cubePermissions(),
            role.dimensionPermissions());
    }
    private static void replaceRole(List<ManagedRole> roles, ManagedRole previous, ManagedRole replacement) {
        roles.remove(previous); roles.add(replacement);
    }

    private void mutateDataSourceView(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        String asslId = value.target().last().id();
        ManagedDataSourceView stored = model.dataSourceViews().stream()
            .filter(view -> view.asslId().equals(asslId)).findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedDataSourceView> views = new ArrayList<>(model.dataSourceViews());
        List<MetadataReference> references = List.of();
        if (stored != null) views.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            long version = stored == null ? 0 : oldVersion + 1;
            ManagedDataSourceView mapped;
            try {
                mapped = new DataSourceViewDefinitionMapper().map(model.database().id(), objectId,
                    definition(value), version, model.sources());
            } catch (AsslParseException fault) {
                throw fault;
            } catch (IllegalArgumentException invalid) {
                throw unsupported();
            }
            if (!mapped.asslId().equals(asslId)) throw unsupported();
            views.add(mapped);
            references = List.of(new MetadataReference(mapped.id(), "DataSourceView",
                mapped.dataSourceId(), "DataSource"));
        } else if (stored == null) throw unsupported();
        ManagedModel changed = new ManagedModel(model.database(), model.sources(), views,
            model.dimensions(), model.cubes());
        candidate = candidate(Optional.of(replaceModel(previous, changed)), objectId, "DataSourceView",
            oldVersion, stored == null ? 0 : oldVersion + 1,
            Set.of(MetadataChangeKind.BINDING), references);
    }

    private void mutateDimension(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        String asslId = value.target().last().id();
        ManagedDimension stored = model.dimensions().stream()
            .filter(dimension -> dimension.asslId().equals(asslId)).findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedDimension> dimensions = new ArrayList<>(model.dimensions());
        List<MetadataReference> references = List.of();
        if (stored != null) dimensions.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            AsslElement input = definition(value);
            boolean scalarOnly = value instanceof AsslCommand.Alter alter
                && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties && stored != null
                && singleOptional(input, "Attributes").isEmpty() && singleOptional(input, "Hierarchies").isEmpty();
            ManagedDimension mapped;
            if (scalarOnly) {
                requireShape(input, "Dimension", Set.of("ID", "Name", "DataSourceViewID", "DimensionPermissions"));
                String view = optional(input, "DataSourceViewID").orElseGet(() -> model.dataSourceViews().stream()
                    .filter(item -> item.id().equals(stored.dataSourceViewId())).map(ManagedDataSourceView::asslId)
                    .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported));
                if (model.dataSourceViews().stream().noneMatch(item -> item.id().equals(stored.dataSourceViewId())
                    && item.asslId().equals(view))) throw unsupported();
                mapped = new ManagedDimension(objectId, stored.databaseId(), required(input, "ID"),
                    optional(input, "Name").orElse(stored.name()), stored.dataSourceViewId(), stored.relationId(),
                    stored.keyColumn(), oldVersion + 1, stored.attributes(), stored.hierarchies());
            } else {
                mapped = mapDimension(input, model, objectId, stored == null ? 0 : oldVersion + 1, stored);
            }
            if (!mapped.asslId().equals(asslId)) throw unsupported();
            dimensions.add(mapped);
            references = List.of(new MetadataReference(mapped.id(), "Dimension",
                mapped.dataSourceViewId(), "DataSourceView"));
        } else if (stored == null) throw unsupported();
        ManagedModel changed = new ManagedModel(model.database(), model.sources(), model.dataSourceViews(),
            dimensions, model.cubes());
        boolean propertiesOnly = value instanceof AsslCommand.Alter alter
            && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties;
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        if (!propertiesOnly || (action != AsslCommandDispatcher.Action.DELETED
            && singleOptional(definition(value), "DimensionPermissions").isPresent())) {
            roles.replaceAll(role -> withoutDimensionPermissions(role, objectId));
            if (action != AsslCommandDispatcher.Action.DELETED)
                mapDimensionPermissions(definition(value), changed, index(previous.roles(), ManagedRole::asslId), roles);
        }
        MutationRequest.Aggregate replacement = normalizedSecurity(previous, changed, roles);
        EnumSet<MetadataChangeKind> kinds = EnumSet.of(MetadataChangeKind.SEMANTIC);
        if (!previous.roles().equals(replacement.roles())) kinds.add(MetadataChangeKind.SECURITY);
        candidate = candidate(Optional.of(replacement), objectId, "Dimension",
            oldVersion, stored == null ? 0 : oldVersion + 1,
            kinds, references);
    }

    private ManagedDimension mapDimension(AsslElement definition, ManagedModel model, UUID dimensionId,
        long version, ManagedDimension stored) {
        requireShape(definition, "Dimension", Set.of(
            "ID", "Name", "DataSourceViewID", "Attributes", "Hierarchies", "DimensionPermissions"));
        String id = required(definition, "ID");
        String name = optional(definition, "Name").orElse(id);
        String viewId = required(definition, "DataSourceViewID");
        ManagedDataSourceView view = model.dataSourceViews().stream()
            .filter(value -> value.asslId().equals(viewId)).findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        Map<String, ManagedDimensionAttribute> oldAttributes = index(
            stored == null ? List.of() : stored.attributes(), ManagedDimensionAttribute::asslId);
        List<ManagedDimensionAttribute> attributes = new ArrayList<>();
        for (AsslElement element : collection(definition, "Attributes", "Attribute")) {
            requireShape(element, "Attribute", Set.of("ID", "Name", "KeyColumns", "NameColumn"));
            String attributeId = required(element, "ID");
            ManagedDimensionAttribute old = oldAttributes.get(attributeId);
            UUID stableId = old == null ? nextId() : old.id();
            AsslElement key = singleton(singleton(element, "KeyColumns"), "KeyColumn");
            requireShape(key, "KeyColumn", Set.of("DataType", "Source"));
            ColumnBinding keyBinding = binding(view, stableId, attributeId, ColumnBinding.Usage.KEY,
                singleton(key, "Source"));
            AsslElement nameColumn = singleOptional(element, "NameColumn").orElse(null);
            String nameBinding = null;
            String nameColumnDataType = null;
            if (nameColumn != null) {
                requireShape(nameColumn, "NameColumn", Set.of("DataType", "Source"));
                ColumnBinding nameSource = binding(view, stableId, attributeId, ColumnBinding.Usage.LEVEL,
                    singleton(nameColumn, "Source"));
                if (!nameSource.relationId().equals(keyBinding.relationId())) throw unsupported();
                nameBinding = nameSource.column();
                nameColumnDataType = optional(nameColumn, "DataType").orElse(null);
                if (nameColumnDataType != null && !ManagedDimensionAttribute.supportsNameColumnDataType(nameColumnDataType))
                    throw unsupported();
            }
            attributes.add(new ManagedDimensionAttribute(stableId, dimensionId, attributeId,
                optional(element, "Name").orElse(attributeId), keyBinding.relationId(), keyBinding.column(),
                nameBinding, required(key, "DataType"), nameColumnDataType));
        }
        if (attributes.isEmpty()) throw unsupported();
        Map<String, ManagedDimensionAttribute> byAsslId = index(attributes, ManagedDimensionAttribute::asslId);
        Map<String, ManagedHierarchy> oldHierarchies = index(
            stored == null ? List.of() : stored.hierarchies(), ManagedHierarchy::asslId);
        List<ManagedHierarchy> hierarchies = new ArrayList<>();
        for (AsslElement element : collectionOptional(definition, "Hierarchies", "Hierarchy")) {
            requireShape(element, "Hierarchy", Set.of("ID", "Name", "AllMemberName", "Levels"));
            String hierarchyId = required(element, "ID");
            ManagedHierarchy old = oldHierarchies.get(hierarchyId);
            UUID stableId = old == null ? nextId() : old.id();
            Map<String, ManagedLevel> oldLevels = index(old == null ? List.of() : old.levels(), ManagedLevel::asslId);
            List<ManagedLevel> levels = new ArrayList<>();
            int ordinal = 0;
            for (AsslElement level : collection(element, "Levels", "Level")) {
                requireShape(level, "Level", Set.of("ID", "Name", "SourceAttributeID"));
                String levelId = required(level, "ID");
                ManagedLevel previous = oldLevels.get(levelId);
                ManagedDimensionAttribute attribute = byAsslId.get(required(level, "SourceAttributeID"));
                if (attribute == null) throw unsupported();
                levels.add(new ManagedLevel(previous == null ? nextId() : previous.id(), stableId, levelId,
                    optional(level, "Name").orElse(levelId), attribute.id(), ordinal++));
            }
            hierarchies.add(new ManagedHierarchy(stableId, dimensionId, hierarchyId,
                optional(element, "Name").orElse(hierarchyId), singleOptional(element, "AllMemberName").isPresent(), levels,
                singleOptional(element, "AllMemberName").map(AsslElement::text).orElse(null)));
        }
        ManagedDimensionAttribute key = attributes.get(0);
        return new ManagedDimension(dimensionId, model.database().id(), id, name, view.id(),
            key.relationId(), key.keyColumn(), version, attributes, hierarchies);
    }

    private void mutateCube(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        String asslId = value.target().last().id();
        ManagedCube stored = model.cubes().stream().filter(cube -> cube.asslId().equals(asslId))
            .findFirst().orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedCube> cubes = new ArrayList<>(model.cubes());
        if (stored != null) cubes.remove(stored);
        List<MetadataReference> references = List.of();
        if (action != AsslCommandDispatcher.Action.DELETED) {
            ManagedCube mapped = mapCube(definition(value), model, objectId,
                stored == null ? 0 : oldVersion + 1, stored);
            if (!mapped.asslId().equals(asslId)) throw unsupported();
            cubes.add(mapped);
            references = cubeReferences(mapped);
        } else if (stored == null) throw unsupported();
        ManagedModel changed = new ManagedModel(model.database(), model.sources(), model.dataSourceViews(),
            model.dimensions(), cubes);
        boolean propertiesOnly = value instanceof AsslCommand.Alter alter
            && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties;
        List<ManagedRole> roles = new ArrayList<>(previous.roles());
        if (!propertiesOnly || (action != AsslCommandDispatcher.Action.DELETED
            && singleOptional(definition(value), "CubePermissions").isPresent())) {
            roles.replaceAll(role -> withoutCubePermissions(role, objectId));
            if (action != AsslCommandDispatcher.Action.DELETED)
                mapCubePermissions(definition(value), changed, index(previous.roles(), ManagedRole::asslId), roles);
        }
        MutationRequest.Aggregate replacement = normalizedSecurity(previous, changed, roles);
        EnumSet<MetadataChangeKind> kinds = propertiesOnly
            ? EnumSet.of(MetadataChangeKind.PRESENTATION)
            : EnumSet.of(MetadataChangeKind.SEMANTIC, MetadataChangeKind.BINDING);
        if (!previous.roles().equals(replacement.roles())) kinds.add(MetadataChangeKind.SECURITY);
        candidate = candidate(Optional.of(replacement), objectId, "Cube", oldVersion,
            stored == null ? 0 : oldVersion + 1, kinds, references);
    }

    private static MutationRequest.Aggregate normalizedSecurity(MutationRequest.Aggregate previous,
        ManagedModel changed, List<ManagedRole> roles) {
        var proposed = new MutationRequest.Aggregate(changed, roles, previous.credentials());
        var normalized = ManagedAggregateVersioning.normalize(proposed, Optional.of(previous));
        Map<UUID, ManagedRole> byId = new HashMap<>();
        normalized.roles().forEach(role -> byId.put(role.id(), role));
        List<ManagedRole> ordered = previous.roles().stream().map(role -> Objects.requireNonNull(byId.get(role.id()))).toList();
        return new MutationRequest.Aggregate(changed, ordered, previous.credentials());
    }

    private static ManagedRole withoutCubePermissions(ManagedRole role, UUID cubeId) {
        var retained = role.cubePermissions().stream().filter(permission -> !permission.cubeId().equals(cubeId)).toList();
        return retained.size() == role.cubePermissions().size() ? role : new ManagedRole(role.id(), role.databaseId(),
            role.asslId(), role.name(), role.definitionVersion(), role.members(), role.databasePermission(), retained,
            role.dimensionPermissions());
    }

    private static ManagedRole withoutDimensionPermissions(ManagedRole role, UUID dimensionId) {
        var retained = role.dimensionPermissions().stream()
            .filter(permission -> !permission.dimensionId().equals(dimensionId)).toList();
        return retained.size() == role.dimensionPermissions().size() ? role : new ManagedRole(role.id(), role.databaseId(),
            role.asslId(), role.name(), role.definitionVersion(), role.members(), role.databasePermission(),
            role.cubePermissions(), retained);
    }

    private ManagedCube mapCube(AsslElement definition, ManagedModel model, UUID cubeId,
        long version, ManagedCube stored) {
        requireShape(definition, "Cube", Set.of(
            "ID", "Name", "DataSourceViewID", "Dimensions", "MeasureGroups", "CubePermissions"));
        String id = required(definition, "ID");
        String name = optional(definition, "Name").orElse(id);
        String requestedView = optional(definition, "DataSourceViewID")
            .orElseGet(() -> stored == null ? throwUnsupported() : model.dataSourceViews().stream()
                .filter(value -> value.id().equals(stored.dataSourceViewId()))
                .map(ManagedDataSourceView::asslId).findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported));
        ManagedDataSourceView view = model.dataSourceViews().stream()
            .filter(value -> value.asslId().equals(requestedView))
            .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        if (command instanceof AsslCommand.Alter alter
            && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties && stored != null) {
            return new ManagedCube(cubeId, model.database().id(), id, name, view.id(), version,
                stored.measureGroups());
        }
        Map<String, ManagedDimension> modelDimensions = index(model.dimensions(), ManagedDimension::asslId);
        Map<String, CubeDimensionSpec> cubeDimensions = new HashMap<>();
        for (AsslElement element : collectionOptional(definition, "Dimensions", "Dimension")) {
            requireShape(element, "Dimension", Set.of("ID", "Name", "DimensionID"));
            ManagedDimension dimension = modelDimensions.get(required(element, "DimensionID"));
            String dimensionId = required(element, "ID");
            if (dimension == null || cubeDimensions.put(dimensionId,
                new CubeDimensionSpec(dimension, optional(element, "Name").orElse(dimensionId))) != null) throw unsupported();
        }
        Map<String, ManagedMeasureGroup> oldGroups = index(
            stored == null ? List.of() : stored.measureGroups(), ManagedMeasureGroup::asslId);
        List<ManagedMeasureGroup> groups = new ArrayList<>();
        for (AsslElement group : collectionOptional(definition, "MeasureGroups", "MeasureGroup")) {
            requireShape(group, "MeasureGroup", Set.of("ID", "Name", "Measures", "Dimensions", "Source"));
            String groupId = required(group, "ID");
            ManagedMeasureGroup old = oldGroups.get(groupId);
            UUID stableId = old == null ? nextId() : old.id();
            groups.add(mapMeasureGroup(group, stableId, old == null ? 0 : old.definitionVersion() + 1,
                old, model, view, cubeDimensions, cubeId));
        }
        return new ManagedCube(cubeId, model.database().id(), id, name, view.id(), version, groups);
    }

    private void mutateMeasureGroup(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        ManagedCube cube = findCube(model, value.target()).orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        ManagedMeasureGroup stored = findMeasureGroup(model, value.target()).orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = stored == null ? 0 : stored.definitionVersion();
        List<ManagedMeasureGroup> groups = new ArrayList<>(cube.measureGroups());
        if (stored != null) groups.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            ManagedDataSourceView view = model.dataSourceViews().stream()
                .filter(candidate -> candidate.id().equals(cube.dataSourceViewId())).findFirst()
                .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            Map<String, CubeDimensionSpec> dimensions = new HashMap<>();
            for (var dimension : model.dimensions()) dimensions.put(dimension.asslId(), new CubeDimensionSpec(dimension, dimension.name()));
            Map<String, CubeDimensionSpec> usages = new HashMap<>();
            for (var group : cube.measureGroups()) for (var usage : group.dimensionUsages()) {
                var dimension = model.dimensions().stream().filter(d -> d.id().equals(usage.dimensionId()))
                    .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
                var spec = new CubeDimensionSpec(dimension, usage.name());
                var previousSpec = usages.putIfAbsent(usage.asslId(), spec);
                if (previousSpec != null && (!previousSpec.dimension().id().equals(dimension.id())
                    || !previousSpec.name().equals(spec.name()))) throw unsupported();
                dimensions.put(usage.asslId(), spec);
            }
            AsslElement definition = definition(value);
            requireShape(definition, "MeasureGroup", Set.of("ID", "Name", "Measures", "Dimensions", "Source"));
            ManagedMeasureGroup mapped = mapMeasureGroup(definition, objectId,
                stored == null ? 0 : oldVersion + 1, stored, model, view, dimensions, cube.id());
            if (!mapped.asslId().equals(value.target().last().id())) throw unsupported();
            groups.add(mapped);
        } else if (stored == null) throw unsupported();
        ManagedCube changedCube = new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(),
            cube.dataSourceViewId(), cube.definitionVersion() + 1, groups);
        ManagedModel changed = replaceCube(model, cube, changedCube);
        candidate = candidate(Optional.of(replaceModel(previous, changed)), objectId, "MeasureGroup",
            oldVersion, stored == null ? 0 : oldVersion + 1,
            Set.of(MetadataChangeKind.SEMANTIC, MetadataChangeKind.BINDING), cubeReferences(changedCube));
    }

    private void mutateMeasure(AsslCommand value, AsslCommandDispatcher.Action action) {
        MutationRequest.Aggregate previous = current.orElseThrow();
        ManagedModel model = previous.model();
        ManagedCube cube = findCube(model, value.target()).orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        ManagedMeasureGroup group = findMeasureGroup(model, value.target())
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        ManagedMeasure stored = findMeasure(model, value.target()).orElse(null);
        UUID objectId = stored == null ? nextId() : stored.id();
        long oldVersion = group.definitionVersion();
        List<ManagedMeasure> measures = new ArrayList<>(group.measures());
        if (stored != null) measures.remove(stored);
        if (action != AsslCommandDispatcher.Action.DELETED) {
            ManagedDataSourceView view = model.dataSourceViews().stream()
                .filter(candidate -> candidate.id().equals(group.dataSourceViewId())).findFirst()
                .orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            ManagedMeasure mapped = mapIndependentMeasure(value, objectId, stored, group, view);
            if (!mapped.asslId().equals(value.target().last().id())) throw unsupported();
            measures.add(mapped);
        } else if (stored == null) throw unsupported();
        ManagedMeasureGroup changedGroup = new ManagedMeasureGroup(group.id(), group.cubeId(), group.asslId(),
            group.name(), group.dataSourceId(), group.dataSourceViewId(), group.factRelationId(),
            group.grainColumn(), group.definitionVersion() + 1, measures, group.dimensionUsages());
        List<ManagedMeasureGroup> groups = new ArrayList<>(cube.measureGroups());
        groups.remove(group); groups.add(changedGroup);
        ManagedCube changedCube = new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(),
            cube.dataSourceViewId(), cube.definitionVersion() + 1, groups);
        ManagedModel changed = replaceCube(model, cube, changedCube);
        candidate = candidate(Optional.of(replaceModel(previous, changed)), objectId, "Measure", oldVersion,
            changedGroup.definitionVersion(), MetadataChangeKind.SEMANTIC);
    }

    private ManagedMeasure mapIndependentMeasure(AsslCommand value, UUID measureId, ManagedMeasure stored,
        ManagedMeasureGroup group, ManagedDataSourceView view) {
        AsslElement definition = definition(value);
        requireShape(definition, "Measure",
            Set.of("ID", "Name", "AggregateFunction", "DataType", "FormatString", "Source"));
        String id = required(definition, "ID");
        if (value instanceof AsslCommand.Alter alter
            && alter.objectExpansion() == AsslCommand.ObjectExpansion.ObjectProperties && stored != null) {
            return new ManagedMeasure(measureId, group.id(), id,
                optional(definition, "Name").orElse(stored.name()), stored.relationId(), stored.column(),
                stored.aggregator(), stored.dataType(), optional(definition, "FormatString").orElse(stored.formatString()));
        }
        ColumnBinding binding = binding(view, measureId, id, ColumnBinding.Usage.MEASURE,
            singleton(definition, "Source"));
        if (!binding.relationId().equals(group.factRelationId())) throw unsupported();
        return new ManagedMeasure(measureId, group.id(), id, optional(definition, "Name").orElse(id),
            group.factRelationId(), binding.column(), aggregate(required(definition, "AggregateFunction")),
            dataType(required(definition, "DataType")), optional(definition, "FormatString").orElse(null));
    }

    private static Optional<ManagedCube> findCube(ManagedModel model, AsslObjectPath path) {
        String id = segment(path, AsslObjectType.CUBE);
        return model.cubes().stream().filter(value -> value.asslId().equals(id)).findFirst();
    }
    private static Optional<ManagedDimension> findDimension(ManagedModel model, AsslObjectPath path) {
        String id = segment(path, AsslObjectType.DIMENSION);
        return model.dimensions().stream().filter(value -> value.asslId().equals(id)).findFirst();
    }
    private static Optional<ManagedMeasureGroup> findMeasureGroup(ManagedModel model, AsslObjectPath path) {
        String id = segment(path, AsslObjectType.MEASURE_GROUP);
        return findCube(model, path).flatMap(cube -> cube.measureGroups().stream()
            .filter(value -> value.asslId().equals(id)).findFirst());
    }
    private static Optional<ManagedMeasure> findMeasure(ManagedModel model, AsslObjectPath path) {
        String id = segment(path, AsslObjectType.MEASURE);
        return findMeasureGroup(model, path).flatMap(group -> group.measures().stream()
            .filter(value -> value.asslId().equals(id)).findFirst());
    }
    private static String segment(AsslObjectPath path, AsslObjectType type) {
        return path.segments().stream().filter(value -> value.type() == type).map(AsslObjectPath.Segment::id)
            .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
    }
    private static ManagedModel replaceCube(ManagedModel model, ManagedCube previous, ManagedCube replacement) {
        List<ManagedCube> cubes = new ArrayList<>(model.cubes());
        cubes.remove(previous); cubes.add(replacement);
        return new ManagedModel(model.database(), model.sources(), model.dataSourceViews(), model.dimensions(), cubes);
    }

    private record CubeDimensionSpec(ManagedDimension dimension, String name) { }
    private ManagedMeasureGroup mapMeasureGroup(AsslElement definition, UUID groupId, long version,
        ManagedMeasureGroup stored, ManagedModel model, ManagedDataSourceView view,
        Map<String, CubeDimensionSpec> dimensions,
        UUID cubeId) {
        AsslElement source = singleton(definition, "Source");
        requireShape(source, "Source", Set.of("DataSourceID", "DataSourceViewID", "TableID"));
        if (!view.asslId().equals(required(source, "DataSourceViewID"))) throw unsupported();
        String sourceId = required(source, "DataSourceID");
        if (!sourceId.equals(model.sources().stream()
            .filter(value -> value.id().equals(view.dataSourceId())).findFirst()
            .orElseThrow(ManagedAsslAggregateTransaction::unsupported).asslId())) throw unsupported();
        ManagedRelation fact = view.relations().stream()
            .filter(value -> value.asslId().equals(required(source, "TableID")))
            .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        String grain = view.primaryKeys().stream().filter(key -> key.relationId().equals(fact.id()))
            .map(LogicalPrimaryKey::column).findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
        Map<String, ManagedMeasure> oldMeasures = index(stored == null ? List.of() : stored.measures(), ManagedMeasure::asslId);
        List<ManagedMeasure> measures = new ArrayList<>();
        for (AsslElement measure : collectionOptional(definition, "Measures", "Measure")) {
            requireShape(measure, "Measure", Set.of("ID", "Name", "AggregateFunction", "DataType", "FormatString", "Source"));
            String measureId = required(measure, "ID");
            ManagedMeasure old = oldMeasures.get(measureId);
            UUID stableId = old == null ? nextId() : old.id();
            ColumnBinding binding = binding(view, stableId, measureId, ColumnBinding.Usage.MEASURE,
                singleton(measure, "Source"));
            if (!binding.relationId().equals(fact.id())) throw unsupported();
            measures.add(new ManagedMeasure(stableId, groupId, measureId,
                optional(measure, "Name").orElse(measureId), fact.id(), binding.column(),
                aggregate(required(measure, "AggregateFunction")), dataType(required(measure, "DataType")),
                optional(measure, "FormatString").orElse(null)));
        }
        Map<String, ManagedDimensionUsage> oldUsages = index(stored == null ? List.of() : stored.dimensionUsages(),
            ManagedDimensionUsage::asslId);
        List<ManagedDimensionUsage> usages = new ArrayList<>();
        for (AsslElement dimension : collectionOptional(definition, "Dimensions", "Dimension")) {
            requireShape(dimension, "Dimension", Set.of("CubeDimensionID", "Attributes"));
            String dimensionId = required(dimension, "CubeDimensionID");
            CubeDimensionSpec spec = dimensions.get(dimensionId);
            if (spec == null) throw unsupported();
            ManagedDimension target = spec.dimension();
            AsslElement attribute = singleton(singleton(dimension, "Attributes"), "Attribute");
            requireShape(attribute, "Attribute", Set.of("AttributeID", "KeyColumns"));
            ManagedDimensionAttribute selectedAttribute = target.attributes().stream()
                .filter(value -> value.asslId().equals(required(attribute, "AttributeID")))
                .findFirst().orElseThrow(ManagedAsslAggregateTransaction::unsupported);
            AsslElement key = singleton(singleton(attribute, "KeyColumns"), "KeyColumn");
            requireShape(key, "KeyColumn", Set.of("Source"));
            ColumnBinding binding = binding(view, groupId, dimensionId, ColumnBinding.Usage.KEY,
                singleton(key, "Source"));
            if (!binding.relationId().equals(fact.id())) throw unsupported();
            ManagedDimensionUsage old = oldUsages.get(dimensionId);
            if (old != null && !old.dimensionId().equals(target.id())) throw unsupported();
            usages.add(new ManagedDimensionUsage(old == null ? nextId() : old.id(), groupId,
                target.id(), dimensionId, spec.name(), binding.column(), selectedAttribute.id()));
        }
        return new ManagedMeasureGroup(groupId, cubeId, required(definition, "ID"),
            optional(definition, "Name").orElse(required(definition, "ID")), view.dataSourceId(), view.id(),
            fact.id(), grain, version, measures, usages);
    }

    private static String aggregate(String value) {
        return switch (value) {
        case "Sum" -> "sum";
        case "Count" -> "count";
        case "Min" -> "min";
        case "Max" -> "max";
        case "AverageOfChildren", "Average" -> "avg";
        case "DistinctCount" -> "distinct-count";
        default -> throw unsupported();
        };
    }
    private static String dataType(String value) {
        return switch (value) {
        case "String" -> "String";
        case "Integer", "BigInt", "SmallInt", "TinyInt", "UnsignedInt" -> "Integer";
        case "Currency", "Decimal", "Double", "Single", "Numeric" -> "Numeric";
        default -> throw unsupported();
        };
    }
    private static List<MetadataReference> cubeReferences(ManagedCube cube) {
        List<MetadataReference> result = new ArrayList<>();
        result.add(new MetadataReference(cube.id(), "Cube", cube.dataSourceViewId(), "DataSourceView"));
        for (ManagedMeasureGroup group : cube.measureGroups()) {
            result.add(new MetadataReference(group.id(), "MeasureGroup", group.dataSourceId(), "DataSource"));
            result.add(new MetadataReference(group.id(), "MeasureGroup", group.dataSourceViewId(), "DataSourceView"));
            for (ManagedDimensionUsage usage : group.dimensionUsages())
                result.add(new MetadataReference(usage.id(), "DimensionUsage", usage.dimensionId(), "Dimension"));
        }
        return result;
    }
    private static List<MetadataReference> aggregateReferences(MutationRequest.Aggregate aggregate) {
        List<MetadataReference> result = new ArrayList<>();
        for (ManagedDataSourceView view : aggregate.model().dataSourceViews())
            result.add(new MetadataReference(view.id(), "DataSourceView", view.dataSourceId(), "DataSource"));
        for (ManagedDimension dimension : aggregate.model().dimensions())
            result.add(new MetadataReference(dimension.id(), "Dimension",
                dimension.dataSourceViewId(), "DataSourceView"));
        aggregate.model().cubes().forEach(cube -> result.addAll(cubeReferences(cube)));
        aggregate.roles().forEach(role -> result.addAll(securityReferences(role)));
        return List.copyOf(result);
    }
    private static List<MetadataReference> securityReferences(ManagedRole role) {
        List<MetadataReference> result = new ArrayList<>();
        role.databasePermission().ifPresent(permission -> result.add(new MetadataReference(
            permission.id(), "DatabasePermission", role.id(), "Role")));
        for (ManagedCubePermission cube : role.cubePermissions()) {
            result.add(new MetadataReference(cube.id(), "CubePermission", role.id(), "Role"));
            result.add(new MetadataReference(cube.id(), "CubePermission", cube.cubeId(), "Cube"));
            cube.dimensions().forEach(permission -> addDimensionPermissionReferences(result, role, permission));
        }
        role.dimensionPermissions().forEach(permission -> addDimensionPermissionReferences(result, role, permission));
        return List.copyOf(result);
    }
    private static void addDimensionPermissionReferences(List<MetadataReference> result, ManagedRole role,
        ManagedDimensionPermission permission) {
        result.add(new MetadataReference(permission.id(), "DimensionPermission", role.id(), "Role"));
        result.add(new MetadataReference(permission.id(), "DimensionPermission",
            permission.dimensionId(), "Dimension"));
        for (ManagedAttributePermission attribute : permission.attributes()) {
            result.add(new MetadataReference(attribute.id(), "AttributePermission",
                permission.id(), "DimensionPermission"));
            result.add(new MetadataReference(attribute.id(), "AttributePermission",
                attribute.attributeId(), "DimensionAttribute"));
        }
    }

    private static ColumnBinding binding(ManagedDataSourceView view, UUID stableId, String objectId,
        ColumnBinding.Usage usage, AsslElement source) {
        try {
            return new DataSourceViewDefinitionMapper().mapBinding(stableId, objectId, usage, source, view);
        } catch (IllegalArgumentException invalid) {
            throw unsupported();
        }
    }

    private static <T> Map<String, T> index(List<T> values, java.util.function.Function<T, String> key) {
        Map<String, T> result = new HashMap<>();
        for (T value : values) if (result.put(key.apply(value), value) != null) throw unsupported();
        return result;
    }
    private static List<AsslElement> collection(AsslElement parent, String wrapper, String child) {
        AsslElement container = singleton(parent, wrapper);
        List<AsslElement> values = container.children().stream()
            .filter(value -> child.equals(value.name().getLocalPart())).toList();
        if (values.size() != container.children().size() || values.isEmpty()) throw unsupported();
        return values;
    }
    private static List<AsslElement> collectionOptional(AsslElement parent, String wrapper, String child) {
        Optional<AsslElement> container = singleOptional(parent, wrapper);
        if (container.isEmpty()) return List.of();
        List<AsslElement> values = container.orElseThrow().children().stream()
            .filter(value -> child.equals(value.name().getLocalPart())).toList();
        if (values.size() != container.orElseThrow().children().size()) throw unsupported();
        return values;
    }
    private static AsslElement singleton(AsslElement parent, String name) {
        return singleOptional(parent, name).orElseThrow(ManagedAsslAggregateTransaction::unsupported);
    }
    private static Optional<AsslElement> singleOptional(AsslElement parent, String name) {
        List<AsslElement> values = parent.children().stream()
            .filter(child -> name.equals(child.name().getLocalPart())).toList();
        if (values.size() > 1) throw unsupported();
        return values.stream().findFirst();
    }
    private static boolean containsSecurity(AsslElement definition) {
        return definition.children().stream().anyMatch(child ->
                Set.of("Roles", "DatabasePermissions").contains(child.name().getLocalPart()))
            || collectionOptional(definition, "Dimensions", "Dimension").stream().anyMatch(dimension ->
                !collectionOptional(dimension, "DimensionPermissions", "DimensionPermission").isEmpty())
            || collectionOptional(definition, "Cubes", "Cube").stream().anyMatch(cube ->
                !collectionOptional(cube, "CubePermissions", "CubePermission").isEmpty());
    }
    private static void requireShape(AsslElement element, String name, Set<String> allowedChildren) {
        if (!AsslCommandParser.ENGINE_NAMESPACE.equals(element.name().getNamespaceURI())
            || !name.equals(element.name().getLocalPart()) || !element.text().isBlank()
            || element.children().stream().anyMatch(child ->
                !AsslCommandParser.ENGINE_NAMESPACE.equals(child.name().getNamespaceURI())
                    || !allowedChildren.contains(child.name().getLocalPart()))) throw unsupported();
    }

    private static MutationRequest.Aggregate replaceModel(MutationRequest.Aggregate aggregate,
        ManagedModel model) {
        return new MutationRequest.Aggregate(model, aggregate.roles(), aggregate.credentials());
    }
    private static MutationRequest.Candidate candidate(Optional<MutationRequest.Aggregate> aggregate,
        UUID id, String type, long oldVersion, long newVersion, MetadataChangeKind kind) {
        return candidate(aggregate, id, type, oldVersion, newVersion, Set.of(kind), List.of());
    }
    private static MutationRequest.Candidate candidate(Optional<MutationRequest.Aggregate> aggregate,
        UUID id, String type, long oldVersion, long newVersion, Set<MetadataChangeKind> kinds,
        List<MetadataReference> references) {
        return new MutationRequest.Candidate(aggregate, new MutationRequest.ObjectChange(id, type,
            oldVersion, newVersion, kinds, references));
    }
    private static AsslElement definition(AsslCommand value) {
        return value instanceof AsslCommand.Create create ? create.definition()
            : value instanceof AsslCommand.Alter alter ? alter.definition() : throwUnsupported();
    }
    private static String required(AsslElement definition, String name) {
        return optional(definition, name).filter(value -> !value.isBlank()).orElseThrow(
            ManagedAsslAggregateTransaction::unsupported);
    }
    private static Optional<String> optional(AsslElement definition, String name) {
        return definition.children().stream().filter(child -> child.name().getLocalPart().equals(name))
            .map(AsslElement::text).findFirst();
    }
    private void requireCommand(AsslCommand value) {
        if (value != command) throw new IllegalArgumentException("Mutation command changed within transaction");
    }
    private UUID nextId() { return Objects.requireNonNull(ids.get(), "Generated identity is required"); }
    private static <T> T throwUnsupported() { throw unsupported(); }
    private static AsslParseException unsupported() {
        return new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
            "Unsupported managed metadata definition or target");
    }
}
