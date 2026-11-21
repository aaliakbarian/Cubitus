package org.cubitus.server.security;

public record SecurityContext(String issuer, String subject) {
    public static final String REQUEST_ATTRIBUTE = SecurityContext.class.getName();
}
