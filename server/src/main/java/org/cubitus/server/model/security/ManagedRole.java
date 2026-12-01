package org.cubitus.server.model.security;

import java.util.*;
import java.util.function.Function;
import org.cubitus.server.ddl.AsslParseException;

/** Immutable database-scoped security aggregate with public stable grant targets. */
public record ManagedRole(UUID id, UUID databaseId, String asslId, String name, long definitionVersion,
    List<ManagedRoleMember> members, Optional<ManagedDatabasePermission> databasePermission,
    List<ManagedCubePermission> cubePermissions, List<ManagedDimensionPermission> dimensionPermissions) {
    public ManagedRole {
        identity(id, asslId, name, definitionVersion); Objects.requireNonNull(databaseId);
        members = members.stream().sorted(Comparator.comparing(ManagedRoleMember::issuer)
            .thenComparing(ManagedRoleMember::subject)).toList();
        if (new HashSet<>(members).size() != members.size()) throw invalid();
        Objects.requireNonNull(databasePermission);
        cubePermissions = ordered(cubePermissions, ManagedCubePermission::asslId);
        dimensionPermissions = ordered(dimensionPermissions, ManagedDimensionPermission::asslId);
        if (dimensionPermissions.stream().anyMatch(d -> d.dimensionUsageId() != null)) throw invalid();
    }
    static void identity(UUID id, String asslId, String name, long version) {
        Objects.requireNonNull(id); text(asslId); text(name); if (version < 0) throw invalid();
    }
    static void text(String value) {
        if (value == null || value.isBlank() || value.length() > 65536 || value.chars().anyMatch(Character::isISOControl)) throw invalid();
    }
    static <T> List<T> ordered(List<T> values, Function<T,String> key) {
        var result = values.stream().sorted(Comparator.comparing(key)).toList();
        if (result.stream().map(key).distinct().count() != result.size()) throw invalid(); return result;
    }
    static AsslParseException invalid() {
        return new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE, "Unsupported managed security definition or target");
    }
}
