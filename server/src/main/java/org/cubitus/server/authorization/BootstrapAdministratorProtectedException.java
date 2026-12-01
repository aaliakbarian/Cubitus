package org.cubitus.server.authorization;

/** The locked fixed bootstrap membership cannot be removed by an administrator. */
public final class BootstrapAdministratorProtectedException extends IllegalArgumentException {
    public BootstrapAdministratorProtectedException() {
        super("Bootstrap administrator cannot be removed");
    }
}
