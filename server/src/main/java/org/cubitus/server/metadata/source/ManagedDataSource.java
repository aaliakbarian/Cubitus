package org.cubitus.server.metadata.source;

import java.util.*;

/** Public definition metadata contains no password or other secret property. */
public record ManagedDataSource(UUID id, UUID databaseId, String asslId, String name, String jdbcUrl,
    String driverClass, Map<String, String> properties, long definitionVersion, boolean executable) {
    public static final Set<String> PROPERTY_NAMES = Set.of("user", "ApplicationName", "connectTimeout",
        "socketTimeout", "ssl", "sslmode", "currentSchema");

    public ManagedDataSource {
        Objects.requireNonNull(id);
        Objects.requireNonNull(databaseId);
        if (asslId == null || asslId.isBlank() || name == null || name.isBlank() || definitionVersion < 0
            || jdbcUrl == null || !jdbcUrl.matches("jdbc:[a-z][a-z0-9]*://[A-Za-z0-9.\\-]+(?::[0-9]{1,5})?/[A-Za-z0-9_\\-]+")
            || driverClass == null || !driverClass.matches("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
            || properties == null || !PROPERTY_NAMES.containsAll(properties.keySet())
            || properties.values().stream().anyMatch(value -> value == null || value.length() > 1024
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("Invalid managed DataSource definition");
        }
        // Only simple, credential-free network URLs are supported; parameters and user-info are rejected.
        properties = Map.copyOf(properties);
    }

    @Override public String toString() {
        return "ManagedDataSource[id=" + id + ", databaseId=" + databaseId + ", definitionVersion=" + definitionVersion + "]";
    }
}
