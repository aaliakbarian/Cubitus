package org.cubitus.server.model;

import java.util.*;
public record ManagedDimensionAttribute(UUID id, UUID dimensionId, String asslId, String name, UUID relationId,
    String keyColumn, String nameColumn, String dataType, String nameColumnDataType) {
    public ManagedDimensionAttribute(UUID id, UUID dimensionId, String asslId, String name, UUID relationId,
        String keyColumn, String nameColumn, String dataType) {
        this(id, dimensionId, asslId, name, relationId, keyColumn, nameColumn, dataType, null);
    }
    public ManagedDimensionAttribute {
        ManagedModel.identity(id, dimensionId, asslId, name); Objects.requireNonNull(relationId); ManagedModel.text(keyColumn);
        if (nameColumn != null) ManagedModel.text(nameColumn);
        if (nameColumnDataType != null) {
            if (nameColumn == null || !supportsNameColumnDataType(nameColumnDataType)) throw ManagedModel.invalid();
        }
        if (!Set.of("String", "Numeric", "Integer", "Boolean", "Date", "Time", "Timestamp").contains(dataType)) throw ManagedModel.invalid();
    }
    public static boolean supportsNameColumnDataType(String value) {
        return Set.of("String", "Numeric", "Integer", "Boolean", "Date", "Time", "Timestamp").contains(value);
    }
}
