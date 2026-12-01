package mondrian.rolap;

import java.util.*;
import mondrian.olap.MondrianDef;
import org.mockito.MockMakers;
import static org.mockito.Mockito.*;

/** Test-only package access to the actual join consumer; no SQL execution or warehouse connection. */
public final class ManagedRelationRuntimeProbe {
    private ManagedRelationRuntimeProbe() { }

    public static List<String> effectiveConditions(MondrianDef.RelationOrJoin relation, String rootAlias) {
        RolapSchema schema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        MondrianDef.Table fact = new MondrianDef.Table();
        fact.name = "runtime_probe_fact"; fact.alias = "runtime_probe_fact";
        RolapStar star = new RolapStar(schema, null, fact);
        star.getFactTable().addJoin(null, relation, new RolapStar.Condition(
            new MondrianDef.Column(fact.alias, "id"), new MondrianDef.Column(rootAlias, "id")));
        List<String> conditions = new ArrayList<>();
        Deque<RolapStar.Table> tables = new ArrayDeque<>(star.getFactTable().getChildren());
        while (!tables.isEmpty()) {
            RolapStar.Table table = tables.removeFirst();
            RolapStar.Condition condition = table.getJoinCondition();
            MondrianDef.Column left = (MondrianDef.Column) condition.getLeft();
            MondrianDef.Column right = (MondrianDef.Column) condition.getRight();
            if (!left.table.equals(fact.alias)) conditions.add(left.table + "." + left.name + " = " + right.table + "." + right.name);
            tables.addAll(table.getChildren());
        }
        Collections.sort(conditions);
        return List.copyOf(conditions);
    }
}
