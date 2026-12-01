package org.cubitus.server.model;

import java.util.*;
public record ManagedLevel(UUID id, UUID hierarchyId, String asslId, String name, UUID attributeId, int ordinal) {
    public ManagedLevel {
        ManagedModel.identity(id, hierarchyId, asslId, name); Objects.requireNonNull(attributeId);
        if (ordinal < 0) throw ManagedModel.invalid();
    }
}
