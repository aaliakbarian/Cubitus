package org.cubitus.server.ddl;

/** The supported major-object hierarchy, expressed using standard ASSL names. */
public enum AsslObjectType {
    DATABASE("Database", "DatabaseID"), DATA_SOURCE("DataSource", "DataSourceID"),
    DATA_SOURCE_VIEW("DataSourceView", "DataSourceViewID"), CUBE("Cube", "CubeID"),
    MEASURE_GROUP("MeasureGroup", "MeasureGroupID"), MEASURE("Measure", "MeasureID"),
    DIMENSION("Dimension", "DimensionID"), CUBE_DIMENSION("Dimension", "CubeDimensionID"),
    DIMENSION_ATTRIBUTE("Attribute", "AttributeID"), HIERARCHY("Hierarchy", "HierarchyID"),
    LEVEL("Level", "LevelID"), ROLE("Role", "RoleID"),
    DATABASE_PERMISSION("DatabasePermission", "DatabasePermissionID"),
    CUBE_PERMISSION("CubePermission", "CubePermissionID"),
    DIMENSION_PERMISSION("DimensionPermission", "DimensionPermissionID"),
    CUBE_DIMENSION_PERMISSION("CubeDimensionPermission", "CubeDimensionPermissionID"),
    ATTRIBUTE_PERMISSION("AttributePermission", "AttributePermissionID");
    private final String elementName;
    private final String pathName;
    AsslObjectType(String elementName, String pathName) { this.elementName = elementName; this.pathName = pathName; }
    public String elementName() { return elementName; }
    public String pathName() { return pathName; }
    public boolean acceptsParent(AsslObjectType parent) {
        return switch (this) {
        case DATABASE -> parent == null;
        case ROLE -> parent == null || parent == DATABASE;
        case DATA_SOURCE, DATA_SOURCE_VIEW, CUBE, DIMENSION, DATABASE_PERMISSION -> parent == DATABASE;
        case MEASURE_GROUP, CUBE_DIMENSION, CUBE_PERMISSION -> parent == CUBE;
        case MEASURE -> parent == MEASURE_GROUP;
        case DIMENSION_ATTRIBUTE, HIERARCHY -> parent == DIMENSION;
        case DIMENSION_PERMISSION -> parent == DIMENSION || parent == CUBE_PERMISSION;
        case LEVEL -> parent == HIERARCHY;
        case CUBE_DIMENSION_PERMISSION -> parent == CUBE_DIMENSION || parent == CUBE_PERMISSION;
        case ATTRIBUTE_PERMISSION -> parent == DIMENSION_PERMISSION || parent == CUBE_DIMENSION_PERMISSION;
        };
    }
}
