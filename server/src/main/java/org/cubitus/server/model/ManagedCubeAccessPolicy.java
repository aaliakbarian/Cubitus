package org.cubitus.server.model;

import java.util.*;
import java.util.function.Function;
import mondrian.olap.*;
import mondrian.olap.fun.BuiltinFunTable;
import mondrian.parser.JavaccParserValidatorImpl;
import mondrian.parser.MdxParserValidator;
import mondrian.server.Statement;
import org.cubitus.server.security.AccessDeniedException;

/** Immutable public registry; publication supplies a generation-specific policy. */
public final class ManagedCubeAccessPolicy {
    private final Map<UUID, Set<String>> publicCubes;
    private final Map<String, UUID> catalogs;
    private final Function<String, Optional<CompiledModel>> current;
    private final boolean managedOnly;
    public ManagedCubeAccessPolicy(List<CompiledModel> models) {
        Map<UUID, Set<String>> cubes = new HashMap<>(); Map<String, UUID> names = new HashMap<>();
        for (CompiledModel model : models) {
            if (cubes.put(model.databaseId(), model.queryable() ? model.publicCubeNames() : Set.of()) != null
                || names.put(model.catalogName(), model.databaseId()) != null) throw ManagedModel.invalid();
        }
        publicCubes = Map.copyOf(cubes); catalogs = Map.copyOf(names);
        current = ignored -> Optional.empty(); managedOnly = false;
    }
    private ManagedCubeAccessPolicy(Function<String, Optional<CompiledModel>> current) {
        publicCubes = Map.of(); catalogs = Map.of();
        this.current = Objects.requireNonNull(current); managedOnly = true;
    }
    public static ManagedCubeAccessPolicy managed(
        Function<String, Optional<CompiledModel>> current) {
        return new ManagedCubeAccessPolicy(current);
    }
    public boolean isManagedCatalog(String catalogName) {
        return catalogName != null
            && (catalogs.containsKey(catalogName) || current.apply(catalogName).isPresent());
    }
    public void requirePublicCube(UUID databaseId, String cubeName) {
        if (!publicCubes.getOrDefault(databaseId, Set.of()).contains(cubeName)) throw denied();
    }
    public void validateStatement(String catalogName, String mdx) {
        Optional<CompiledModel> live = managedOnly && catalogName != null
            ? current.apply(catalogName) : Optional.empty();
        if (managedOnly && live.isEmpty()) throw denied();
        if (!managedOnly && !catalogs.isEmpty()
            && (catalogName == null || !catalogs.containsKey(catalogName))) throw denied();
        if (!managedOnly && (catalogName == null || !catalogs.containsKey(catalogName))) return;
        if (mdx == null || mdx.isBlank()) return;
        UUID databaseId = live.map(CompiledModel::databaseId)
            .orElseGet(() -> catalogs.get(catalogName));
        Set<String> allowed = live.map(CompiledModel::publicCubeNames)
            .orElseGet(() -> publicCubes.getOrDefault(databaseId, Set.of()));
        // Capture FROM before Query construction/resolution. No schema lookup, evaluation, or source connection occurs.
        var parser = new JavaccParserValidatorImpl(new MdxParserValidator.QueryPartFactory() {
            @Override public Query makeQuery(Statement statement, Formula[] formulae, QueryAxis[] axes, String cube,
                Exp slicer, QueryPart[] cellProps, boolean strictValidation) {
                if (!allowed.contains(cube)) throw denied(); return null;
            }
            @Override public DmvQuery makeDmvQuery(String tableName, List<String> columns, Exp whereExpression) {
                throw denied();
            }
            @Override public DrillThrough makeDrillThrough(Query query, int maxRows, int firstRow, List<Exp> returns) { return null; }
            @Override public Explain makeExplain(QueryPart query) { return null; }
        });
        try { parser.parseInternal(null, mdx, false, BuiltinFunTable.instance(), false); }
        catch (RuntimeException | mondrian.parser.TokenMgrError invalid) { throw denied(); }
    }
    private static AccessDeniedException denied() { return new AccessDeniedException("Managed Cube access denied"); }
}
