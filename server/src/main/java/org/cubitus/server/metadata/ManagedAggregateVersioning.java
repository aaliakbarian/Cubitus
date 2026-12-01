package org.cubitus.server.metadata;

import java.util.*;
import java.util.function.Function;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.ManagedDataSourceView;
import org.cubitus.server.model.security.*;

/** Assigns one definition-version step only to semantically affected objects in a full replacement. */
final class ManagedAggregateVersioning {
    private ManagedAggregateVersioning() { }

    static MutationRequest.Aggregate normalize(MutationRequest.Aggregate candidate,
        Optional<MutationRequest.Aggregate> previous) {
        MutationRequest.Aggregate old = previous.orElse(null);
        ManagedModel model = candidate.model();
        ManagedModel prior = old == null ? null : old.model();
        Map<UUID, ManagedDataSource> oldSources = byId(prior == null ? List.of() : prior.sources(), ManagedDataSource::id);
        List<ManagedDataSource> sources = model.sources().stream().map(value -> source(value,
            oldSources.get(value.id()), candidate.credentials(), old == null ? Map.of() : old.credentials())).toList();
        Map<UUID, ManagedDataSourceView> oldViews = byId(prior == null ? List.of() : prior.dataSourceViews(), ManagedDataSourceView::id);
        List<ManagedDataSourceView> views = model.dataSourceViews().stream()
            .map(value -> view(value, oldViews.get(value.id()))).toList();
        Map<UUID, ManagedDimension> oldDimensions = byId(prior == null ? List.of() : prior.dimensions(), ManagedDimension::id);
        List<ManagedDimension> dimensions = model.dimensions().stream()
            .map(value -> dimension(value, oldDimensions.get(value.id()))).toList();
        Map<UUID, ManagedCube> oldCubes = byId(prior == null ? List.of() : prior.cubes(), ManagedCube::id);
        List<ManagedCube> cubes = model.cubes().stream().map(value -> cube(value, oldCubes.get(value.id()))).toList();
        Map<UUID, ManagedRole> oldRoles = byId(old == null ? List.of() : old.roles(), ManagedRole::id);
        List<ManagedRole> roles = candidate.roles().stream().map(value -> role(value, oldRoles.get(value.id()))).toList();
        return new MutationRequest.Aggregate(new ManagedModel(model.database(), sources, views, dimensions, cubes),
            roles, candidate.credentials());
    }

    private static ManagedDataSource source(ManagedDataSource value, ManagedDataSource old,
        Map<UUID, DataSourceCredential> credentials, Map<UUID, DataSourceCredential> oldCredentials) {
        long version = version(old, semantic(value), old == null ? null : semantic(old),
            Objects.equals(credentials.get(value.id()), oldCredentials.get(value.id())));
        return new ManagedDataSource(value.id(), value.databaseId(), value.asslId(), value.name(), value.jdbcUrl(),
            value.driverClass(), value.properties(), version, value.executable());
    }
    private static ManagedDataSource semantic(ManagedDataSource value) {
        return new ManagedDataSource(value.id(), value.databaseId(), value.asslId(), value.name(), value.jdbcUrl(),
            value.driverClass(), value.properties(), 0, value.executable());
    }
    private static ManagedDataSourceView view(ManagedDataSourceView value, ManagedDataSourceView old) {
        long version = version(old, semantic(value), old == null ? null : semantic(old), true);
        return new ManagedDataSourceView(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceId(), version, value.relations(), value.primaryKeys(), value.relationships(), value.bindings());
    }
    private static ManagedDataSourceView semantic(ManagedDataSourceView value) {
        return new ManagedDataSourceView(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceId(), 0, value.relations(), value.primaryKeys(), value.relationships(), value.bindings());
    }
    private static ManagedDimension dimension(ManagedDimension value, ManagedDimension old) {
        long version = version(old, semantic(value), old == null ? null : semantic(old), true);
        return new ManagedDimension(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceViewId(), value.relationId(), value.keyColumn(), version,
            value.attributes(), value.hierarchies());
    }
    private static ManagedDimension semantic(ManagedDimension value) {
        return new ManagedDimension(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceViewId(), value.relationId(), value.keyColumn(), 0,
            value.attributes(), value.hierarchies());
    }
    private static ManagedCube cube(ManagedCube value, ManagedCube old) {
        Map<UUID, ManagedMeasureGroup> oldGroups = byId(old == null ? List.of() : old.measureGroups(), ManagedMeasureGroup::id);
        List<ManagedMeasureGroup> groups = value.measureGroups().stream()
            .map(group -> group(group, oldGroups.get(group.id()))).toList();
        ManagedCube normalized = new ManagedCube(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceViewId(), 0, groups);
        long version = version(old, semantic(normalized), old == null ? null : semantic(old), true);
        return new ManagedCube(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceViewId(), version, groups);
    }
    private static ManagedCube semantic(ManagedCube value) {
        return new ManagedCube(value.id(), value.databaseId(), value.asslId(), value.name(),
            value.dataSourceViewId(), 0, value.measureGroups().stream().map(ManagedAggregateVersioning::semantic).toList());
    }
    private static ManagedMeasureGroup group(ManagedMeasureGroup value, ManagedMeasureGroup old) {
        long version = version(old, semantic(value), old == null ? null : semantic(old), true);
        return new ManagedMeasureGroup(value.id(), value.cubeId(), value.asslId(), value.name(), value.dataSourceId(),
            value.dataSourceViewId(), value.factRelationId(), value.grainColumn(), version,
            value.measures(), value.dimensionUsages());
    }
    private static ManagedMeasureGroup semantic(ManagedMeasureGroup value) {
        return new ManagedMeasureGroup(value.id(), value.cubeId(), value.asslId(), value.name(), value.dataSourceId(),
            value.dataSourceViewId(), value.factRelationId(), value.grainColumn(), 0,
            value.measures(), value.dimensionUsages());
    }

