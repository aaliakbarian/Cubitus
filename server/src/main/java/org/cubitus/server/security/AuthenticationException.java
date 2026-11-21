package org.cubitus.server.security;

/** Coarse authentication failure; library causes and credentials are not retained. */
public final class AuthenticationException extends Exception {
    public AuthenticationException(String category) {
        super(category);
    }
}
