package org.cubitus.server.security;

import java.util.concurrent.CompletableFuture;
import org.junit.Test;
import static org.junit.Assert.*;

public class RequestSecurityContextTest {
    private final SecurityContext context = new SecurityContext("https://issuer.example", "opaque-Subject");

    @Test public void requireWithoutScopeFailsClosed() {
        assertThrows(SecurityException.class, RequestSecurityContext::require);
        assertThrows(NullPointerException.class, () -> RequestSecurityContext.open(null));
    }

    @Test public void openMakesContextAvailableUntilClose() {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            assertSame(context, RequestSecurityContext.require());
            CompletableFuture.runAsync(() -> assertThrows(SecurityException.class, RequestSecurityContext::require)).join();
        }
        assertThrows(SecurityException.class, RequestSecurityContext::require);
    }

    @Test public void closeClearsAfterExceptionAndIsIdempotent() {
        RequestSecurityContext.Scope scope = RequestSecurityContext.open(context);
        assertThrows(IllegalStateException.class, () -> {
            try (scope) { throw new IllegalStateException("downstream"); }
        });
        scope.close();
        assertThrows(SecurityException.class, RequestSecurityContext::require);
        try (RequestSecurityContext.Scope next = RequestSecurityContext.open(context)) {
            scope.close();
            assertSame(context, RequestSecurityContext.require());
        }
    }

    @Test public void nestedScopeIsRejected() {
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            assertThrows(IllegalStateException.class, () -> RequestSecurityContext.open(new SecurityContext("issuer", "other")));
            assertSame(context, RequestSecurityContext.require());
            CompletableFuture.runAsync(() -> assertThrows(IllegalStateException.class, scope::close)).join();
            assertSame(context, RequestSecurityContext.require());
        }
    }
}
