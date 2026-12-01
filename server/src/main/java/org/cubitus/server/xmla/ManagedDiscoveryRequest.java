package org.cubitus.server.xmla;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import mondrian.xmla.XmlaRequest;
import org.cubitus.server.ddl.AsslObjectPath;
import org.cubitus.server.ddl.AsslObjectType;

/** A validated public ASSL target and requested depth. */
public record ManagedDiscoveryRequest(AsslObjectPath target, Expansion expansion) {
    public enum Expansion { REFERENCE_ONLY, OBJECT_PROPERTIES, EXPAND_OBJECT, EXPAND_FULL }
    public ManagedDiscoveryRequest { Objects.requireNonNull(target); Objects.requireNonNull(expansion); }

    public static ManagedDiscoveryRequest from(XmlaRequest request) {
        Map<String, Object> restrictions = request.getRestrictions();
        if (!Set.of("DatabaseID", "ObjectExpansion", "DataSourceID", "DataSourceViewID", "DimensionID",
            "CubeID", "MeasureGroupID", "DimensionPermissionID", "RoleID", "DatabasePermissionID",
            "CubePermissionID").containsAll(restrictions.keySet())) throw invalid();
        String database = one(restrictions, "DatabaseID", false);
        String role = one(restrictions, "RoleID", false);
        String depth = one(restrictions, "ObjectExpansion", false);
        Expansion expansion = depth == null ? Expansion.EXPAND_OBJECT : switch (depth) {
            case "ReferenceOnly" -> Expansion.REFERENCE_ONLY;
            case "ObjectProperties" -> Expansion.OBJECT_PROPERTIES;
            case "ExpandObject" -> Expansion.EXPAND_OBJECT;
            case "ExpandFull" -> Expansion.EXPAND_FULL;
            default -> throw invalid();
        };
        if (database == null) {
            if (!"Administrators".equals(role) || restrictions.keySet().stream()
                .anyMatch(key -> !Set.of("RoleID", "ObjectExpansion").contains(key))) throw invalid();
            return new ManagedDiscoveryRequest(new AsslObjectPath(List.of(
                new AsslObjectPath.Segment(AsslObjectType.ROLE, role))), expansion);
        }
        var segments = new java.util.ArrayList<AsslObjectPath.Segment>();
        segments.add(new AsslObjectPath.Segment(AsslObjectType.DATABASE, database));
        String cube = one(restrictions, "CubeID", false);
        String dimension = one(restrictions, "DimensionID", false);
        String group = one(restrictions, "MeasureGroupID", false);
        String dimensionPermission = one(restrictions, "DimensionPermissionID", false);
        String cubePermission = one(restrictions, "CubePermissionID", false);
        String dbPermission = one(restrictions, "DatabasePermissionID", false);
        String source = one(restrictions, "DataSourceID", false);
        String view = one(restrictions, "DataSourceViewID", false);
        int roots = (cube == null ? 0 : 1) + (dimension == null ? 0 : 1) + (role == null ? 0 : 1)
            + (source == null ? 0 : 1) + (view == null ? 0 : 1) + (dbPermission == null ? 0 : 1);
        if (roots > 1 || group != null && cube == null || cubePermission != null && cube == null
            || group != null && cubePermission != null
            || dimensionPermission != null && dimension == null && cubePermission == null) throw invalid();
        if (source != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.DATA_SOURCE, source));
        if (view != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.DATA_SOURCE_VIEW, view));
        if (role != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.ROLE, role));
        if (dbPermission != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.DATABASE_PERMISSION, dbPermission));
        if (dimension != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.DIMENSION, dimension));
        if (cube != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.CUBE, cube));
        if (group != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.MEASURE_GROUP, group));
        if (cubePermission != null) segments.add(new AsslObjectPath.Segment(AsslObjectType.CUBE_PERMISSION, cubePermission));
        if (dimensionPermission != null) segments.add(new AsslObjectPath.Segment(
            AsslObjectType.DIMENSION_PERMISSION, dimensionPermission));
        return new ManagedDiscoveryRequest(new AsslObjectPath(segments), expansion);
    }
    private static String one(Map<String, Object> restrictions, String key, boolean required) {
        Object value = restrictions.get(key);
        if (value == null && !required && !restrictions.containsKey(key)) return null;
        if (!(value instanceof List<?> list) || list.size() != 1
            || !(list.get(0) instanceof String text) || text.isBlank()) throw invalid();
        return text;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid managed discovery restrictions"); }
}
