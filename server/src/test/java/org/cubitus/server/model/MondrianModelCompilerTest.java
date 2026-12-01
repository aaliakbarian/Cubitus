package org.cubitus.server.model;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import mondrian.olap.MondrianDef;
import org.eigenbase.xom.XOMUtil;
import org.junit.Test;
import static org.cubitus.server.model.ModelFixtures.*;
import static org.junit.Assert.*;

public class MondrianModelCompilerTest {
    @Test public void managedSecurityIsPresentInSerializedCatalogAndChangesItsGenerationIdentity() throws Exception {
        var cubePermission = new org.cubitus.server.model.security.ManagedCubePermission(id(301), "p", "P", 0,
            CUBE, org.cubitus.server.model.security.ManagedCubePermission.Read.ALLOWED, List.of());
        var role = new org.cubitus.server.model.security.ManagedRole(id(302), DB, "r", "Readers", 0,
            List.of(new org.cubitus.server.model.security.ManagedRoleMember("issuer", "Subject")), Optional.empty(), List.of(cubePermission), List.of());
        var security = new org.cubitus.server.model.security.MondrianSecurityCompiler("issuer");
        var original = complete(); var database = original.database();
        var current = new ManagedModel(new org.cubitus.server.metadata.ManagedDatabase(DB, database.asslId(), database.name(),
            0, 0, 9, false, null), original.sources(), original.dataSourceViews(), original.dimensions(), original.cubes());
        var first = new MondrianModelCompiler().compile(original, 20, List.of(role), security);
        var second = new MondrianModelCompiler().compile(current, 20, List.of(role), security);
        assertNotEquals(first.catalogContent(), second.catalogContent());
        var schema = new MondrianDef.Schema(XOMUtil.createDefaultParser().parse(second.catalogContent().orElseThrow()));
        assertNull(schema.defaultRole); assertEquals(1, schema.roles.length); assertEquals("Readers", schema.roles[0].name);
        assertEquals(2, schema.roles[0].schemaGrants[0].cubeGrants.length);
        assertEquals("Subject", schema.roles[0].members[0].name);
    }
    private final MondrianModelCompiler compiler = new MondrianModelCompiler();
    @Test public void rejectsDifferentUsageIdsThatShareOneRuntimeDimensionNameAcrossGroups() {
        var first = group(GROUP, "First", "Revenue");
        var original = group(id(21), "Second", "Orders");
        var usage = original.dimensionUsages().get(0);
        var distinctId = new ManagedDimensionUsage(usage.id(), usage.measureGroupId(), usage.dimensionId(),
            "DifferentAsslId", usage.name(), usage.foreignKey(), usage.attributeId());
        var second = new ManagedMeasureGroup(original.id(), original.cubeId(), original.asslId(), original.name(),
            original.dataSourceId(), original.dataSourceViewId(), original.factRelationId(), original.grainColumn(),
            original.definitionVersion(), original.measures(), List.of(distinctId));
        var model = model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(cube(List.of(first, second))));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model, 1));
    }
    @Test public void singleLevelHierarchyKeysAreUniqueWithoutChangingMultiLevelDeclarations() throws Exception {
        var original = complete(); var dim = original.dimensions().get(0);
        var levels = List.of(new ManagedLevel(id(91), id(90), "First", "First", ATTRIBUTE, 0),
            new ManagedLevel(id(92), id(90), "Second", "Second", ATTRIBUTE, 1));
        var hierarchy = new ManagedHierarchy(id(90), DIMENSION, "Two", "Two", true, levels);
        var changed = new ManagedDimension(dim.id(), dim.databaseId(), dim.asslId(), dim.name(), dim.dataSourceViewId(),
            dim.relationId(), dim.keyColumn(), dim.definitionVersion(), dim.attributes(), List.of(hierarchy));
        var model = new ManagedModel(original.database(), original.sources(), original.dataSourceViews(), List.of(changed), original.cubes());
        var compiled = parse(compiler.compile(model, 1)).dimensions[0].hierarchies;
        var attribute = Arrays.stream(compiled).filter(h -> h.name.equals("Customer name")).findFirst().orElseThrow();
        var multi = Arrays.stream(compiled).filter(h -> h.name.equals("Two")).findFirst().orElseThrow();
        assertTrue(attribute.levels[0].uniqueMembers);
        assertFalse(multi.levels[0].uniqueMembers);
        assertFalse(multi.levels[1].uniqueMembers);
    }
    @Test public void rejectsIncompleteFidelityAndDanglingUsageAttribute() {
        assertThrows(NullPointerException.class, () -> new ManagedDimensionUsage(id(91), GROUP, DIMENSION, "Customer", "customer_id", null));
        assertThrows(IllegalArgumentException.class, () -> new ManagedHierarchy(HIERARCHY, DIMENSION, "H", "H", true, List.of(), "  "));
        assertThrows(IllegalArgumentException.class, () -> new org.cubitus.server.model.relational.PhysicalTable(
            FACT, SOURCE, "Fact", "public", "sales", "s", Set.of("id", "amount"), Map.of("id", "int")));
        var original = group(GROUP, "SalesGroup", "Revenue");
        var usage = new ManagedDimensionUsage(id(92), GROUP, DIMENSION, "Customer", "customer_id", id(999));
        var dangling = new ManagedMeasureGroup(original.id(), original.cubeId(), original.asslId(), original.name(),
            original.dataSourceId(), original.dataSourceViewId(), original.factRelationId(), original.grainColumn(),
            original.definitionVersion(), original.measures(), List.of(usage));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(
            model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(cube(List.of(dangling)))), 1));
    }
    @Test public void incrementalStatesRemainValidWithoutRuntimeCatalogContent() {
        for (ManagedModel model : List.of(model(List.of(), List.of(), List.of(), List.of()),
            model(List.of(source(false)), List.of(), List.of(), List.of()),
            model(List.of(source(false)), List.of(view()), List.of(), List.of()),
            model(List.of(source(false)), List.of(view()), List.of(dimension()), List.of(cube(List.of()))))) {
            CompiledModel result = compiler.compile(model, 1);
            assertFalse(result.queryable()); assertTrue(result.catalogContent().isEmpty());
            assertEquals(DB, result.databaseId()); assertEquals("Catalog", result.catalogName());
        }
    }
    @Test public void completeModelUsesOrdinarySchemaDimensionsBackingCubeAndPublicVirtualCube() throws Exception {
        CompiledModel result = compiler.compile(complete(), 9);
        assertTrue(result.queryable()); assertEquals(9, result.modelVersion());
        assertEquals(Set.of("Sales"), result.publicCubeNames());
        assertEquals(Set.of("__cubitus_mg_00000000000000000000000000000001_0000000000000000000000000000000b"), result.backingCubeNames());
        MondrianDef.Schema schema = parse(result);
        assertEquals("Catalog", schema.name); assertEquals(1, schema.cubes.length); assertEquals(1, schema.virtualCubes.length);
        assertEquals("Sales", schema.virtualCubes[0].name);
        assertFalse(schema.cubes[0].visible); assertEquals("sales", ((MondrianDef.Table) schema.cubes[0].fact).name);
        assertEquals("Revenue", schema.cubes[0].measures[0].name); assertEquals("Numeric", schema.cubes[0].measures[0].datatype);
        assertEquals("sum", schema.cubes[0].measures[0].aggregator);
        assertEquals("[Measures].[Revenue]", schema.virtualCubes[0].measures[0].name);
        assertEquals(schema.cubes[0].name, schema.virtualCubes[0].measures[0].cubeName);
        assertEquals("Customer", schema.dimensions[0].name);
        assertEquals("id", schema.dimensions[0].hierarchies[0].levels[0].column);
        assertEquals("name", schema.dimensions[0].hierarchies[0].levels[0].nameColumn);
        assertEquals("customer_id", ((MondrianDef.DimensionUsage) schema.cubes[0].dimensions[0]).foreignKey);
        assertEquals(SOURCE, result.runtimeSource().orElseThrow().id());
        assertFalse(result.catalogContent().orElseThrow().contains("jdbc:"));
    }
    @Test public void multipleGroupsAndInputOrderProduceOneDeterministicPublicCube() throws Exception {
        var first = group(GROUP, "SalesGroup", "Revenue"); var second = group(id(21), "OrdersGroup", "Orders");
        var a = model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(cube(List.of(first, second))));
        var b = model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(cube(List.of(second, first))));
        CompiledModel result = compiler.compile(a, 2);
        assertEquals(result.catalogContent(), compiler.compile(b, 2).catalogContent());
        assertEquals(2, parse(result).cubes.length); assertEquals(2, parse(result).virtualCubes[0].measures.length);
        assertEquals(1, parse(result).virtualCubes[0].dimensions.length);
        assertNotEquals(result.catalogContent(), compiler.compile(a, 3).catalogContent());
        assertTrue(result.catalogContent().orElseThrow().contains("model_version=2"));
    }
    @Test public void renameRegeneratesPublicReferencesAndPreservesBackingIdentity() throws Exception {
        ManagedModel original = complete(); var c = original.cubes().get(0);
        var renamed = new ManagedCube(c.id(), DB, c.asslId(), "Sales renamed", DSV, 1, c.measureGroups());
        CompiledModel next = compiler.compile(model(original.sources(), original.dataSourceViews(), original.dimensions(), List.of(renamed)), 2);
        assertEquals(compiler.compile(original, 1).backingCubeNames(), next.backingCubeNames());
        assertEquals(Set.of("Sales renamed"), next.publicCubeNames());
        assertEquals("Sales renamed", parse(next).virtualCubes[0].name);
    }
    @Test public void presentDanglingBindingsAndCrossSourceModelsFailInsteadOfBecomingIncomplete() {
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(List.of(source(true)), List.of(), List.of(), complete().cubes()), 1));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(List.of(), List.of(view()), List.of(), List.of()), 1));
        var extra = new org.cubitus.server.metadata.source.ManagedDataSource(id(90), DB, "Extra", "Extra",
            "jdbc:postgresql://offline.invalid/extra", "org.postgresql.Driver", Map.of(), 0, true);
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(List.of(source(true), extra), List.of(view()), complete().dimensions(), complete().cubes()), 1));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(List.of(source(false)), List.of(view()), complete().dimensions(), complete().cubes()), 1));
    }
    @Test public void reservedPublicNamesAndDuplicateMeasuresAreRejectedWithoutLeakingBackingIdentifiers() {
        var group = group(GROUP, "SalesGroup", "Revenue");
        var collision = new ManagedCube(CUBE, DB, "Sales", "__cubitus_mg_reserved", DSV, 0, List.of(group));
        Exception failure = assertThrows(IllegalArgumentException.class, () -> compiler.compile(
            model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(collision)), 1));
        assertFalse(failure.getMessage().contains("__cubitus"));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(List.of(source(true)), List.of(view()),
            List.of(dimension()), List.of(cube(List.of(group, group(id(21), "OtherGroup", "Revenue"))))), 1));
    }
    @Test public void runtimeCaseCollisionsAndImplicitMeasuresDimensionAreRejectedBeforePublication() {
        ManagedModel original = complete();
        var second = new ManagedCube(id(80), DB, "DifferentId", "sales", DSV, 0, List.of());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(original.sources(), original.dataSourceViews(), original.dimensions(),
            List.of(original.cubes().get(0), second)), 1));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(original.sources(), original.dataSourceViews(), original.dimensions(),
            List.of(cube(List.of(group(GROUP, "First", "Revenue"), group(id(81), "Second", "revenue"))))), 1));
        var dimension = dimension();
        var measures = new ManagedDimension(DIMENSION, DB, dimension.asslId(), "Measures", DSV, CUSTOMER, "id", 0,
            dimension.attributes(), dimension.hierarchies());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(model(original.sources(), original.dataSourceViews(), List.of(measures), original.cubes()), 1));
    }
    @Test public void unicodeNamesThatCollideInInheritedRuntimeLookupAreRejected() {
        var original = complete().cubes().get(0);
        for (List<String> names : List.of(List.of("Straße", "STRASSE"), List.of("I", "ı"), List.of("İ", "i"))) {
            var first = new ManagedCube(CUBE, DB, "First", names.get(0), DSV, 0, original.measureGroups());
            var second = new ManagedCube(id(80), DB, "Second", names.get(1), DSV, 0, List.of());
            assertThrows(names.toString(), IllegalArgumentException.class, () -> compiler.compile(
                model(complete().sources(), complete().dataSourceViews(), complete().dimensions(), List.of(first, second)), 1));
        }
    }
    @Test public void validationConnectionIsExplicitAndWarehouseOutageDoesNotAffectOfflineCompilation() {
        AtomicInteger validations = new AtomicInteger();
        var validating = new MondrianModelCompiler(schema -> { validations.incrementAndGet(); assertEquals("Catalog", schema.name); });
        assertTrue(validating.compile(complete(), 1).queryable()); assertEquals(1, validations.get());
        validating.compile(model(List.of(), List.of(), List.of(), List.of()), 1);
        assertEquals(1, validations.get());
        assertTrue(compiler.compile(complete(), 1).queryable());
    }
    @Test public void immutableAggregateDoesNotRetainMutableAuthoringLists() {
        var cubes = new ArrayList<>(complete().cubes());
        var model = model(List.of(source(true)), List.of(view()), List.of(dimension()), cubes); cubes.clear();
        assertTrue(compiler.compile(model, 1).queryable());
        assertThrows(UnsupportedOperationException.class, () -> model.cubes().clear());
    }
    @Test public void injectedRuntimeValidationFailuresDoNotEscapeWithInternalNamesOrSourceDiagnostics() {
        var validating = new MondrianModelCompiler(schema -> {
            throw new IllegalStateException("__cubitus_mg_private JDBC password=secret");
        });
        Exception failure = assertThrows(IllegalArgumentException.class, () -> validating.compile(complete(), 1));
        assertFalse(failure.getMessage().contains("__cubitus")); assertFalse(failure.getMessage().contains("secret"));
        assertNull(failure.getCause());
    }
    @Test public void configuredAllMemberNameSurvivesCompilerProjection() throws Exception {
        var original = complete(); var dimension = original.dimensions().get(0); var hierarchy = dimension.hierarchies().get(0);
        var configured = new ManagedHierarchy(hierarchy.id(), hierarchy.dimensionId(), hierarchy.asslId(), hierarchy.name(), true,
            hierarchy.levels(), "All Products");
        var changed = new ManagedDimension(dimension.id(), dimension.databaseId(), dimension.asslId(), dimension.name(),
            dimension.dataSourceViewId(), dimension.relationId(), dimension.keyColumn(), dimension.definitionVersion(),
            dimension.attributes(), List.of(configured));
        var schema = parse(compiler.compile(model(original.sources(), original.dataSourceViews(), List.of(changed), original.cubes()), 1));
        assertEquals("All Products", schema.dimensions[0].hierarchies[1].allMemberName);
    }
    private static MondrianDef.Schema parse(CompiledModel model) throws Exception {
        return new MondrianDef.Schema(XOMUtil.createDefaultParser().parse(model.catalogContent().orElseThrow()));
    }
    @Test public void reservedBackingPrefixCannotBeSpoofedWithUnicodeCaseVariants() {
        var original = complete().cubes().get(0);
        var spoofed = new ManagedCube(CUBE, DB, original.asslId(), "__cubıtus_mg_reserved", DSV, 0, original.measureGroups());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(
            model(complete().sources(), complete().dataSourceViews(), complete().dimensions(), List.of(spoofed)), 1));
    }
    @Test public void consumedHierarchyPathsCompileAtEndpointsAndRejectBranchingAtTheActualRoot() throws Exception {
        var country = id(70); var other = id(71);
        var relations = new ArrayList<>(view().relations());
        relations.add(new org.cubitus.server.model.relational.PhysicalTable(country, SOURCE, "Country", "public", "country", "n", Set.of("id", "name")));
        relations.add(new org.cubitus.server.model.relational.PhysicalTable(other, SOURCE, "Other", "public", "other", "o", Set.of("id", "name")));
        var edges = new ArrayList<>(view().relationships());
        edges.add(new org.cubitus.server.model.relational.InnerRelationship(id(72), "CustomerCountry", CUSTOMER, "id", country, "id"));
        edges.add(new org.cubitus.server.model.relational.InnerRelationship(id(73), "CustomerOther", CUSTOMER, "id", other, "id"));
        var view = new org.cubitus.server.model.relational.ManagedDataSourceView(DSV, DB, "Dsv", "Dsv", SOURCE, 0,
            relations, view().primaryKeys(), edges, List.of());
        var attributes = List.of(new ManagedDimensionAttribute(id(74), DIMENSION, "Country", "Country", country, "id", "name", "String"),
            new ManagedDimensionAttribute(id(75), DIMENSION, "Other", "Other", other, "id", "name", "String"));
        var endpoint = new ManagedDimension(DIMENSION, DB, "Customer", "Customer", DSV, CUSTOMER, "id", 0, attributes, List.of());
        var originalCube = complete().cubes().get(0);
        var originalGroup = originalCube.measureGroups().get(0);
        var originalUsage = originalGroup.dimensionUsages().get(0);
        var endpointUsage = new ManagedDimensionUsage(originalUsage.id(), originalUsage.measureGroupId(),
            originalUsage.dimensionId(), originalUsage.name(), originalUsage.foreignKey(), id(74));
        var endpointGroup = new ManagedMeasureGroup(originalGroup.id(), originalGroup.cubeId(), originalGroup.asslId(),
            originalGroup.name(), originalGroup.dataSourceId(), originalGroup.dataSourceViewId(),
            originalGroup.factRelationId(), originalGroup.grainColumn(), originalGroup.definitionVersion(),
            originalGroup.measures(), List.of(endpointUsage));
        var endpointCube = new ManagedCube(originalCube.id(), originalCube.databaseId(), originalCube.asslId(),
            originalCube.name(), originalCube.dataSourceViewId(), originalCube.definitionVersion(), List.of(endpointGroup));
        var accepted = compiler.compile(model(complete().sources(), List.of(view), List.of(endpoint), List.of(endpointCube)), 1);
        assertTrue(parse(accepted).dimensions[0].hierarchies[0].relation instanceof MondrianDef.Join);
        var hierarchy = new ManagedHierarchy(HIERARCHY, DIMENSION, "Branched", "Branched", true,
            List.of(new ManagedLevel(id(76), HIERARCHY, "Country", "Country", id(74), 0),
                new ManagedLevel(id(77), HIERARCHY, "Other", "Other", id(75), 1)));
        var branching = new ManagedDimension(DIMENSION, DB, "Customer", "Customer", DSV, CUSTOMER, "id", 0, attributes, List.of(hierarchy));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(
            model(complete().sources(), List.of(view), List.of(branching), List.of(endpointCube)), 1));
    }
    @Test public void generatedQueryableSchemaInitializesUsingAnInjectedValidationDataSource() throws Exception {
        javax.sql.DataSource source = org.mockito.Mockito.mock(javax.sql.DataSource.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        java.sql.Connection jdbc = org.mockito.Mockito.mock(java.sql.Connection.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        java.sql.DatabaseMetaData metadata = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        java.sql.ResultSet empty = org.mockito.Mockito.mock(java.sql.ResultSet.class,
            org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
        org.mockito.Mockito.when(source.getConnection()).thenReturn(jdbc);
        org.mockito.Mockito.when(jdbc.getMetaData()).thenReturn(metadata);
        // Dialect selection probes version() to distinguish PostgreSQL from Greenplum/Redshift/Netezza.
        org.mockito.Mockito.when(jdbc.createStatement()).thenAnswer(ignored -> {
            java.sql.Statement statement = org.mockito.Mockito.mock(java.sql.Statement.class,
                org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
            org.mockito.Mockito.when(statement.executeQuery("select version()")).thenAnswer(query -> {
                java.sql.ResultSet version = org.mockito.Mockito.mock(java.sql.ResultSet.class,
                    org.mockito.Mockito.withSettings().mockMaker(org.mockito.MockMakers.PROXY));
                org.mockito.Mockito.when(version.next()).thenReturn(true, false);
                org.mockito.Mockito.when(version.getString(1)).thenReturn("PostgreSQL 16.0"); return version;
            });
            return statement;
        });
        org.mockito.Mockito.when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        org.mockito.Mockito.when(metadata.getDatabaseProductVersion()).thenReturn("16.0");
        org.mockito.Mockito.when(metadata.getDatabaseMajorVersion()).thenReturn(16);
        org.mockito.Mockito.when(metadata.getIdentifierQuoteString()).thenReturn("\"");
        org.mockito.Mockito.when(metadata.getConnection()).thenReturn(jdbc);
        org.mockito.Mockito.when(metadata.getTables(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(empty);
        boolean previousNaming = mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get();
        try {
            for (boolean ssas : List.of(false, true)) {
                mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(ssas);
                var attributePermission = new org.cubitus.server.model.security.ManagedAttributePermission(id(401), "ap", "AP", 0,
                    ATTRIBUTE, org.cubitus.server.model.security.ManagedCubePermission.Read.NONE, Optional.empty(), Optional.empty(), false);
                var dimensionPermission = new org.cubitus.server.model.security.ManagedDimensionPermission(id(402), "dp", "DP", 0,
                    DIMENSION, new UUID(2,11), org.cubitus.server.model.security.ManagedCubePermission.Read.ALLOWED, List.of(attributePermission));
                var cubePermission = new org.cubitus.server.model.security.ManagedCubePermission(id(403), "cp", "CP", 0,
                    CUBE, org.cubitus.server.model.security.ManagedCubePermission.Read.ALLOWED, List.of(dimensionPermission));
                var role = new org.cubitus.server.model.security.ManagedRole(id(404), DB, "r", "Readers", 0,
                    List.of(new org.cubitus.server.model.security.ManagedRoleMember("issuer", "Subject")), Optional.empty(), List.of(cubePermission), List.of());
                var properties = new mondrian.olap.Util.PropertyList();
                properties.put("CatalogContent", compiler.compile(complete(), 123, List.of(role),
                    new org.cubitus.server.model.security.MondrianSecurityCompiler("issuer")).catalogContent().orElseThrow());
                properties.put("UseSchemaPool", "false");
                mondrian.olap.Connection connection = mondrian.olap.DriverManager.getConnection(properties, null, source);
                try {
                    assertEquals("Catalog", connection.getSchema().getName());
                    var cube = connection.getSchema().lookupCube("Sales", true); assertNotNull(cube);
                    var runtimeRole = connection.getSchema().lookupRole("Readers"); assertNotNull(runtimeRole);
                    assertEquals(mondrian.olap.Access.ALL, runtimeRole.getAccess(cube));
                    for (var dimension : cube.getDimensions()) if (dimension.getName().equals("Customer"))
                        for (var hierarchy : dimension.getHierarchies()) assertEquals(mondrian.olap.Access.NONE, runtimeRole.getAccess(hierarchy));
                } finally { connection.close(); }
            }
        } finally { mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.set(previousNaming); }
    }
}
