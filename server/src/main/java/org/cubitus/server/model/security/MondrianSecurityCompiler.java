package org.cubitus.server.model.security;

import java.util.*;
import java.util.function.Function;
import mondrian.olap.MondrianDef;
import org.cubitus.server.model.*;
import static org.cubitus.server.model.security.ManagedCubePermission.Read;

/** Lossless projection to existing Mondrian grants. No role fallback or new grant semantics. */
public final class MondrianSecurityCompiler {
    public record MemberTarget(UUID databaseId, UUID cubeId, UUID dimensionId, UUID attributeId,
        String dimensionName, String hierarchyName, String levelName) { }
    public interface MemberLookup {
        /** Authoritatively binds a unique name to the exact stable target IDs; historical input names require known identity, never a spelling guess. */
        boolean exists(MemberTarget target, String canonicalUniqueName);
        /** Authoritative canonical All member for this hierarchy, required to preserve DeniedSet's positive baseline. */
        default Optional<String> allMember(MemberTarget target) { return Optional.empty(); }
        /** Lossless projection to current canonical members, including stable-target renames or another hierarchy carrying the attribute. */
        default List<String> project(MemberTarget target, String canonicalUniqueName) {
            return exists(target, canonicalUniqueName) ? List.of(canonicalUniqueName) : List.of();
        }
    }
    private final String issuer; private final MemberLookup members;
    /** Offline authoring validates structure; selected native roles resolve members at the request boundary. */
    public MondrianSecurityCompiler(String trustedIssuer) {
        new ManagedRoleMember(trustedIssuer, "validation"); issuer = trustedIssuer; members = null;
    }
    public MondrianSecurityCompiler(String trustedIssuer, MemberLookup members) {
        new ManagedRoleMember(trustedIssuer, "validation"); issuer = trustedIssuer; this.members = Objects.requireNonNull(members);
    }
    public ManagedModelSecurityProjection apply(ManagedModel model, List<ManagedRole> roles) {
        Objects.requireNonNull(model); List<MondrianDef.Role> result = new ArrayList<>(); Set<UUID> ids = new HashSet<>();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), normalized = new HashSet<>(), assl = new HashSet<>();
        Map<UUID,ManagedCube> cubes = index(model.cubes(), ManagedCube::id);
        Map<UUID,ManagedDimension> dimensions = index(model.dimensions(), ManagedDimension::id);
        for (ManagedRole role : roles.stream().sorted(Comparator.comparing(ManagedRole::asslId)).toList()) {
            if (!role.databaseId().equals(model.database().id()) || !ids.add(role.id()) || !assl.add(role.asslId())
                || !names.add(role.name()) || !normalized.add(mondrian.olap.Util.normalizeName(role.name()))) throw ManagedRole.invalid();
            MondrianDef.Role generated = new MondrianDef.Role(); generated.name = role.name();
            generated.members = role.members().stream().filter(m -> issuer.equals(m.issuer())).map(m -> {
                var member = new MondrianDef.RoleMember(); member.name = m.subject(); return member;
            }).toArray(MondrianDef.RoleMember[]::new);
            Map<UUID,ManagedDimensionPermission> defaults = index(role.dimensionPermissions(), ManagedDimensionPermission::dimensionId);
            for (var permission : defaults.values()) {
                var dimension = get(dimensions, permission.dimensionId());
                validateDimension(permission, dimension, dimension.name(), ids);
            }
            List<MondrianDef.CubeGrant> grants = new ArrayList<>(); Set<UUID> cubeTargets = new HashSet<>();
            role.databasePermission().ifPresent(p -> { if (!ids.add(p.id())) throw ManagedRole.invalid(); });
            for (var permission : role.cubePermissions()) {
                if (!ids.add(permission.id()) || !cubeTargets.add(permission.cubeId())) throw ManagedRole.invalid();
                ManagedCube cube = get(cubes, permission.cubeId()); Map<String,ManagedDimensionUsage> usages = new TreeMap<>();
                Map<UUID,ManagedDimensionUsage> byId = new HashMap<>();
                for (var group : cube.measureGroups()) for (var usage : group.dimensionUsages()) {
                    byId.put(usage.id(), usage); var previous = usages.putIfAbsent(usage.name(), usage);
                    if (previous != null && !previous.dimensionId().equals(usage.dimensionId())) throw ManagedRole.invalid();
                }
                Map<String,ManagedDimensionPermission> overrides = new HashMap<>();
                for (var dimensionPermission : permission.dimensions()) {
                    ManagedDimensionUsage usage = get(byId, dimensionPermission.dimensionUsageId());
                    if (!usage.dimensionId().equals(dimensionPermission.dimensionId())
                        || overrides.put(usage.name(), dimensionPermission) != null) throw ManagedRole.invalid();
                    validateDimension(dimensionPermission, get(dimensions, usage.dimensionId()), usage.name(), ids);
                }
                grants.add(cubeGrant(model, cube, cube.name(), permission.read(), usages.values(), dimensions, defaults, overrides));
                for (var group : cube.measureGroups()) grants.add(cubeGrant(model, cube,
                    MondrianModelCompiler.backingName(model.database().id(), group.id()), permission.read(),
                    group.dimensionUsages(), dimensions, defaults, overrides));
            }
            var schema = new MondrianDef.SchemaGrant(); schema.access = "custom"; schema.cubeGrants = grants.toArray(MondrianDef.CubeGrant[]::new);
            generated.schemaGrants = new MondrianDef.SchemaGrant[] {schema};
            if (members == null) org.cubitus.server.security.DeferredMemberGrants.defer(generated);
            result.add(generated);
        }
        return new ManagedModelSecurityProjection(model, result);
    }
    private void validateDimension(ManagedDimensionPermission permission, ManagedDimension dimension, String sourceName, Set<UUID> ids) {
        if (!ids.add(permission.id())) throw ManagedRole.invalid();
        Map<UUID,ManagedDimensionAttribute> attributes = index(dimension.attributes(), ManagedDimensionAttribute::id); Set<UUID> targets = new HashSet<>();
        for (var permissionAttribute : permission.attributes()) {
            if (!ids.add(permissionAttribute.id()) || !targets.add(permissionAttribute.attributeId())
                || !attributes.containsKey(permissionAttribute.attributeId())) throw ManagedRole.invalid();
            if (members == null) {
                var attribute = attributes.get(permissionAttribute.attributeId());
                var binding = permissionAttribute.binding().orElse(new ManagedAttributePermission.Binding(sourceName, attribute.name()));
                var source = new MemberTarget(dimension.databaseId(), null, dimension.id(), attribute.id(),
                    binding.dimensionName(), binding.attributeName(), binding.attributeName());
                for (String original : permissionAttribute.allowedSet().orElseGet(() -> permissionAttribute.deniedSet().orElse(List.of())))
                    verifyInput(source, original);
            }
        }
    }
    private MondrianDef.CubeGrant cubeGrant(ManagedModel model, ManagedCube publicCube, String runtimeCube, Read read,
        Collection<ManagedDimensionUsage> usages, Map<UUID,ManagedDimension> dimensions,
        Map<UUID,ManagedDimensionPermission> defaults, Map<String,ManagedDimensionPermission> overrides) {
        var cube = new MondrianDef.CubeGrant(); cube.cube = runtimeCube; cube.access = access(read);
        List<MondrianDef.DimensionGrant> dimensionGrants = new ArrayList<>(); List<MondrianDef.HierarchyGrant> hierarchyGrants = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var usage : usages.stream().sorted(Comparator.comparing(ManagedDimensionUsage::name)).toList()) {
            if (!seen.add(usage.name())) continue;
            ManagedDimension dimension = get(dimensions, usage.dimensionId());
            // ASSL explicitly overrides the database dimension's whole permission for a referenced cube dimension.
            ManagedDimensionPermission permission = overrides.getOrDefault(usage.name(), defaults.get(usage.dimensionId()));
            if (permission == null) continue;
            var grant = new MondrianDef.DimensionGrant(); grant.dimension = quote(usage.name()); grant.access = access(permission.read()); dimensionGrants.add(grant);
            for (var attributePermission : permission.attributes()) {
                var attribute = dimension.attributes().stream().filter(a -> a.id().equals(attributePermission.attributeId())).findFirst().orElseThrow(ManagedRole::invalid);
                String sourceName = permission.dimensionUsageId() == null ? dimension.name() : usage.name();
                hierarchyGrants.add(hierarchy(model, publicCube, usage, attributePermission, sourceName, attribute.name(), attribute.name(), "All"));
                // Every alternate hierarchy carrying this attribute must be restricted too, or the same data leaks through it.
                for (var hierarchy : dimension.hierarchies()) for (var level : hierarchy.levels()) if (level.attributeId().equals(attribute.id())) {
                    if (hierarchy.levels().size() != 1) throw ManagedRole.invalid();
                    hierarchyGrants.add(hierarchy(model, publicCube, usage, attributePermission, sourceName, hierarchy.name(), level.name(), hierarchy.allMemberName()));
                }
            }
        }
        cube.dimensionGrants = dimensionGrants.toArray(MondrianDef.DimensionGrant[]::new);
        cube.hierarchyGrants = hierarchyGrants.toArray(MondrianDef.HierarchyGrant[]::new); return cube;
    }
    private MondrianDef.HierarchyGrant hierarchy(ManagedModel model, ManagedCube cube, ManagedDimensionUsage usage,
        ManagedAttributePermission permission, String sourceName, String hierarchyName, String levelName, String allMemberName) {
        var target = new MemberTarget(model.database().id(), cube.id(), usage.dimensionId(), permission.attributeId(), usage.name(), hierarchyName, levelName);
        var grant = new MondrianDef.HierarchyGrant(); grant.hierarchy = members == null
            ? hierarchyReference(usage.name(), hierarchyName) : hierarchyUniqueName(usage.name(), hierarchyName);
        grant.rollupPolicy = permission.visualTotals() ? "partial" : "full";
        boolean restricted = permission.allowedSet().isPresent() || permission.deniedSet().isPresent();
        grant.access = restricted ? "custom" : access(permission.read()); List<MondrianDef.MemberGrant> projected = new ArrayList<>();
        if (permission.deniedSet().isPresent()) {
            if (allMemberName == null) throw ManagedRole.invalid(); String all;
            try { all = members == null ? grant.hierarchy + "." + quote(allMemberName)
                : members.allMember(target).orElseThrow(ManagedRole::invalid); }
            catch (RuntimeException failure) { throw ManagedRole.invalid(); }
            verify(target, all); projected.add(member(all, "all"));
        }
        Set<String> unique = new HashSet<>();
        for (String original : permission.allowedSet().orElseGet(() -> permission.deniedSet().orElse(List.of()))) {
            // Validate the source attribute's structural path before mapping its level into another hierarchy.
            var attribute = model.dimensions().stream().filter(d -> d.id().equals(usage.dimensionId())).findFirst().orElseThrow()
                .attributes().stream().filter(a -> a.id().equals(permission.attributeId())).findFirst().orElseThrow();
            var binding = permission.binding().orElse(new ManagedAttributePermission.Binding(sourceName, attribute.name()));
            var source = new MemberTarget(target.databaseId(), target.cubeId(), target.dimensionId(), target.attributeId(),
                binding.dimensionName(), binding.attributeName(), binding.attributeName()); verifyInput(source, original);
            List<String> names;
            try { names = members == null
                ? List.of(projectOffline(source, target, original))
                : List.copyOf(members.project(target, original)); } catch (RuntimeException failure) { throw ManagedRole.invalid(); }
            if (names.isEmpty()) throw ManagedRole.invalid();
            for (String name : names) {
                verify(target, name); if (!unique.add(name)) throw ManagedRole.invalid();
                projected.add(member(name, permission.allowedSet().isPresent() ? "all" : "none"));
            }
        }
        grant.memberGrants = projected.toArray(MondrianDef.MemberGrant[]::new); return grant;
    }
    private void verify(MemberTarget target, String name) {
        verifyInput(target, name);
        if (!name.startsWith(hierarchyUniqueName(target.dimensionName(), target.hierarchyName()) + ".")
            && !name.startsWith(hierarchyReference(target.dimensionName(), target.hierarchyName()) + ".")) throw ManagedRole.invalid();
    }
    private void verifyInput(MemberTarget target, String name) {
        if (name == null || !StaticMemberSetParser.parse("{" + name + "}").equals(List.of(name))) throw ManagedRole.invalid();
        for (var segment : mondrian.olap.Util.parseIdentifier(name))
            if (segment instanceof mondrian.olap.Id.KeySegment key && key.getKeyParts().size() != 1) throw ManagedRole.invalid();
        if (members == null) {
            String prefix = sourcePrefix(target, name);
            var suffix = mondrian.olap.Util.parseIdentifier(name.substring(prefix.length() + 1));
            if (suffix.size() < 1 || suffix.size() > 2 || suffix.size() == 2
                && (!(suffix.get(0) instanceof mondrian.olap.Id.NameSegment level) || !target.levelName().equals(level.getName())))
                throw ManagedRole.invalid();
            return;
        }
        try { if (!members.exists(target, name)) throw ManagedRole.invalid(); }
        catch (RuntimeException failure) { throw ManagedRole.invalid(); }
    }
    private static MondrianDef.MemberGrant member(String name, String access) {
        var result = new MondrianDef.MemberGrant(); result.member = name; result.access = access; return result;
    }
    private static String quote(String value) { return "[" + value.replace("]", "]]") + "]"; }
    private static String sourcePrefix(MemberTarget target, String name) {
        String publicReference = quote(target.dimensionName()) + "." + quote(target.hierarchyName());
        if (name.startsWith(publicReference + ".")) return publicReference;
        String legacyReference = quote(target.dimensionName() + "." + target.hierarchyName());
        if (!target.dimensionName().contains(".") && !target.hierarchyName().contains(".")
            && name.startsWith(legacyReference + ".")) return legacyReference;
        if (target.dimensionName().equals(target.hierarchyName())) {
            String legacyDefault = quote(target.dimensionName());
            if (name.startsWith(legacyDefault + ".")) return legacyDefault;
        }
        throw ManagedRole.invalid();
    }
    private static String projectOffline(MemberTarget source, MemberTarget target, String original) {
        String suffix = original.substring(sourcePrefix(source, original).length());
        String level = "." + quote(source.levelName()) + ".";
        if (suffix.startsWith(level)) suffix = "." + quote(target.levelName()) + suffix.substring(level.length() - 1);
        else if (!mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get() && suffix.startsWith(".&"))
            suffix = "." + quote(target.levelName()) + suffix;
        return hierarchyReference(target.dimensionName(), target.hierarchyName()) + suffix;
    }
    /** Rebase a stored static literal to current public source names without looking up a warehouse member. */
    public static String publicMember(ManagedAttributePermission permission, String currentDimension,
        String currentAttribute, String original) {
        var binding = permission.binding().orElse(new ManagedAttributePermission.Binding(currentDimension, currentAttribute));
        var source = new MemberTarget(null, null, null, null, binding.dimensionName(), binding.attributeName(), binding.attributeName());
        String suffix = original.substring(sourcePrefix(source, original).length());
        String oldLevel = "." + quote(binding.attributeName()) + ".";
        if (suffix.startsWith(oldLevel)) suffix = "." + quote(currentAttribute) + suffix.substring(oldLevel.length() - 1);
        return quote(currentDimension) + "." + quote(currentAttribute) + suffix;
    }
    /** Fully qualified native lookup references disambiguate a same-named hierarchy from the dimension's default. */
    private static String hierarchyReference(String dimension, String hierarchy) {
        return mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get()
            ? quote(dimension) + "." + quote(hierarchy) : quote(dimension + "." + hierarchy);
    }
    /** Match HierarchyBase's configured naming behavior without changing the inherited runtime setting. */
    private static String hierarchyUniqueName(String dimension, String hierarchy) {
        if (dimension.equals(hierarchy)) return quote(dimension);
        return mondrian.olap.MondrianProperties.instance().SsasCompatibleNaming.get()
            ? quote(dimension) + "." + quote(hierarchy) : quote(dimension + "." + hierarchy);
    }
    private static String access(Read read) { return read == Read.ALLOWED ? "all" : "none"; }
    private static <T> Map<UUID,T> index(List<T> values, Function<T,UUID> identity) {
        Map<UUID,T> result = new HashMap<>(); for (var value : values) if (result.put(identity.apply(value), value) != null) throw ManagedRole.invalid(); return result;
    }
    private static <T> T get(Map<UUID,T> values, UUID id) { T value = values.get(id); if (value == null) throw ManagedRole.invalid(); return value; }
}
