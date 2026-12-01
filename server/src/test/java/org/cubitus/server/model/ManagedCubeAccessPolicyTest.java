package org.cubitus.server.model;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.cubitus.server.security.AccessDeniedException;
import org.junit.Test;
import static org.cubitus.server.model.ModelFixtures.*;
import static org.junit.Assert.*;

public class ManagedCubeAccessPolicyTest {
    private final CompiledModel compiled = new MondrianModelCompiler().compile(complete(), 1);
    private final ManagedCubeAccessPolicy policy = new ManagedCubeAccessPolicy(List.of(compiled));
    @Test public void registryContainsOnlyExactPublicCubeNames() {
        assertTrue(policy.isManagedCatalog("Catalog")); assertFalse(policy.isManagedCatalog("External"));
        policy.requirePublicCube(DB, "Sales");
        for (String name : List.of(compiled.backingCubeNames().iterator().next(), "Unknown", "sales")) {
            Exception failure = assertThrows(AccessDeniedException.class, () -> policy.requirePublicCube(DB, name));
            assertFalse(failure.getMessage().contains(name));
        }
        assertThrows(AccessDeniedException.class, () -> policy.requirePublicCube(id(99), "Sales"));
    }
    @Test public void malformedLexicalInputCannotEchoBackingNamesThroughThePolicy() {
        String backing = compiled.backingCubeNames().iterator().next();
        Exception failure = assertThrows(AccessDeniedException.class,
            () -> policy.validateStatement("Catalog", "SELECT {} ON 0 FROM [" + backing));
        assertFalse(failure.getMessage().contains(backing)); assertNull(failure.getCause());
    }
    @Test public void realMdxParserRejectsDirectSelectDrillThroughAndExplainBeforeAnyConnection() {
        String backing = compiled.backingCubeNames().iterator().next();
        for (String prefix : List.of("", "DRILLTHROUGH ", "EXPLAIN PLAN FOR ")) {
            assertThrows(AccessDeniedException.class, () -> policy.validateStatement("Catalog",
                prefix + "SELECT {[Measures].[Revenue]} ON COLUMNS FROM [" + backing + "]"));
        }
        policy.validateStatement("Catalog", "SELECT {[Measures].[Revenue]} ON COLUMNS FROM [Sales]");
        policy.validateStatement("Catalog", "/* FROM [private] */ SELECT {[Measures].[Revenue]} ON 0 FROM [Sales]");
    }
    @Test public void parserHonorsEscapedIdentifiersAndExternalCatalogsBypassManagedPolicy() {
        new ManagedCubeAccessPolicy(List.of()).validateStatement("External", "SELECT FROM [__cubitus_mg_external]");
        assertThrows(AccessDeniedException.class, () -> policy.validateStatement("Catalog", "SELECT {} ON 0 FROM [Sales]]private]"));
        assertThrows(AccessDeniedException.class, () -> policy.validateStatement("Catalog", "SELECT {} ON 0 FROM [Sales] garbage"));
    }
    @Test public void managedStatementsCannotBypassTheBoundaryByOmittingCatalogWhileExternalModeCan() {
        assertFalse(policy.isManagedCatalog(null));
        String mdx = "SELECT {} ON 0 FROM [" + compiled.backingCubeNames().iterator().next() + "]";
        assertThrows(AccessDeniedException.class, () -> policy.validateStatement(null, mdx));
        assertThrows(AccessDeniedException.class, () -> policy.validateStatement("", mdx));
        new ManagedCubeAccessPolicy(List.of()).validateStatement(null, mdx);
    }
    @Test public void managedStatementsCannotBypassTheBoundaryWithAnUnknownCatalogAlias() {
        String mdx = "SELECT {} ON 0 FROM [" + compiled.backingCubeNames().iterator().next() + "]";
        for (String catalog : List.of("Unknown", "catalog", " Catalog ")) {
            assertThrows(AccessDeniedException.class, () -> policy.validateStatement(catalog, mdx));
        }
    }
    @Test public void publicationDerivedPolicyConsultsCurrentModelForEveryStatement() {
        AtomicReference<CompiledModel> current = new AtomicReference<>(compiled);
        ManagedCubeAccessPolicy live = ManagedCubeAccessPolicy.managed(catalog ->
            "Catalog".equals(catalog) ? Optional.of(current.get()) : Optional.empty());
        live.validateStatement("Catalog", "SELECT {} ON 0 FROM [Sales]");
        CompiledModel replacement = new CompiledModel(compiled.databaseId(), compiled.catalogName(), 2,
            Optional.of("<Schema name='Catalog'/>") , Set.of("Inventory"), Set.of("private"), compiled.runtimeSource());
        current.set(replacement);
        assertThrows(AccessDeniedException.class,
            () -> live.validateStatement("Catalog", "SELECT {} ON 0 FROM [Sales]"));
        live.validateStatement("Catalog", "SELECT {} ON 0 FROM [Inventory]");
        assertThrows(AccessDeniedException.class,
            () -> live.validateStatement("Unknown", "SELECT {} ON 0 FROM [Inventory]"));
    }
}
