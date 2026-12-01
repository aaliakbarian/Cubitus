package org.cubitus.server.authorization;

/** PROCESS is persisted for ASSL compatibility only; it authorizes no executable operation. */
public enum OperationalPermission {
    ADMINISTER, READ_DEFINITION, PROCESS
}
