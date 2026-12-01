package org.cubitus.server.model.relational;

import java.util.*;
import mondrian.olap.MondrianDef;

public final class MondrianRelationCompiler {
    public record RelationRoot(ManagedDataSourceView view, UUID relationId) {
        public RelationRoot { Objects.requireNonNull(view); Objects.requireNonNull(relationId); }
    }
    /** Join and Table share RelationOrJoin, not Relation, in the inherited Mondrian model. */
    public MondrianDef.RelationOrJoin compile(RelationRoot root) {
        new DataSourceViewValidator().validateStructure(root.view()).requireValid();
        Map<UUID, ManagedRelation> relations = new HashMap<>();
        Map<UUID, List<InnerRelationship>> edges = new HashMap<>();
        for (ManagedRelation relation : root.view().relations()) { relations.put(relation.id(), relation); edges.put(relation.id(), new ArrayList<>()); }
        if (!relations.containsKey(root.relationId())) throw new IllegalArgumentException("Unresolved relation root");
        for (InnerRelationship edge : root.view().relationships()) {
            edges.get(edge.leftRelationId()).add(edge); edges.get(edge.rightRelationId()).add(edge);
        }
        // An explicit post-order stack also handles long valid trees without overflowing the Java stack.
        record Visit(UUID id, UUID parent, boolean emit) { }
        Deque<Visit> visits = new ArrayDeque<>();
        Map<UUID, MondrianDef.RelationOrJoin> compiled = new HashMap<>();
        visits.push(new Visit(root.relationId(), null, false));
        while (!visits.isEmpty()) {
            Visit visit = visits.pop();
            if (!visit.emit()) {
                long children = edges.get(visit.id()).stream()
                    .filter(edge -> !other(edge, visit.id()).equals(visit.parent())).count();
                // addJoin returns the deepest right table: only a path rooted at its endpoint preserves key aliases.
                if (children > 1) throw new IllegalArgumentException("Unsupported branching relation at " + relations.get(visit.id()).asslId());
                visits.push(new Visit(visit.id(), visit.parent(), true));
                for (InnerRelationship edge : edges.get(visit.id())) {
                    UUID child = other(edge, visit.id());
                    if (!child.equals(visit.parent())) visits.push(new Visit(child, visit.id(), false));
                }
                continue;
            }
            ManagedRelation relation = relations.get(visit.id());
            MondrianDef.Table table = new MondrianDef.Table();
            table.schema = relation.schema(); table.name = relation.name(); table.alias = relation.alias();
            table.aggExcludes = new MondrianDef.AggExclude[0]; table.aggTables = new MondrianDef.AggTable[0]; table.tableHints = new MondrianDef.Hint[0];
            MondrianDef.RelationOrJoin result = table;
            for (InnerRelationship edge : edges.get(visit.id())) {
                UUID child = other(edge, visit.id()); if (child.equals(visit.parent())) continue;
                boolean left = edge.leftRelationId().equals(visit.id());
                result = new MondrianDef.Join(relation.alias(), left ? edge.leftColumn() : edge.rightColumn(), result,
                    relations.get(child).alias(), left ? edge.rightColumn() : edge.leftColumn(), compiled.get(child));
            }
            compiled.put(visit.id(), result);
        }
        return compiled.get(root.relationId());
    }
    private static UUID other(InnerRelationship edge, UUID id) {
        return edge.leftRelationId().equals(id) ? edge.rightRelationId() : edge.leftRelationId();
    }
}
