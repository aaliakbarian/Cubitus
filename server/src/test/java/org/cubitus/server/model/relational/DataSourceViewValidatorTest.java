package org.cubitus.server.model.relational;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.cubitus.server.model.relational.RelationalFixtures.*;

public class DataSourceViewValidatorTest {
    private final DataSourceViewValidator validator = new DataSourceViewValidator();
    private DataSourceViewValidator.ValidationResult validate(ManagedDataSourceView view) {
        return validator.validate(view, db -> List.of(source(true)));
    }
    @Test public void acceptsResolvableOfflineBindingsAndRejectsMissingRelationColumnAndSource() {
        assertTrue(validate(valid()).valid());
        for (ColumnBinding bad : List.of(new ColumnBinding(new UUID(0, 12), "Revenue", ColumnBinding.Usage.MEASURE, SALES, "missing"),
            new ColumnBinding(new UUID(0, 12), "CustomerLevel", ColumnBinding.Usage.LEVEL, new UUID(0, 99), "id"),
            new ColumnBinding(new UUID(0, 12), "SalesFact", ColumnBinding.Usage.FACT, new UUID(0, 99), null))) {
            var result = validate(view(List.of(sales(), customer()), List.of(join()), List.of(bad)));
            assertFalse(result.valid());
            assertTrue(result.errors().stream().anyMatch(e -> e.objectId().equals(bad.objectId())));
        }
        assertFalse(validator.validate(valid(), db -> List.of()).valid());
        assertFalse(validator.validate(valid(), db -> List.of(new org.cubitus.server.metadata.source.ManagedDataSource(
            SOURCE, new UUID(0, 99), "Warehouse", "Warehouse", "jdbc:postgresql://offline.invalid/warehouse",
            "org.postgresql.Driver", Map.of(), 0, true))).valid());
    }
    @Test public void rejectsDuplicateAliasesCrossSourceKeysAndRelationshipReferences() {
        var duplicate = new PhysicalTable(CUSTOMER, SOURCE, "Customer", "public", "customer", "s", Set.of("id"));
        assertFalse(validate(view(List.of(sales(), duplicate), List.of(join()), List.of())).valid());
        var foreign = new PhysicalView(CUSTOMER, new UUID(0, 99), "Customer", "public", "customer", "c", Set.of("id"));
        assertFalse(validate(view(List.of(sales(), foreign), List.of(join()), List.of())).valid());
        assertFalse(validate(view(List.of(sales()), List.of(), List.of())).valid());
        assertFalse(validate(view(List.of(sales(), customer()), List.of(new InnerRelationship(new UUID(0, 8), "SalesCustomer",
            SALES, "missing", CUSTOMER, "id")), List.of())).valid());
        assertFalse(validate(view(List.of(sales(), customer()), List.of(new InnerRelationship(new UUID(0, 8), "SalesCustomer",
            SALES, "customer_id", new UUID(0, 99), "id")), List.of())).valid());
    }
    @Test public void rejectsCycleParallelEdgesAndSelfJoinsButAllowsAliasedPhysicalSelfJoin() {
        var second = new InnerRelationship(new UUID(0, 13), "CustomerCountry", CUSTOMER, "country_id", COUNTRY, "id");
        var third = new InnerRelationship(new UUID(0, 14), "CountrySales", COUNTRY, "id", SALES, "id");
        assertFalse(validate(view(List.of(sales(), customer(), country()), List.of(join(), second, third), List.of())).valid());
        assertFalse(validate(view(List.of(sales(), customer()), List.of(join(),
            new InnerRelationship(new UUID(0, 13), "DuplicatePath", SALES, "id", CUSTOMER, "id")), List.of())).valid());
        assertFalse(validate(view(List.of(sales(), customer()), List.of(new InnerRelationship(new UUID(0, 13), "Self",
            SALES, "id", SALES, "id")), List.of())).valid());
        var employee = new PhysicalTable(CUSTOMER, SOURCE, "Manager", "public", "sales", "manager", Set.of("id"));
        assertTrue(validate(view(List.of(sales(), employee), List.of(join()), List.of())).valid());
    }
    @Test public void enforcesExecutableSourceRulesWithoutRequiringWarehouseConnectivity() {
        var another = new org.cubitus.server.metadata.source.ManagedDataSource(new UUID(0, 90), DB, "Other", "Other",
            "jdbc:postgresql://offline.invalid/other", "org.postgresql.Driver", Map.of(), 0, true);
        assertFalse(validator.validate(valid(), db -> List.of(source(false), another)).valid());
        assertFalse(validator.validate(valid(), db -> List.of(source(true), another)).valid());
        // Metadata may be authored before any source has been selected as executable.
        assertTrue(validator.validate(valid(), db -> List.of(source(false))).valid());
    }
}
