package org.cubitus.server.security;

/** Marker for authenticated requests that may not access the selected catalog. */
public final class AccessDeniedException extends SecurityException {
    public AccessDeniedException(String message) {
        super(message);
    }
}
