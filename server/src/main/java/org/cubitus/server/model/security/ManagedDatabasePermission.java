package org.cubitus.server.model.security;

import java.util.UUID;
/** Operational flags only; Process is persisted and remains non-executable. */
public record ManagedDatabasePermission(UUID id, String asslId, String name, long definitionVersion,
    boolean administer, boolean readDefinition, boolean process) {
    public ManagedDatabasePermission { ManagedRole.identity(id, asslId, name, definitionVersion); }
}
