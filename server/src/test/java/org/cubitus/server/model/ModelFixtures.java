package org.cubitus.server.model;

import java.util.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.relational.*;

final class ModelFixtures {
    static final UUID DB = id(1), SOURCE = id(2), DSV = id(3), FACT = id(4), CUSTOMER = id(5);
    static final UUID CUBE = id(10), GROUP = id(11), DIMENSION = id(12), ATTRIBUTE = id(13), HIERARCHY = id(14);
    static UUID id(long value) { return new UUID(0, value); }
    static ManagedDataSource source(boolean executable) {
        return new ManagedDataSource(SOURCE, DB, "Warehouse", "Warehouse", "jdbc:postgresql://offline.invalid/warehouse",
            "org.postgresql.Driver", Map.of("user", "reader"), 0, executable);
    }
    static ManagedDataSourceView view() {
        return new ManagedDataSourceView(DSV, DB, "Dsv", "Dsv", SOURCE, 0, List.of(
            new PhysicalTable(FACT, SOURCE, "Fact", "public", "sales", "s", Set.of("id", "customer_id", "amount")),
            new PhysicalTable(CUSTOMER, SOURCE, "Customer", "public", "customer", "c", Set.of("id", "name"))),
            List.of(new LogicalPrimaryKey(id(6), "CustomerKey", CUSTOMER, "id")),
            List.of(new InnerRelationship(id(7), "SalesCustomer", FACT, "customer_id", CUSTOMER, "id")), List.of());
    }
    static ManagedDimension dimension() {
        return new ManagedDimension(DIMENSION, DB, "Customer", "Customer", DSV, CUSTOMER, "id", 0,
            List.of(new ManagedDimensionAttribute(ATTRIBUTE, DIMENSION, "CustomerName", "Customer name", CUSTOMER, "id", "name", "String")),
            List.of(new ManagedHierarchy(HIERARCHY, DIMENSION, "Customers", "Customers", true,
                List.of(new ManagedLevel(id(15), HIERARCHY, "CustomerLevel", "Customer", ATTRIBUTE, 0)))));
    }
    static ManagedMeasureGroup group(UUID id, String name, String measureName) {
        return new ManagedMeasureGroup(id, CUBE, name, name, SOURCE, DSV, FACT, "id", 0,
            List.of(new ManagedMeasure(new UUID(1, id.getLeastSignificantBits()), id, measureName, measureName,
                FACT, "amount", "sum", "Numeric", "#,##0.00")),
            List.of(new ManagedDimensionUsage(new UUID(2, id.getLeastSignificantBits()), id, DIMENSION, "Customer", "customer_id", ATTRIBUTE)));
    }
    static ManagedCube cube(List<ManagedMeasureGroup> groups) {
        return new ManagedCube(CUBE, DB, "Sales", "Sales", DSV, 0, groups);
    }
    static ManagedModel model(List<ManagedDataSource> sources, List<ManagedDataSourceView> views,
        List<ManagedDimension> dimensions, List<ManagedCube> cubes) {
        return new ManagedModel(ManagedDatabase.create(DB, "Database", "Catalog"), sources, views, dimensions, cubes);
    }
    static ManagedModel complete() {
        return model(List.of(source(true)), List.of(view()), List.of(dimension()), List.of(cube(List.of(group(GROUP, "SalesGroup", "Revenue")))));
    }
}
