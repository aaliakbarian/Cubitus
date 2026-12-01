package org.cubitus.server.metadata.jdbc;

public record MetadataMigration(int version, String description, String checksum, String resourceName) {
    public MetadataMigration {
        if (version < 1 || description == null || description.isBlank() || checksum == null
            || !checksum.matches("[a-f0-9]{64}") || resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Invalid metadata migration");
        }
    }
}
