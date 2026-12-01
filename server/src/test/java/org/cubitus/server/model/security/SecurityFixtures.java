package org.cubitus.server.model.security;

import java.util.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.*;

final class SecurityFixtures {
    static final UUID DB = id(1), CUBE = id(2), DIMENSION = id(3), ATTRIBUTE = id(4), USAGE = id(5), GROUP = id(6), ROLE = id(7);
    static UUID id(long value) { return new UUID(0, value); }
    static ManagedModel model() {
        var attribute = new ManagedDimensionAttribute(ATTRIBUTE, DIMENSION, "Name", "Name", id(30), "id", "name", "String");
        var dimension = new ManagedDimension(DIMENSION, DB, "Customer", "Customer", id(31), id(30), "id", 0, List.of(attribute), List.of());
        var group = new ManagedMeasureGroup(GROUP, CUBE, "Group", "Group", id(32), id(31), id(33), "id", 0,
            List.of(), List.of(new ManagedDimensionUsage(USAGE, GROUP, DIMENSION, "Customer", "customer_id", ATTRIBUTE)));
        var cube = new ManagedCube(CUBE, DB, "Sales", "Sales", id(31), 0, List.of(group));
        return new ManagedModel(ManagedDatabase.create(DB, "Db", "Db"), List.of(), List.of(), List.of(dimension), List.of(cube));
    }
    static ManagedAttributePermission attribute(Optional<List<String>> allowed, Optional<List<String>> denied, boolean totals) {
        return new ManagedAttributePermission(id(10), "a", "A", 0, ATTRIBUTE, ManagedCubePermission.Read.ALLOWED, allowed, denied, totals);
    }
    static ManagedRole role(List<ManagedAttributePermission> attributes) {
        var dimension = new ManagedDimensionPermission(id(11), "d", "D", 0, DIMENSION, USAGE, ManagedCubePermission.Read.ALLOWED, attributes);
        var cube = new ManagedCubePermission(id(12), "c", "C", 0, CUBE, ManagedCubePermission.Read.ALLOWED, List.of(dimension));
        return new ManagedRole(ROLE, DB, "r", "Readers", 0, List.of(new ManagedRoleMember("issuer", "Subject")),
            Optional.of(new ManagedDatabasePermission(id(13), "db", "DB", 0, false, true, true)), List.of(cube), List.of());
    }
}
