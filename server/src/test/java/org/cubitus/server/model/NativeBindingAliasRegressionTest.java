package org.cubitus.server.model;

import java.util.*;
import mondrian.olap.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.security.DeferredMemberGrants;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.cubitus.server.model.ModelFixtures.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Native schema/member and RoleImpl checks across aliasing, overrides and renames. */
public class NativeBindingAliasRegressionTest {
    private static final UUID BUYER = id(801), RECIPIENT = id(802), SHARED_BUYER = id(803), GROUP2 = id(804);

    @Test public void globalRestrictionProjectsToAliasesOverrideAndUnionSurviveStableRename() throws Exception {
        boolean prior = MondrianProperties.instance().SsasCompatibleNaming.get();
        try {
            for (boolean ssas : List.of(false, true)) {
                MondrianProperties.instance().SsasCompatibleNaming.set(ssas);
                for (boolean renamed : List.of(false, true)) {
                    var model = model(renamed, false);
                    var roles = List.of(role("BuyerRole", BUYER, "Buyer", 820, ssas),
                        role("RecipientRole", RECIPIENT, "Recipient", 830, ssas));
                    var content = new MondrianModelCompiler().compile(model, 1, roles,
                        new MondrianSecurityCompiler("issuer")).catalogContent().orElseThrow();
                    var warehouse = new NativeStaticMemberResolutionTest.Warehouse();
                    var properties = new Util.PropertyList(); properties.put("CatalogContent", content); properties.put("UseSchemaPool", "false");
                    var connection = (mondrian.rolap.RolapConnection)mondrian.olap.DriverManager.getConnection(properties, null, warehouse.dataSource);
                    try {
                        try { install(connection, List.of("BuyerRole")); }
                        catch (RuntimeException failure) { throw new AssertionError("grant ssas=" + ssas + " renamed=" + renamed, failure); }
                        String buyer = renamed ? "Purchaser" : "Buyer";
                        String attribute = renamed ? "Renamed" : "Product Name";
                        for (String cubeName : List.of(MondrianModelCompiler.backingName(DB, GROUP), "Sales")) {
                            var cube = connection.getSchema().lookupCube(cubeName, true);
                            var reader = cube.getSchemaReader(null).withLocus();
                            mondrian.olap.Member b;
                            try { b = reader.getMemberByUniqueName(Util.parseIdentifier(member(buyer, attribute, ssas)), true); }
                            catch (RuntimeException failure) { throw new AssertionError("lookup cube=" + cubeName + " ssas=" + ssas + " renamed=" + renamed, failure); }
                            var r = reader.getMemberByUniqueName(Util.parseIdentifier(member("Recipient", attribute, ssas)), true);
                            install(connection, List.of("BuyerRole"));
                            assertEquals(Access.ALL, connection.getRole().getAccess(b));
                            assertEquals(Access.NONE, connection.getRole().getAccess(r));
                            install(connection, List.of("RecipientRole"));
                            assertEquals(Access.NONE, connection.getRole().getAccess(b));
                            assertEquals(Access.ALL, connection.getRole().getAccess(r));
                            install(connection, List.of("BuyerRole", "RecipientRole"));
                            assertEquals(Access.ALL, connection.getRole().getAccess(b));
                            assertEquals(Access.ALL, connection.getRole().getAccess(r));
                        }
                        var backing = connection.getSchema().lookupCube(MondrianModelCompiler.backingName(DB, GROUP2), true);
                        var reader = backing.getSchemaReader(null).withLocus();
                        var shared = reader.getMemberByUniqueName(Util.parseIdentifier(member(buyer, attribute, ssas)), true);
                        install(connection, List.of("BuyerRole"));
                        assertEquals(Access.ALL, connection.getRole().getAccess(shared));
                        install(connection, List.of("RecipientRole"));
                        assertEquals(Access.NONE, connection.getRole().getAccess(shared));
                    } finally { connection.close(); }
                }
            }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(prior); }
    }

    @Test public void distinctUsageIdCannotInheritAnotherUsagesOverrideThroughSharedRuntimeName() {
        var roles = List.of(role("BuyerRole", BUYER, "Buyer", 820, false));
        assertThrows(IllegalArgumentException.class, () -> new MondrianModelCompiler().compile(model(false, true), 1,
            roles, new MondrianSecurityCompiler("issuer")));
    }

