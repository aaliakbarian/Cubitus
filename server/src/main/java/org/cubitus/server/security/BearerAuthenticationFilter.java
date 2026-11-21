package org.cubitus.server.security;

import java.io.IOException;
import java.util.Enumeration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class BearerAuthenticationFilter implements Filter {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._~+/-]+=*)");
    private AuthenticationProvider provider;

    public BearerAuthenticationFilter() { }

    BearerAuthenticationFilter(AuthenticationProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    @Override public void init(FilterConfig config) throws ServletException {
        if (provider == null) {
            try {
                provider = new NimbusAuthenticationProvider(OidcConfiguration.runtime());
            } catch (IllegalArgumentException e) {
                throw new ServletException("Invalid OIDC configuration");
            }
        }
    }

    @Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;
        try {
            SecurityContext context;
            try {
                String token = bearer(httpRequest);
                context = provider.authenticate(token);
                if (context == null) {
                    throw new AuthenticationException("Authentication failed");
                }
            } catch (AuthenticationException e) {
                httpResponse.setHeader("WWW-Authenticate", "Bearer");
                httpResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            request.setAttribute(SecurityContext.REQUEST_ATTRIBUTE, context);
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(SecurityContext.REQUEST_ATTRIBUTE);
        }
    }

    private static String bearer(HttpServletRequest request) throws AuthenticationException {
        Enumeration<String> values = request.getHeaders("Authorization");
        if (values == null || !values.hasMoreElements()) {
            throw new AuthenticationException("Authentication failed");
        }
        String value = values.nextElement();
        if (value == null || values.hasMoreElements()) {
            throw new AuthenticationException("Authentication failed");
        }
        Matcher match = BEARER.matcher(value);
        if (!match.matches()) {
            throw new AuthenticationException("Authentication failed");
        }
        return match.group(1);
    }

    @Override public void destroy() {
        if (provider instanceof NimbusAuthenticationProvider nimbus) {
            try {
                nimbus.close();
            } catch (IOException e) {
                throw new IllegalStateException("Authentication resources could not be closed");
            }
        }
    }
}
