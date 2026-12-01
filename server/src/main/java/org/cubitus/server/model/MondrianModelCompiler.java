package org.cubitus.server.model;

import java.io.*;
import java.util.*;
import java.util.function.*;
import mondrian.olap.MondrianDef;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.relational.*;
import org.eigenbase.xom.*;

/** Offline ASSL model adapter. Only existing Mondrian schema objects cross the runtime boundary. */
public final class MondrianModelCompiler {
    public static final String BACKING_PREFIX = "__cubitus_mg_";
    private final Consumer<MondrianDef.Schema> runtimeValidator;
    public MondrianModelCompiler() { this(schema -> { }); }
    /** Optional injected validation context; warehouse connectivity is never an authoring prerequisite. */
    public MondrianModelCompiler(Consumer<MondrianDef.Schema> runtimeValidator) {
        this.runtimeValidator = Objects.requireNonNull(runtimeValidator);
    }
    public CompiledModel compile(ManagedModel model, long modelVersion) {
        return compile(model, modelVersion, List.of(), new org.cubitus.server.model.security.MondrianSecurityCompiler("unconfigured"));
    }
    /** The caller supplies the current security snapshot and any authoritative static-member validation context. */
    public CompiledModel compile(ManagedModel model, long modelVersion,
        List<org.cubitus.server.model.security.ManagedRole> roles,
        org.cubitus.server.model.security.MondrianSecurityCompiler security) {
        ManagedModel.version(modelVersion);
        validate(model);
        var projection = security.apply(model, roles);
        boolean complete = !model.cubes().isEmpty()
            && model.cubes().stream().allMatch(c -> !c.measureGroups().isEmpty()
                && c.measureGroups().stream().allMatch(g -> !g.measures().isEmpty()))
            && model.dimensions().stream().allMatch(d -> !d.attributes().isEmpty()
                && d.hierarchies().stream().allMatch(h -> !h.levels().isEmpty()));
        Set<String> publicNames = new TreeSet<>(), backingNames = new TreeSet<>();
        for (ManagedCube cube : model.cubes()) {
            publicNames.add(cube.name());
            for (ManagedMeasureGroup group : cube.measureGroups()) backingNames.add(backingName(model.database().id(), group.id()));
        }
        if (!complete) return new CompiledModel(model.database().id(), model.database().name(), modelVersion,
            Optional.empty(), publicNames, backingNames, Optional.empty());
        DataSourceDefinitionMapper.validateBindings(model.database().id(), model.sources(), sourceBindings(model), true);
        ManagedDataSource source = model.sources().stream().filter(ManagedDataSource::executable).findFirst().orElseThrow();
        MondrianDef.Schema schema = schema(model);
        schema.roles = projection.roles().toArray(MondrianDef.Role[]::new);
        String content = "<!-- managed_database=" + model.database().id() + " model_version=" + modelVersion
            + " security_version=" + model.database().securityVersion() + " -->\n" + xml(schema);
        // Parse the exact serialized result through the inherited parser, without opening a source connection.
        try {
            schema = new MondrianDef.Schema(XOMUtil.createDefaultParser().parse(content));
        } catch (XOMException invalid) { throw ManagedModel.invalid(); }
        try { runtimeValidator.accept(schema); }
        catch (RuntimeException invalid) { throw ManagedModel.invalid(); }
        return new CompiledModel(model.database().id(), model.database().name(), modelVersion, Optional.of(content),
            publicNames, backingNames, Optional.of(source));
    }
    public static String backingName(UUID databaseId, UUID groupId) {
        return BACKING_PREFIX + databaseId.toString().replace("-", "") + "_" + groupId.toString().replace("-", "");
    }
    public static String xml(MondrianDef.Schema schema) {
        StringWriter text = new StringWriter();
        XMLOutput output = new XMLOutput(new PrintWriter(text)); output.setAlwaysQuoteCData(true);
        schema.displayXML(output, 0); return text.toString();
    }
    private static Set<UUID> sourceBindings(ManagedModel model) {
        Set<UUID> result = new HashSet<>(); model.dataSourceViews().forEach(v -> result.add(v.dataSourceId())); return result;
    }
    private static void validate(ManagedModel model) {
        UUID db = model.database().id();
        DataSourceDefinitionMapper.validateBindings(db, model.sources(), sourceBindings(model), false);
        Map<UUID, ManagedDataSourceView> views = index(model.dataSourceViews(), ManagedDataSourceView::id);
        Map<UUID, ManagedDimension> dimensions = index(model.dimensions(), ManagedDimension::id);
        unique(model.dataSourceViews(), ManagedDataSourceView::asslId, ManagedDataSourceView::name);
        unique(model.dimensions(), ManagedDimension::asslId, ManagedDimension::name);
        unique(model.cubes(), ManagedCube::asslId, ManagedCube::name);
        Set<UUID> ids = new HashSet<>(); ids.add(db);
        for (ManagedDataSource source : model.sources()) add(ids, source.id());
        for (ManagedDataSourceView view : model.dataSourceViews()) {
            add(ids, view.id()); require(db.equals(view.databaseId()));
            new DataSourceViewValidator().validate(view, ignored -> model.sources()).requireValid();
        }
        for (ManagedDimension dimension : model.dimensions()) {
            add(ids, dimension.id()); require(db.equals(dimension.databaseId()));
            require(!"Measures".equalsIgnoreCase(dimension.name()));
            ManagedDataSourceView view = get(views, dimension.dataSourceViewId());
            column(view, dimension.relationId(), dimension.keyColumn());
            unique(dimension.attributes(), ManagedDimensionAttribute::asslId, ManagedDimensionAttribute::name);
            unique(dimension.hierarchies(), ManagedHierarchy::asslId, ManagedHierarchy::name);
            Map<UUID, ManagedDimensionAttribute> attributes = index(dimension.attributes(), ManagedDimensionAttribute::id);
            NameRegistry hierarchyNames = new NameRegistry();
            for (ManagedDimensionAttribute attribute : dimension.attributes()) {
                add(ids, attribute.id()); require(dimension.id().equals(attribute.dimensionId()));
                column(view, attribute.relationId(), attribute.keyColumn());
                if (attribute.nameColumn() != null) column(view, attribute.relationId(), attribute.nameColumn());
                require(hierarchyNames.add(attribute.name()));
                relation(view, dimension.relationId(), Set.of(attribute.relationId()));
            }
            for (ManagedHierarchy hierarchy : dimension.hierarchies()) {
                add(ids, hierarchy.id()); require(dimension.id().equals(hierarchy.dimensionId()));
                require(hierarchyNames.add(hierarchy.name()));
                unique(hierarchy.levels(), ManagedLevel::asslId, ManagedLevel::name);
                Set<Integer> ordinals = new HashSet<>(); Set<UUID> relations = new HashSet<>();
                for (ManagedLevel level : hierarchy.levels()) {
                    add(ids, level.id()); require(hierarchy.id().equals(level.hierarchyId()) && ordinals.add(level.ordinal()));
                    relations.add(get(attributes, level.attributeId()).relationId());
                }
                relation(view, dimension.relationId(), relations);
            }
        }
        for (ManagedCube cube : model.cubes()) {
            add(ids, cube.id()); require(db.equals(cube.databaseId()));
            require(!cube.name().regionMatches(true, 0, BACKING_PREFIX, 0, BACKING_PREFIX.length()));
            ManagedDataSourceView view = get(views, cube.dataSourceViewId());
            unique(cube.measureGroups(), ManagedMeasureGroup::asslId, ManagedMeasureGroup::name);
            NameRegistry measureNames = new NameRegistry(), usageRuntimeNames = new NameRegistry();
            Map<String, ManagedDimensionUsage> usageNames = new HashMap<>(), usageIds = new HashMap<>();
            for (ManagedMeasureGroup group : cube.measureGroups()) {
                add(ids, group.id()); require(cube.id().equals(group.cubeId()) && view.id().equals(group.dataSourceViewId())
                    && view.dataSourceId().equals(group.dataSourceId()));
                column(view, group.factRelationId(), group.grainColumn());
                unique(group.measures(), ManagedMeasure::asslId, ManagedMeasure::name);
                for (ManagedMeasure measure : group.measures()) {
                    add(ids, measure.id()); require(group.id().equals(measure.measureGroupId())
                        && group.factRelationId().equals(measure.relationId()) && measureNames.add(measure.name()));
                    column(view, measure.relationId(), measure.column());
                }
                NameRegistry localUsages = new NameRegistry();
                for (ManagedDimensionUsage usage : group.dimensionUsages()) {
                    add(ids, usage.id()); require(group.id().equals(usage.measureGroupId()) && localUsages.add(usage.name())
                        && !"Measures".equalsIgnoreCase(usage.name()));
                    ManagedDimension dimension = get(dimensions, usage.dimensionId());
                    require(dimension.attributes().stream().anyMatch(attribute -> attribute.id().equals(usage.attributeId())));
                    require(view.id().equals(dimension.dataSourceViewId())); column(view, group.factRelationId(), usage.foreignKey());
                    ManagedDimensionUsage previous = usageNames.putIfAbsent(usage.name(), usage);
                    ManagedDimensionUsage previousId = usageIds.putIfAbsent(usage.asslId(), usage);
                    if (previousId != null) require(previousId.name().equals(usage.name())
                        && previousId.dimensionId().equals(usage.dimensionId()));
                    if (previous == null) require(usageRuntimeNames.add(usage.name()));
                    else require(previous.dimensionId().equals(usage.dimensionId())
                        && previous.asslId().equals(usage.asslId()));
                    // Relationships must be explicit and match both declared key consumers.
                    if (!group.factRelationId().equals(dimension.relationId())) {
                        boolean joined = view.relationships().stream().anyMatch(edge ->
                            edge.leftRelationId().equals(group.factRelationId()) && edge.leftColumn().equals(usage.foreignKey())
                                && edge.rightRelationId().equals(dimension.relationId()) && edge.rightColumn().equals(dimension.keyColumn())
                            || edge.rightRelationId().equals(group.factRelationId()) && edge.rightColumn().equals(usage.foreignKey())
                                && edge.leftRelationId().equals(dimension.relationId()) && edge.leftColumn().equals(dimension.keyColumn()));
                        require(joined);
                    } else require(usage.foreignKey().equals(dimension.keyColumn()));
                }
            }
        }
    }
    private static MondrianDef.Schema schema(ManagedModel model) {
        MondrianDef.Schema schema = new MondrianDef.Schema(); schema.name = model.database().name();
        schema.dimensions = model.dimensions().stream().map(d -> dimension(d, model)).toArray(MondrianDef.Dimension[]::new);
        List<MondrianDef.Cube> backing = new ArrayList<>(); List<MondrianDef.VirtualCube> publics = new ArrayList<>();
        Map<UUID, ManagedDimension> dimensions = index(model.dimensions(), ManagedDimension::id);
        Map<UUID, ManagedDataSourceView> views = index(model.dataSourceViews(), ManagedDataSourceView::id);
        for (ManagedCube cube : model.cubes()) {
            MondrianDef.VirtualCube virtual = new MondrianDef.VirtualCube(); virtual.name = cube.name(); virtual.enabled = true; virtual.visible = true;
            List<MondrianDef.VirtualCubeMeasure> measures = new ArrayList<>(); List<MondrianDef.CubeUsage> cubeUsages = new ArrayList<>();
            Map<String, MondrianDef.VirtualCubeDimension> publicDimensions = new TreeMap<>();
            for (ManagedMeasureGroup group : cube.measureGroups()) {
                MondrianDef.Cube regular = new MondrianDef.Cube(); regular.name = backingName(model.database().id(), group.id());
                regular.enabled = true; regular.visible = false; regular.cache = true;
                regular.fact = (MondrianDef.Relation) relation(get(views, group.dataSourceViewId()), group.factRelationId(), Set.of());
                regular.measures = group.measures().stream().map(m -> {
                    MondrianDef.Measure measure = new MondrianDef.Measure(); measure.name = m.name(); measure.column = m.column();
                    measure.aggregator = m.aggregator(); measure.datatype = m.dataType(); measure.formatString = m.formatString(); measure.visible = true;
                    MondrianDef.VirtualCubeMeasure exposed = new MondrianDef.VirtualCubeMeasure(); exposed.cubeName = regular.name;
                    exposed.name = "[Measures].[" + m.name().replace("]", "]]") + "]"; exposed.visible = true; measures.add(exposed); return measure;
                }).toArray(MondrianDef.Measure[]::new);
                regular.dimensions = group.dimensionUsages().stream().map(u -> {
                    MondrianDef.DimensionUsage usage = new MondrianDef.DimensionUsage(); usage.name = u.name();
                    usage.source = get(dimensions, u.dimensionId()).name(); usage.foreignKey = u.foreignKey();
                    MondrianDef.VirtualCubeDimension exposed = new MondrianDef.VirtualCubeDimension(); exposed.name = u.name(); exposed.cubeName = regular.name;
                    publicDimensions.putIfAbsent(u.name(), exposed); return usage;
                }).toArray(MondrianDef.CubeDimension[]::new);
                backing.add(regular); MondrianDef.CubeUsage usage = new MondrianDef.CubeUsage(); usage.cubeName = regular.name;
                usage.ignoreUnrelatedDimensions = false; cubeUsages.add(usage);
            }
            virtual.dimensions = publicDimensions.values().toArray(MondrianDef.VirtualCubeDimension[]::new);
            virtual.measures = measures.toArray(MondrianDef.VirtualCubeMeasure[]::new); virtual.cubeUsage = new MondrianDef.CubeUsages();
            virtual.cubeUsage.cubeUsages = cubeUsages.toArray(MondrianDef.CubeUsage[]::new); publics.add(virtual);
        }
        schema.cubes = backing.toArray(MondrianDef.Cube[]::new); schema.virtualCubes = publics.toArray(MondrianDef.VirtualCube[]::new);
        return schema;
    }
    private static MondrianDef.Dimension dimension(ManagedDimension source, ManagedModel model) {
        ManagedDataSourceView view = model.dataSourceViews().stream().filter(v -> v.id().equals(source.dataSourceViewId())).findFirst().orElseThrow();
        Map<UUID, ManagedDimensionAttribute> attributes = index(source.attributes(), ManagedDimensionAttribute::id);
        MondrianDef.Dimension result = new MondrianDef.Dimension(); result.name = source.name(); result.type = "StandardDimension";
        List<MondrianDef.Hierarchy> hierarchies = new ArrayList<>();
        for (ManagedDimensionAttribute attribute : source.attributes())
            hierarchies.add(hierarchy(source, attribute.name(), true, "All", List.of(level(attribute.name(), attribute, view)), view, Set.of(attribute.relationId())));
        for (ManagedHierarchy hierarchy : source.hierarchies()) {
            Set<UUID> relations = new HashSet<>();
            List<MondrianDef.Level> levels = hierarchy.levels().stream().map(l -> {
                ManagedDimensionAttribute attribute = get(attributes, l.attributeId()); relations.add(attribute.relationId()); return level(l.name(), attribute, view);
            }).toList();
            hierarchies.add(hierarchy(source, hierarchy.name(), hierarchy.hasAll(), hierarchy.allMemberName(), levels, view, relations));
        }
        result.hierarchies = hierarchies.toArray(MondrianDef.Hierarchy[]::new); return result;
    }
    private static MondrianDef.Hierarchy hierarchy(ManagedDimension dimension, String name, boolean hasAll, String allMemberName,
        List<MondrianDef.Level> levels, ManagedDataSourceView view, Set<UUID> relations) {
        MondrianDef.Hierarchy result = new MondrianDef.Hierarchy(); result.name = name; result.hasAll = hasAll;
        result.allMemberName = allMemberName;
        if (levels.size() == 1) levels.get(0).uniqueMembers = true;
        result.primaryKey = dimension.keyColumn(); result.primaryKeyTable = get(index(view.relations(), ManagedRelation::id), dimension.relationId()).alias();
        result.relation = relation(view, dimension.relationId(), relations); result.levels = levels.toArray(MondrianDef.Level[]::new); return result;
    }
    private static MondrianDef.Level level(String name, ManagedDimensionAttribute attribute, ManagedDataSourceView view) {
        MondrianDef.Level result = new MondrianDef.Level(); result.name = name; result.column = attribute.keyColumn();
        result.nameColumn = attribute.nameColumn(); result.table = get(index(view.relations(), ManagedRelation::id), attribute.relationId()).alias();
        result.type = attribute.dataType(); result.uniqueMembers = false; result.levelType = "Regular"; result.hideMemberIf = "Never"; return result;
    }
    /** Select only paths used by this consumer, then let Task 6 enforce the actual rooted runtime shape. */
    private static MondrianDef.RelationOrJoin relation(ManagedDataSourceView view, UUID root, Set<UUID> targets) {
        Map<UUID, InnerRelationship> parents = new HashMap<>(); Set<UUID> visited = new HashSet<>(); Deque<UUID> queue = new ArrayDeque<>();
        queue.add(root); visited.add(root);
        while (!queue.isEmpty()) {
            UUID current = queue.remove();
            for (InnerRelationship edge : view.relationships()) {
                UUID other = edge.leftRelationId().equals(current) ? edge.rightRelationId() : edge.rightRelationId().equals(current) ? edge.leftRelationId() : null;
                if (other != null && visited.add(other)) { parents.put(other, edge); queue.add(other); }
            }
        }
        Set<UUID> selected = new HashSet<>(); selected.add(root); Set<UUID> joins = new HashSet<>();
        for (UUID target : targets) {
            require(visited.contains(target)); UUID current = target;
            while (!current.equals(root)) {
                selected.add(current); InnerRelationship edge = parents.get(current); joins.add(edge.id());
                current = edge.leftRelationId().equals(current) ? edge.rightRelationId() : edge.leftRelationId();
            }
        }
        var scoped = new ManagedDataSourceView(view.id(), view.databaseId(), view.asslId(), view.name(), view.dataSourceId(), view.definitionVersion(),
            view.relations().stream().filter(r -> selected.contains(r.id())).toList(),
            view.primaryKeys().stream().filter(k -> selected.contains(k.relationId())).toList(),
            view.relationships().stream().filter(e -> joins.contains(e.id())).toList(), List.of());
        try { return new MondrianRelationCompiler().compile(new MondrianRelationCompiler.RelationRoot(scoped, root)); }
        catch (IllegalArgumentException invalid) { throw ManagedModel.invalid(); }
    }
    private static void column(ManagedDataSourceView view, UUID relation, String column) {
        require(get(index(view.relations(), ManagedRelation::id), relation).columns().contains(column));
    }
    private static void require(boolean valid) { if (!valid) throw ManagedModel.invalid(); }
    private static void add(Set<UUID> ids, UUID id) { require(ids.add(id)); }
    private static <T> T get(Map<UUID, T> values, UUID id) { T value = values.get(id); if (value == null) throw ManagedModel.invalid(); return value; }
    private static <T> Map<UUID, T> index(List<T> values, Function<T, UUID> key) {
        Map<UUID, T> result = new HashMap<>(); for (T value : values) require(result.put(key.apply(value), value) == null); return result;
    }
    private static <T> void unique(List<T> values, Function<T, String> id, Function<T, String> name) {
        Set<String> ids = new HashSet<>(); NameRegistry names = new NameRegistry();
        for (T value : values) require(ids.add(id.apply(value)) && names.add(name.apply(value)));
    }
    /** Match inherited case-insensitive lookup and cube-map normalization, including Unicode expansions. */
    private static final class NameRegistry {
        private final Set<String> logicalNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private final Set<String> runtimeNames = new HashSet<>();
        boolean add(String name) {
            return logicalNames.add(name) && runtimeNames.add(mondrian.olap.Util.normalizeName(name));
        }
    }
}