    private static ManagedRole role(ManagedRole value, ManagedRole old) {
        ManagedDatabasePermission database = value.databasePermission()
            .map(permission -> databasePermission(permission, old == null ? null : old.databasePermission()
                .filter(prior -> prior.id().equals(permission.id())).orElse(null))).orElse(null);
        Map<UUID, ManagedCubePermission> oldCubes = byId(old == null ? List.of() : old.cubePermissions(), ManagedCubePermission::id);
        List<ManagedCubePermission> cubes = value.cubePermissions().stream()
            .map(permission -> cubePermission(permission, oldCubes.get(permission.id()))).toList();
        Map<UUID, ManagedDimensionPermission> oldDimensions = byId(
            old == null ? List.of() : old.dimensionPermissions(), ManagedDimensionPermission::id);
        List<ManagedDimensionPermission> dimensions = value.dimensionPermissions().stream()
            .map(permission -> dimensionPermission(permission, oldDimensions.get(permission.id()))).toList();
        ManagedRole normalized = new ManagedRole(value.id(), value.databaseId(), value.asslId(), value.name(), 0,
            value.members(), Optional.ofNullable(database), cubes, dimensions);
        long version = version(old, semantic(normalized), old == null ? null : semantic(old), true);
        return new ManagedRole(value.id(), value.databaseId(), value.asslId(), value.name(), version,
            value.members(), Optional.ofNullable(database), cubes, dimensions);
    }
    private static ManagedRole semantic(ManagedRole value) {
        return new ManagedRole(value.id(), value.databaseId(), value.asslId(), value.name(), 0, value.members(),
            value.databasePermission().map(ManagedAggregateVersioning::semantic),
            value.cubePermissions().stream().map(ManagedAggregateVersioning::semantic).toList(),
            value.dimensionPermissions().stream().map(ManagedAggregateVersioning::semantic).toList());
    }
    private static ManagedDatabasePermission databasePermission(ManagedDatabasePermission value,
        ManagedDatabasePermission old) {
        long version = version(old, semantic(value), old == null ? null : semantic(old), true);
        return new ManagedDatabasePermission(value.id(), value.asslId(), value.name(), version,
            value.administer(), value.readDefinition(), value.process());
    }
    private static ManagedDatabasePermission semantic(ManagedDatabasePermission value) {
        return new ManagedDatabasePermission(value.id(), value.asslId(), value.name(), 0,
            value.administer(), value.readDefinition(), value.process());
    }
    private static ManagedCubePermission cubePermission(ManagedCubePermission value, ManagedCubePermission old) {
        Map<UUID, ManagedDimensionPermission> oldDimensions = byId(
            old == null ? List.of() : old.dimensions(), ManagedDimensionPermission::id);
        List<ManagedDimensionPermission> dimensions = value.dimensions().stream()
            .map(permission -> dimensionPermission(permission, oldDimensions.get(permission.id()))).toList();
        ManagedCubePermission normalized = new ManagedCubePermission(value.id(), value.asslId(), value.name(), 0,
            value.cubeId(), value.read(), dimensions);
        long version = version(old, semantic(normalized), old == null ? null : semantic(old), true);
        return new ManagedCubePermission(value.id(), value.asslId(), value.name(), version,
            value.cubeId(), value.read(), dimensions);
    }
    private static ManagedCubePermission semantic(ManagedCubePermission value) {
        return new ManagedCubePermission(value.id(), value.asslId(), value.name(), 0,
            value.cubeId(), value.read(), value.dimensions().stream()
                .map(ManagedAggregateVersioning::semantic).toList());
    }
    private static ManagedDimensionPermission dimensionPermission(ManagedDimensionPermission value,
        ManagedDimensionPermission old) {
        Map<UUID, ManagedAttributePermission> oldAttributes = byId(
            old == null ? List.of() : old.attributes(), ManagedAttributePermission::id);
        List<ManagedAttributePermission> attributes = value.attributes().stream()
            .map(permission -> attributePermission(permission, oldAttributes.get(permission.id()))).toList();
        ManagedDimensionPermission normalized = new ManagedDimensionPermission(value.id(), value.asslId(),
            value.name(), 0, value.dimensionId(), value.dimensionUsageId(), value.read(), attributes);
        long version = version(old, semantic(normalized), old == null ? null : semantic(old), true);
        return new ManagedDimensionPermission(value.id(), value.asslId(), value.name(), version,
            value.dimensionId(), value.dimensionUsageId(), value.read(), attributes);
    }
    private static ManagedDimensionPermission semantic(ManagedDimensionPermission value) {
        return new ManagedDimensionPermission(value.id(), value.asslId(), value.name(), 0,
            value.dimensionId(), value.dimensionUsageId(), value.read(), value.attributes().stream()
                .map(ManagedAggregateVersioning::semantic).toList());
    }
    private static ManagedAttributePermission attributePermission(ManagedAttributePermission value,
        ManagedAttributePermission old) {
        long version = version(old, semantic(value), old == null ? null : semantic(old), true);
        return new ManagedAttributePermission(value.id(), value.asslId(), value.name(), version,
            value.attributeId(), value.read(), value.allowedSet(), value.deniedSet(), value.visualTotals(), value.binding());
    }
    private static ManagedAttributePermission semantic(ManagedAttributePermission value) {
        return new ManagedAttributePermission(value.id(), value.asslId(), value.name(), 0,
            value.attributeId(), value.read(), value.allowedSet(), value.deniedSet(), value.visualTotals(), value.binding());
    }

