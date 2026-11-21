package org.cubitus.server.security;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class BearerAuthenticationFilterTest {
    private final HttpServletRequest request = mock(HttpServletRequest.class, withSettings().mockMaker(MockMakers.PROXY));
    private final HttpServletResponse response = mock(HttpServletResponse.class, withSettings().mockMaker(MockMakers.PROXY));
    private final StringWriter body = new StringWriter();
    private final Map<String, Object> attributes = new HashMap<>();

    private void headers(List<String> values) throws Exception {
        when(request.getHeaders("Authorization")).thenReturn(Collections.enumeration(values));
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        when(request.getAttribute(anyString())).thenAnswer(i -> attributes.get(i.getArgument(0)));
        doAnswer(i -> { attributes.put(i.getArgument(0), i.getArgument(1)); return null; })
            .when(request).setAttribute(anyString(), any());
        doAnswer(i -> { attributes.remove(i.getArgument(0)); return null; })
            .when(request).removeAttribute(anyString());
    }

    @Test public void missingDuplicateWrongSchemeAndBlankCredentialsReturn401() throws Exception {
        for (List<String> values : List.of(List.<String>of(), List.of("Bearer sample", "Bearer other"),
            List.of("Basic sample"), List.of("Bearer"), List.of("Bearer "), List.of("Bearer sample extra"),
            List.of("Bearer sample "), List.of("Bearer sample,other"))) {
            reset(response);
            headers(values);
            AtomicInteger calls = new AtomicInteger();
            new BearerAuthenticationFilter(token -> { fail("provider must not run"); return null; })
                .doFilter(request, response, (req, res) -> calls.incrementAndGet());
            assertEquals(0, calls.get());
            verify(response).setStatus(401);
            verify(response).setHeader("WWW-Authenticate", "Bearer");
            assertEquals("", body.toString());
            assertTrue(attributes.isEmpty());
        }
    }

    @Test public void providerFailureReturns401WithBearerChallengeAndNoDetails() throws Exception {
        headers(List.of("Bearer sample-secret-token"));
        new BearerAuthenticationFilter(token -> { throw new AuthenticationException("detailed-provider-message"); })
            .doFilter(request, response, (req, res) -> fail("chain must stop"));
        verify(response).setStatus(401);
        verify(response).setHeader("WWW-Authenticate", "Bearer");
        assertFalse(body.toString().contains("sample-secret-token"));
        assertFalse(body.toString().contains("detailed-provider-message"));
        verify(response, never()).sendError(anyInt(), anyString());
    }

    @Test public void validTokenStoresOnlySecurityContextAndInvokesChainOnce() throws Exception {
        headers(List.of("bEaReR sample-token"));
        SecurityContext context = new SecurityContext("https://issuer", "Exact-Subject");
        AtomicInteger calls = new AtomicInteger();
        new BearerAuthenticationFilter(token -> {
            assertEquals("sample-token", token);
            return context;
        }).doFilter(request, response, (req, res) -> {
            calls.incrementAndGet();
            assertEquals(Map.of(SecurityContext.REQUEST_ATTRIBUTE, context), attributes);
            assertThrows(SecurityException.class, RequestSecurityContext::require);
        });
        assertEquals(1, calls.get());
        assertTrue(attributes.isEmpty());
        verifyNoInteractions(response);
    }

    @Test public void contextAttributeIsRemovedAfterSuccessAndFailure() throws Exception {
        headers(List.of("Bearer sample-token"));
        SecurityContext context = new SecurityContext("https://issuer", "subject");
        BearerAuthenticationFilter filter = new BearerAuthenticationFilter(token -> context);
        FilterChain broken = (req, res) -> { throw new ServletException("downstream"); };
        assertThrows(ServletException.class, () -> filter.doFilter(request, response, broken));
        assertTrue(attributes.isEmpty());
        attributes.put(SecurityContext.REQUEST_ATTRIBUTE, context);
        headers(List.of());
        filter.doFilter(request, response, (req, res) -> fail("denied"));
        assertTrue(attributes.isEmpty());
    }
}
