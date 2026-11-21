package org.cubitus.server.security;

import java.util.Objects;

/** Identity bridge bounded to one synchronous XMLA invocation on its request thread. */
public final class RequestSecurityContext {
    private static final ThreadLocal<SecurityContext> CURRENT = new ThreadLocal<>();

    private RequestSecurityContext() { }

    public static Scope open(SecurityContext context) {
        Objects.requireNonNull(context);
        if (CURRENT.get() != null) {
            throw new IllegalStateException("Security scope already open");
        }
        CURRENT.set(context);
        return new Scope() {
            private final Thread owner = Thread.currentThread();
            private boolean closed;

            @Override public void close() {
                if (Thread.currentThread() != owner) {
                    throw new IllegalStateException("Security scope belongs to another thread");
                }
                if (!closed) {
                    CURRENT.remove();
                    closed = true;
                }
            }
        };
    }

    public static SecurityContext require() {
        SecurityContext context = CURRENT.get();
        if (context == null) {
            throw new SecurityException("Authentication required");
        }
        return context;
    }

    public interface Scope extends AutoCloseable {
        @Override void close();
    }
}
