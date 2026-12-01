package org.cubitus.server.model.relational;

import java.util.*;
import mondrian.olap.MondrianDef;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.cubitus.server.model.relational.RelationalFixtures.*;

public class MondrianRelationCompilerTest {
    private final MondrianRelationCompiler compiler = new MondrianRelationCompiler();
    @Test public void compilesPhysicalViewAsNamedTableAndJoinsUsingExistingMondrianTypes() {
        MondrianDef.RelationOrJoin compiled = compiler.compile(new MondrianRelationCompiler.RelationRoot(valid(), SALES));
        assertTrue(compiled instanceof MondrianDef.Join);
        var join = (MondrianDef.Join) compiled;
        assertEquals("s", join.leftAlias); assertEquals("customer_id", join.leftKey);
        assertEquals("c", join.rightAlias); assertEquals("id", join.rightKey);
        var right = (MondrianDef.Table) join.right;
        assertEquals("public", right.schema); assertEquals("customer_view", right.name); assertEquals("c", right.alias);
        assertEquals("sales", ((MondrianDef.Table) join.left).name);
        assertFalse(compiled.toXML().contains("<SQL"));
        assertFalse(compiled.toXML().contains("SELECT"));
    }
    @Test public void outputIsDeterministicAcrossChildOrderingAndNestedKeysUseExplicitAliases() {
        var second = new InnerRelationship(new UUID(0, 13), "CustomerCountry", CUSTOMER, "country_id", COUNTRY, "id");
        var first = view(List.of(sales(), customer(), country()), List.of(join(), second), List.of());
        var reordered = view(List.of(country(), customer(), sales()), List.of(second, join()), List.of());
        var compiled = (MondrianDef.Join) compiler.compile(new MondrianRelationCompiler.RelationRoot(first, SALES));
        assertTrue(compiled.right instanceof MondrianDef.Join);
        assertEquals("c", compiled.rightAlias);
        assertEquals(compiler.compile(new MondrianRelationCompiler.RelationRoot(first, SALES)).toXML(),
            compiler.compile(new MondrianRelationCompiler.RelationRoot(reordered, SALES)).toXML());
    }
    @Test public void rejectsInvalidRootsCyclesAndUnresolvedColumnsBeforeEmittingAnyRuntimeRelation() {
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(new MondrianRelationCompiler.RelationRoot(valid(), new UUID(0, 99))));
        var invalid = view(List.of(sales(), customer()), List.of(new InnerRelationship(new UUID(0, 8), "SalesCustomer",
            SALES, "missing", CUSTOMER, "id")), List.of());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(new MondrianRelationCompiler.RelationRoot(invalid, SALES)));
        var cycle = view(List.of(sales(), customer()), List.of(join(),
            new InnerRelationship(new UUID(0, 13), "Back", CUSTOMER, "id", SALES, "id")), List.of());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(new MondrianRelationCompiler.RelationRoot(cycle, SALES)));
    }
    @Test public void endpointRootsPreserveBothJoinConditionsInTheActualRolapConsumer() {
        var path = threeRelationPath();
        var fromSales = compiler.compile(new MondrianRelationCompiler.RelationRoot(path, SALES));
        assertEquals(List.of("c.country_id = n.id", "s.customer_id = c.id"),
            mondrian.rolap.ManagedRelationRuntimeProbe.effectiveConditions(fromSales, "s"));
        var fromCountry = compiler.compile(new MondrianRelationCompiler.RelationRoot(path, COUNTRY));
        assertEquals(List.of("c.id = s.customer_id", "n.id = c.country_id"),
            mondrian.rolap.ManagedRelationRuntimeProbe.effectiveConditions(fromCountry, "n"));
    }
    @Test public void middleRootMustPreserveEffectiveRuntimeConditionsOrRejectBeforeRuntimeConstruction() {
        MondrianDef.RelationOrJoin compiled;
        try {
            compiled = compiler.compile(new MondrianRelationCompiler.RelationRoot(threeRelationPath(), CUSTOMER));
        } catch (IllegalArgumentException unsupported) {
            // A restricted adapter may reject this rooted shape, identifying the public managed object.
            assertTrue(unsupported.getMessage().contains("Customer"));
            return;
        }
        // Merely checking XML aliases misses addJoin's deepest-right-table alias rewrite.
        assertEquals(List.of("c.country_id = n.id", "c.id = s.customer_id"),
            mondrian.rolap.ManagedRelationRuntimeProbe.effectiveConditions(compiled, "c"));
    }
    @Test public void branchingBelowTheRequestedRootFailsAsUnsupportedBeforeRuntimeConstruction() {
        UUID region = new UUID(0, 30);
        var other = new PhysicalTable(region, SOURCE, "Region", "public", "region", "r", Set.of("id"));
        var path = threeRelationPath();
        var branched = view(List.of(sales(), customer(), country(), other), List.of(join(), path.relationships().get(0),
            new InnerRelationship(new UUID(0, 31), "CustomerRegion", CUSTOMER, "id", region, "id")), List.of());
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(new MondrianRelationCompiler.RelationRoot(branched, SALES)));
    }
    private static ManagedDataSourceView threeRelationPath() {
        return view(List.of(sales(), customer(), country()), List.of(join(),
            new InnerRelationship(new UUID(0, 13), "CustomerCountry", CUSTOMER, "country_id", COUNTRY, "id")), List.of());
    }
}
