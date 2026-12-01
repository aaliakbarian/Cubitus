package org.cubitus.server.model.security;

import java.util.*;
public record ManagedAttributePermission(UUID id, String asslId, String name, long definitionVersion,
    UUID attributeId, ManagedCubePermission.Read read, Optional<List<String>> allowedSet,
    Optional<List<String>> deniedSet, boolean visualTotals, Optional<Binding> binding) {
    public record Binding(String dimensionName, String attributeName) {
        public Binding { ManagedRole.text(dimensionName); ManagedRole.text(attributeName); }
    }
    public ManagedAttributePermission(UUID id, String asslId, String name, long definitionVersion,
        UUID attributeId, ManagedCubePermission.Read read, Optional<List<String>> allowedSet,
        Optional<List<String>> deniedSet, boolean visualTotals) {
        this(id, asslId, name, definitionVersion, attributeId, read, allowedSet, deniedSet, visualTotals, Optional.empty());
    }
    public ManagedAttributePermission bind(String dimensionName, String attributeName) {
        if (allowedSet.isEmpty() && deniedSet.isEmpty()) return this;
        return new ManagedAttributePermission(id, asslId, name, definitionVersion, attributeId, read,
            allowedSet, deniedSet, visualTotals, Optional.of(new Binding(dimensionName, attributeName)));
    }
    public ManagedAttributePermission {
        ManagedRole.identity(id, asslId, name, definitionVersion); Objects.requireNonNull(attributeId); Objects.requireNonNull(read);
        allowedSet = checked(allowedSet); deniedSet = checked(deniedSet); Objects.requireNonNull(binding);
        if (allowedSet.isPresent() && deniedSet.isPresent()
            || read == ManagedCubePermission.Read.NONE && (allowedSet.isPresent() || deniedSet.isPresent() || visualTotals)) throw ManagedRole.invalid();
    }
    private static Optional<List<String>> checked(Optional<List<String>> set) {
        Objects.requireNonNull(set);
        return set.map(values -> {
            List<String> canonical = StaticMemberSetParser.parse("{" + String.join(",", values) + "}");
            if (!canonical.equals(values)) throw ManagedRole.invalid(); return canonical;
        });
    }
}
