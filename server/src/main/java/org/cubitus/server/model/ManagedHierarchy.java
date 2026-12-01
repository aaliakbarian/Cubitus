package org.cubitus.server.model;

import java.util.*;
public record ManagedHierarchy(UUID id, UUID dimensionId, String asslId, String name, boolean hasAll,
    List<ManagedLevel> levels, String allMemberName) {
    public ManagedHierarchy(UUID id, UUID dimensionId, String asslId, String name, boolean hasAll,
        List<ManagedLevel> levels) { this(id, dimensionId, asslId, name, hasAll, levels, hasAll ? "All" : null); }
    public ManagedHierarchy {
        ManagedModel.identity(id, dimensionId, asslId, name);
        if (hasAll != (allMemberName != null) || allMemberName != null && allMemberName.isBlank())
            throw new IllegalArgumentException("Inconsistent all member");
        levels = levels.stream().sorted(Comparator.comparingInt(ManagedLevel::ordinal).thenComparing(ManagedLevel::asslId)).toList();
    }
}
