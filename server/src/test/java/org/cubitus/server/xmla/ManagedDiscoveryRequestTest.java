package org.cubitus.server.xmla;

import java.util.List;
import java.util.Map;
import mondrian.xmla.XmlaRequest;
import org.cubitus.server.ddl.AsslObjectType;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ManagedDiscoveryRequestTest {
    private static XmlaRequest request(Map<String, Object> restrictions) {
        var input = mock(XmlaRequest.class, withSettings().mockMaker(MockMakers.PROXY));
        when(input.getRestrictions()).thenReturn(restrictions);
        return input;
    }
    @Test public void standardNestedRestrictionsProduceTypedPath() {
        var result = ManagedDiscoveryRequest.from(request(Map.of("DatabaseID", List.of("db"),
            "CubeID", List.of("sales"), "MeasureGroupID", List.of("orders"),
            "ObjectExpansion", List.of("ExpandFull"))));
        assertEquals(List.of(AsslObjectType.DATABASE, AsslObjectType.CUBE, AsslObjectType.MEASURE_GROUP),
            result.target().segments().stream().map(segment -> segment.type()).toList());
        assertEquals("orders", result.target().last().id());
        assertEquals(ManagedDiscoveryRequest.Expansion.EXPAND_FULL, result.expansion());
    }
    @Test public void fixedServerRoleIsTheOnlyServerScopedTarget() {
        var result = ManagedDiscoveryRequest.from(request(Map.of("RoleID", List.of("Administrators"))));
        assertEquals(AsslObjectType.ROLE, result.target().last().type());
        assertEquals("Administrators", result.target().last().id());
        assertThrows(IllegalArgumentException.class,
            () -> ManagedDiscoveryRequest.from(request(Map.of("RoleID", List.of("other")))));
    }
    @Test public void conflictsMissingAncestorsDuplicatesAndUnsupportedTargetsFailClosed() {
        for (Map<String, Object> restrictions : List.<Map<String, Object>>of(
            Map.of(), Map.of("DatabaseID", List.of("db"), "MeasureGroupID", List.of("group")),
            Map.of("DatabaseID", List.of("db"), "CubeID", List.of("cube"), "DataSourceID", List.of("source")),
            Map.of("DatabaseID", List.of("db", "other")),
            Map.of("DatabaseID", List.of("db"), "MiningModelID", List.of("model")))) {
            assertThrows(IllegalArgumentException.class, () -> ManagedDiscoveryRequest.from(request(restrictions)));
        }
        Map<String, Object> nullExpansion = new java.util.HashMap<>();
        nullExpansion.put("DatabaseID", List.of("db")); nullExpansion.put("ObjectExpansion", null);
        assertThrows(IllegalArgumentException.class, () -> ManagedDiscoveryRequest.from(request(nullExpansion)));
    }
}
