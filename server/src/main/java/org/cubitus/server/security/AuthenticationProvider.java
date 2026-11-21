package org.cubitus.server.security;

public interface AuthenticationProvider {
    SecurityContext authenticate(String bearerToken) throws AuthenticationException;
}