    private static String member(String dimension, String attribute, boolean ssas) {
        return ssas ? "[" + dimension + "].[" + attribute + "].[" + attribute + "].&[1]"
            : "[" + dimension + "." + attribute + "].[" + attribute + "].&[1]";
    }
    private static void install(mondrian.rolap.RolapConnection connection, List<String> roles) throws Exception {
        var wrapper = mock(mondrian.olap4j.MondrianOlap4jConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        when(wrapper.getMondrianConnection()).thenReturn(connection);
        DeferredMemberGrants.apply(wrapper, roles);
    }
    private static ManagedRole role(String name, UUID overrideUsage, String oldAlias, int base, boolean ssas) {
        var restricted = new ManagedAttributePermission(id(base), name + "GlobalA", "Global A", 0, ATTRIBUTE,
            ManagedCubePermission.Read.ALLOWED, Optional.of(List.of("[Product].[Product Name].&[99]")), Optional.empty(), false)
            .bind("Product", "Product Name");
        var global = new ManagedDimensionPermission(id(base + 1), name + "Global", "Global", 0, DIMENSION, null,
            ManagedCubePermission.Read.ALLOWED, List.of(restricted));
        var allowed = new ManagedAttributePermission(id(base + 2), name + "OverrideA", "Override A", 0, ATTRIBUTE,
            ManagedCubePermission.Read.ALLOWED, Optional.of(List.of("[" + oldAlias + "].[Product Name].&[1]")), Optional.empty(), false)
            .bind(oldAlias, "Product Name");
        var override = new ManagedDimensionPermission(id(base + 3), name + "Override", "Override", 0, DIMENSION, overrideUsage,
            ManagedCubePermission.Read.ALLOWED, List.of(allowed));
        var cube = new ManagedCubePermission(id(base + 4), name + "Cube", "Cube", 0, CUBE,
            ManagedCubePermission.Read.ALLOWED, List.of(override));
        return new ManagedRole(id(base + 5), DB, name, name, 0, List.of(), Optional.empty(), List.of(cube), List.of(global));
    }
    private static ManagedModel model(boolean renamed, boolean collision) {
        var original = NativeStaticMemberResolutionTest.productModel();
        var dimension = original.dimensions().get(0); var attribute = dimension.attributes().get(0);
        var currentAttribute = new ManagedDimensionAttribute(attribute.id(), attribute.dimensionId(), attribute.asslId(),
            renamed ? "Renamed" : attribute.name(), attribute.relationId(), attribute.keyColumn(), attribute.nameColumn(), attribute.dataType());
        var currentDimension = new ManagedDimension(dimension.id(), dimension.databaseId(), dimension.asslId(), dimension.name(),
            dimension.dataSourceViewId(), dimension.relationId(), dimension.keyColumn(), dimension.definitionVersion(),
            List.of(currentAttribute), dimension.hierarchies());
        var cube = original.cubes().get(0); var first = cube.measureGroups().get(0);
        String buyerName = renamed ? "Purchaser" : "Buyer";
        var buyer = new ManagedDimensionUsage(BUYER, GROUP, DIMENSION, "BuyerId", buyerName, "product_id", ATTRIBUTE);
        var recipient = new ManagedDimensionUsage(RECIPIENT, GROUP, DIMENSION, "RecipientId", "Recipient", "product_id", ATTRIBUTE);
        var firstGroup = new ManagedMeasureGroup(first.id(), first.cubeId(), first.asslId(), first.name(), first.dataSourceId(),
            first.dataSourceViewId(), first.factRelationId(), first.grainColumn(), first.definitionVersion(), first.measures(), List.of(buyer, recipient));
        var shared = new ManagedDimensionUsage(SHARED_BUYER, GROUP2, DIMENSION, collision ? "OtherId" : "BuyerId", buyerName, "product_id", ATTRIBUTE);
        var measure = new ManagedMeasure(id(805), GROUP2, "Units", "Units", FACT, "amount", "sum", "Numeric", null);
        var second = new ManagedMeasureGroup(GROUP2, CUBE, "Second", "Second", SOURCE, DSV, FACT, "id", 0, List.of(measure), List.of(shared));
        var currentCube = new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(), cube.dataSourceViewId(),
            cube.definitionVersion(), List.of(firstGroup, second));
        return new ManagedModel(original.database(), original.sources(), original.dataSourceViews(), List.of(currentDimension), List.of(currentCube));
    }
}