    private static long version(Object old, Object nextSemantic, Object oldSemantic, boolean sameCredential) {
        if (old == null) return 0;
        long current = old instanceof ManagedDataSource value ? value.definitionVersion()
            : old instanceof ManagedDataSourceView value ? value.definitionVersion()
            : old instanceof ManagedDimension value ? value.definitionVersion()
            : old instanceof ManagedCube value ? value.definitionVersion()
            : old instanceof ManagedMeasureGroup value ? value.definitionVersion()
            : old instanceof ManagedRole value ? value.definitionVersion()
            : old instanceof ManagedDatabasePermission value ? value.definitionVersion()
            : old instanceof ManagedCubePermission value ? value.definitionVersion()
            : old instanceof ManagedDimensionPermission value ? value.definitionVersion()
            : old instanceof ManagedAttributePermission value ? value.definitionVersion()
            : throwInvalid();
        return Objects.equals(nextSemantic, oldSemantic) && sameCredential ? current : Math.addExact(current, 1);
    }
    private static <T> Map<UUID, T> byId(List<T> values, Function<T, UUID> id) {
        Map<UUID, T> result = new HashMap<>();
        for (T value : values) if (result.put(id.apply(value), value) != null) throw new IllegalArgumentException("Duplicate identity");
        return result;
    }
    private static long throwInvalid() { throw new IllegalArgumentException("Unsupported versioned object"); }
}
