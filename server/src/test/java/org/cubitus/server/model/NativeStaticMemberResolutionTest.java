package org.cubitus.server.model;

import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import javax.sql.rowset.*;
import mondrian.olap.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.security.*;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.cubitus.server.model.ModelFixtures.*;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Native identifiers and hierarchy membership are resolved by Mondrian against JDBC rows. */
public class NativeStaticMemberResolutionTest {
    @Test public void integerKeyWithNameColumnResolvesNativeNameAndKeyInputsAndPreservesConfiguredAll() throws Exception {
        boolean naming = MondrianProperties.instance().SsasCompatibleNaming.get();
        try {
            for (boolean ssas : List.of(false, true)) {
                MondrianProperties.instance().SsasCompatibleNaming.set(ssas);
                String prefix = ssas ? "[Product].[Product Name]" : "[Product.Product Name]";
                var source = new Warehouse();
                var properties = new Util.PropertyList();
                properties.put("CatalogContent", new MondrianModelCompiler().compile(productModel(), 1).catalogContent().orElseThrow());
                properties.put("UseSchemaPool", "false");
                var connection = mondrian.olap.DriverManager.getConnection(properties, null, source.dataSource);
                try {
                    var cube = connection.getSchema().lookupCube("Sales", true);
                    var reader = cube.getSchemaReader(null).withLocus();
                    var byName = reader.getMemberByUniqueName(Util.parseIdentifier(prefix + ".[Widget]"), true);
                    assertEquals(prefix + ".[Widget]", byName.getUniqueName());
                    assertEquals("Widget", byName.getName());
                    assertEquals(1, ((mondrian.rolap.RolapMember)byName).getKey());
                    if (!ssas) {
                        var byKey = reader.getMemberByUniqueName(Util.parseIdentifier(prefix + ".[Product Name].&[1]"), true);
                        assertEquals(byName, byKey);
                        assertNull(reader.getMemberByUniqueName(Util.parseIdentifier(prefix + ".&[1]"), false));
                    }
                    String explicitPrefix = ssas ? "[Product].[Product]" : "[Product.Product]";
                    var explicit = (Hierarchy)reader.lookupCompound(cube, Util.parseIdentifier(explicitPrefix), true, Category.Hierarchy);
                    assertEquals("All Products", explicit.getAllMember().getName());
                    assertEquals("[Product].[All Products]", explicit.getAllMember().getUniqueName());
                    assertNotSame(byName.getHierarchy(), explicit);
                    assertNotNull(connection.parseQuery("select {[Measures].[Revenue]} ON COLUMNS, Union({"
                        + explicitPrefix + ".[All Products]}," + explicitPrefix + ".[Product].Members) ON ROWS FROM [Sales]"));
                    assertNull(reader.getMemberByUniqueName(Util.parseIdentifier(prefix + ".[Missing]"), false));
                    assertFalse(source.queries.isEmpty());
                } finally { connection.close(); }
            }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }

    @Test public void nativeJdbcFailureDoesNotBecomeAnAbsentDenial() throws Exception {
        boolean naming = MondrianProperties.instance().SsasCompatibleNaming.get();
        MondrianProperties.instance().SsasCompatibleNaming.set(false);
        try {
            var warehouse = new Warehouse();
            var connection = open(warehouse, content(Optional.empty(), Optional.of(List.of("[Product.Product Name].[Product Name].&[1]"))));
            try {
                warehouse.memberFailure = new SQLException("warehouse unavailable");
                var failure = assertThrows(RuntimeException.class, () -> install(connection));
                assertFalse(failure instanceof AccessDeniedException);
                Throwable cause = failure;
                while (cause != null && cause != warehouse.memberFailure) cause = cause.getCause();
                assertSame(warehouse.memberFailure, cause);
            } finally { connection.close(); }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }

    @Test public void nativeRolesDenyEmptyAndMissingAllowedSetsAndProjectIntegerKeysToTheAlternateLevel() throws Exception {
        boolean naming = MondrianProperties.instance().SsasCompatibleNaming.get();
        MondrianProperties.instance().SsasCompatibleNaming.set(false);
        try {
            for (var set : List.of(List.<String>of(), List.of("[Product.Product Name].[Product Name].&[99]"),
                List.of("[Product.Product Name].[Product Name].&[1]"))) {
                var warehouse = new Warehouse();
                var connection = open(warehouse, content(Optional.of(set), Optional.empty()));
                try {
                    var cube = connection.getSchema().lookupCube("Sales", true);
                    var reader = cube.getSchemaReader(null).withLocus();
                    var attributeMember = reader.getMemberByUniqueName(Util.parseIdentifier("[Product.Product Name].[Product Name].&[1]"), true);
                    var explicitMember = reader.getMemberByUniqueName(Util.parseIdentifier("[Product.Product].[Product].&[1]"), true);
                    assertEquals("[Product].[Widget]", explicitMember.getUniqueName());
                    var base = connection.getSchema().lookupRole("Readers");
                    assertEquals(Access.NONE, base.getAccess(attributeMember));
                    assertEquals(Access.NONE, base.getAccess(explicitMember));
                    install(connection);
                    Access expected = set.equals(List.of("[Product.Product Name].[Product Name].&[1]")) ? Access.ALL : Access.NONE;
                    assertEquals(expected, connection.getRole().getAccess(attributeMember));
                    assertEquals(expected, connection.getRole().getAccess(explicitMember));
                } finally { connection.close(); }
            }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }

    @Test public void nativeRolesResolveQualifiedAndUnqualifiedKeysForAllowsAndDenialsInBothHierarchies() throws Exception {
        boolean naming = MondrianProperties.instance().SsasCompatibleNaming.get();
        MondrianProperties.instance().SsasCompatibleNaming.set(false);
        try {
            for (String original : List.of("[Product.Product Name].&[1]", "[Product.Product Name].[Product Name].&[1]",
                "[Product.Product Name].&[99]")) for (boolean allowed : List.of(true, false)) {
                var connection = open(new Warehouse(), content(allowed ? Optional.of(List.of(original)) : Optional.empty(),
                    allowed ? Optional.empty() : Optional.of(List.of(original))));
                try {
                    var reader = connection.getSchema().lookupCube("Sales", true).getSchemaReader(null).withLocus();
                    var attribute = reader.getMemberByUniqueName(Util.parseIdentifier("[Product.Product Name].[Product Name].&[1]"), true);
                    var alternate = reader.getMemberByUniqueName(Util.parseIdentifier("[Product.Product].[Product].&[1]"), true);
                    if (!allowed && original.endsWith("&[99]")) assertThrows(AccessDeniedException.class, () -> install(connection));
                    else {
                        install(connection);
                        Access expected = allowed && !original.endsWith("&[99]") ? Access.ALL : Access.NONE;
                        assertEquals(original, expected, connection.getRole().getAccess(attribute));
                        assertEquals(original, expected, connection.getRole().getAccess(alternate));
                    }
                } finally { connection.close(); }
            }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }

    @Test public void freshNativeSchemasRejectMissingDenialAndDenyReappearingIntegerKeyWithChangedName() throws Exception {
        boolean naming = MondrianProperties.instance().SsasCompatibleNaming.get();
        MondrianProperties.instance().SsasCompatibleNaming.set(false);
        try {
            var warehouse = new Warehouse();
            String content = content(Optional.empty(), Optional.of(List.of("[Product.Product Name].[Product Name].&[1]")));
            Schema previous = null;
            for (String name : new String[]{"Widget", null, "Reappeared"}) {
                warehouse.productName = name;
                var connection = open(warehouse, content);
                try {
                    assertNotSame(previous, connection.getSchema()); previous = connection.getSchema();
                    if (name == null) assertThrows(AccessDeniedException.class, () -> install(connection));
                    else {
                        install(connection);
                        var reader = connection.getSchema().lookupCube("Sales", true).getSchemaReader(null).withLocus();
                        for (String input : List.of("[Product.Product Name].[Product Name].&[1]", "[Product.Product].[Product].&[1]")) {
                            var actual = reader.getMemberByUniqueName(Util.parseIdentifier(input), true);
                            assertEquals(name, actual.getName());
                            assertEquals(Access.NONE, connection.getRole().getAccess(actual));
                        }
                    }
                } finally { connection.close(); }
            }
        } finally { MondrianProperties.instance().SsasCompatibleNaming.set(naming); }
    }

    private static String content(Optional<List<String>> allowed, Optional<List<String>> denied) {
        var attribute = new ManagedAttributePermission(id(401), "ap", "AP", 0, ATTRIBUTE,
            ManagedCubePermission.Read.ALLOWED, allowed, denied, false);
        var dimension = new ManagedDimensionPermission(id(402), "dp", "DP", 0, DIMENSION, new UUID(2,11),
            ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        var cube = new ManagedCubePermission(id(403), "cp", "CP", 0, CUBE, ManagedCubePermission.Read.ALLOWED, List.of(dimension));
        var role = new ManagedRole(id(404), DB, "r", "Readers", 0, List.of(new ManagedRoleMember("issuer", "Subject")),
            Optional.empty(), List.of(cube), List.of());
        return new MondrianModelCompiler().compile(productModel(), 1, List.of(role), new MondrianSecurityCompiler("issuer")).catalogContent().orElseThrow();
    }
    private static mondrian.rolap.RolapConnection open(Warehouse warehouse, String content) {
        var properties = new Util.PropertyList(); properties.put("CatalogContent", content); properties.put("UseSchemaPool", "false");
        return (mondrian.rolap.RolapConnection)mondrian.olap.DriverManager.getConnection(properties, null, warehouse.dataSource);
    }
    private static void install(mondrian.rolap.RolapConnection nativeConnection) throws Exception {
        var wrapper = mock(mondrian.olap4j.MondrianOlap4jConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        when(wrapper.getMondrianConnection()).thenReturn(nativeConnection);
        DeferredMemberGrants.apply(wrapper, List.of("Readers"));
    }

    static ManagedModel productModel() {
        var view = new ManagedDataSourceView(DSV, DB, "Dsv", "Dsv", SOURCE, 0,
            List.of(new PhysicalTable(FACT, SOURCE, "Fact", "public", "sales", "s", Set.of("id", "product_id", "amount")),
                new PhysicalTable(CUSTOMER, SOURCE, "Product", "public", "product", "p", Set.of("product_id", "product_name"))),
            List.of(new LogicalPrimaryKey(id(6), "ProductKey", CUSTOMER, "product_id")),
            List.of(new InnerRelationship(id(7), "SalesProduct", FACT, "product_id", CUSTOMER, "product_id")), List.of());
        var attribute = new ManagedDimensionAttribute(ATTRIBUTE, DIMENSION, "ProductName", "Product Name", CUSTOMER, "product_id", "product_name", "Integer");
        var hierarchy = new ManagedHierarchy(HIERARCHY, DIMENSION, "Product", "Product", true,
            List.of(new ManagedLevel(id(15), HIERARCHY, "ProductLevel", "Product", ATTRIBUTE, 0)), "All Products");
        var dimension = new ManagedDimension(DIMENSION, DB, "Product", "Product", DSV, CUSTOMER, "product_id", 0, List.of(attribute), List.of(hierarchy));
        var original = group(GROUP, "SalesGroup", "Revenue");
        var group = new ManagedMeasureGroup(GROUP, CUBE, "SalesGroup", "SalesGroup", SOURCE, DSV, FACT, "id", 0,
            original.measures(), List.of(new ManagedDimensionUsage(new UUID(2, 11), GROUP, DIMENSION, "Product", "product_id", ATTRIBUTE)));
        return model(List.of(source(true)), List.of(view), List.of(dimension), List.of(cube(List.of(group))));
    }

    /** SQL remains native; the external JDBC boundary supplies one product row and rejects unknown queries. */
    static final class Warehouse {
        final DataSource dataSource = proxy(DataSource.class);
        final java.sql.Connection jdbc = proxy(java.sql.Connection.class);
        final List<String> queries = new ArrayList<>();
        String productName = "Widget";
        SQLException memberFailure;
        Warehouse() throws Exception {
            var metadata = proxy(DatabaseMetaData.class);
            when(dataSource.getConnection()).thenReturn(jdbc);
            when(jdbc.getMetaData()).thenReturn(metadata);
            when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
            when(metadata.getDatabaseProductVersion()).thenReturn("16.0");
            when(metadata.getDatabaseMajorVersion()).thenReturn(16);
            when(metadata.getIdentifierQuoteString()).thenReturn("\"");
            when(metadata.getConnection()).thenReturn(jdbc);
            when(metadata.getTables(any(), any(), any(), any())).thenAnswer(call -> rows(new String[]{"TABLE_NAME"}, new int[]{Types.VARCHAR}, List.of()));
            when(jdbc.createStatement()).thenAnswer(call -> statement());
            when(jdbc.createStatement(anyInt(), anyInt())).thenAnswer(call -> statement());
        }
        java.sql.Statement statement() throws Exception {
            var statement = proxy(java.sql.Statement.class); when(statement.getConnection()).thenReturn(jdbc);
            when(statement.executeQuery(anyString())).thenAnswer(call -> {
                String sql = call.getArgument(0); queries.add(sql);
                if (sql.equals("select version()")) return rows(new String[]{"version"}, new int[]{Types.VARCHAR}, List.<Object[]>of(new Object[]{"PostgreSQL 16.0"}));
                if (memberFailure != null) throw memberFailure;
                if (sql.startsWith("select count(") && sql.contains("\"product\""))
                    return rows(new String[]{"c0"}, new int[]{Types.INTEGER}, List.<Object[]>of(new Object[]{productName == null ? 0 : 1}));
                if (!sql.contains("\"product_id\"") || !sql.contains("\"product_name\"") || !sql.contains("\"product\""))
                    throw new AssertionError("Unexpected native SQL: " + sql);
                List<Object[]> values = productName == null || sql.matches("(?s).*\\b99\\b.*") ? List.of() : List.<Object[]>of(new Object[]{1, productName});
                return rows(new String[]{"c0", "c1"}, new int[]{Types.INTEGER, Types.VARCHAR}, values);
            });
            return statement;
        }
    }
    static CachedRowSet rows(String[] columns, int[] types, List<Object[]> values) throws Exception {
        var metadata = new RowSetMetaDataImpl(); metadata.setColumnCount(columns.length);
        for (int i = 0; i < columns.length; i++) { metadata.setColumnName(i + 1, columns[i]); metadata.setColumnType(i + 1, types[i]); }
        var rows = RowSetProvider.newFactory().createCachedRowSet(); rows.setMetaData(metadata);
        for (var value : values) {
            rows.moveToInsertRow(); for (int i = 0; i < value.length; i++) rows.updateObject(i + 1, value[i]); rows.insertRow();
        }
        rows.moveToCurrentRow(); rows.beforeFirst(); return rows;
    }
    private static <T> T proxy(Class<T> type) { return mock(type, withSettings().mockMaker(MockMakers.PROXY)); }
}
