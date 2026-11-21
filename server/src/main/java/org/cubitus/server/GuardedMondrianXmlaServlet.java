/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.cubitus.server;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaException;
import mondrian.xmla.impl.MondrianXmlaServlet;
import org.cubitus.server.security.AccessDeniedException;
import org.cubitus.server.security.CatalogRoleResolver;
import org.cubitus.server.security.RequestSecurityContext;
import org.cubitus.server.security.SecurityContext;
import org.cubitus.server.security.SecuredConnectionFactory;
import org.cubitus.server.security.SecuredXmlaHandler;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.olap4j.OlapConnection;
import org.w3c.dom.Element;

public class GuardedMondrianXmlaServlet extends MondrianXmlaServlet {
    static final String UNAVAILABLE_MESSAGE =
        "Cubitus XMLA service is unavailable: datasource configuration "
            + "is missing or unreadable.";

    private static final Logger LOGGER =
        LogManager.getLogger(GuardedMondrianXmlaServlet.class);
    private static final XmlaHandler.ConnectionFactory
        UNAVAILABLE_CONNECTION_FACTORY = new XmlaHandler.ConnectionFactory() {
            @Override
            public OlapConnection getConnection(
                String catalog,
                String schema,
                String roleName,
                Properties properties) throws SQLException {
                throw new SQLException(
                    "Cubitus datasource configuration is unavailable.");
            }

            @Override
            public Map<String, Object>
                getPreConfiguredDiscoverDatasourcesResponse() {
                return null;
            }
        };

    private final DatasourceConfigResolver resolver;
    private volatile boolean configured;
    private SecuredConnectionFactory securedFactory;

    public GuardedMondrianXmlaServlet() {
        this(DatasourceConfigResolver.runtime());
    }

    GuardedMondrianXmlaServlet(DatasourceConfigResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    protected XmlaHandler.ConnectionFactory createConnectionFactory(
        ServletConfig servletConfig) throws ServletException {
        DatasourceConfigResolver.Resolution resolution = resolver.resolve();
        if (!resolution.available()) {
            LOGGER.warn(
                "Cubitus XMLA datasource configuration is missing or "
                    + "unreadable; XMLA endpoint is in degraded mode.");
            return UNAVAILABLE_CONNECTION_FACTORY;
        }

        XmlaHandler.ConnectionFactory factory =
            createConfiguredConnectionFactory(
                new ResolvedServletConfig(servletConfig, resolution.uri()));
        securedFactory = new SecuredConnectionFactory(factory, new CatalogRoleResolver());
        configured = true;
        LOGGER.info(
            "Cubitus XMLA datasource configuration initialized from {}.",
            resolution.path().toAbsolutePath().normalize());
        return securedFactory;
    }

    protected XmlaHandler.ConnectionFactory createConfiguredConnectionFactory(
        ServletConfig servletConfig) throws ServletException {
        return super.createConnectionFactory(servletConfig);
    }

    @Override
    protected void doPost(
        HttpServletRequest request,
        HttpServletResponse response) throws ServletException, IOException {
        if (!configured) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("text/plain; charset=UTF-8");
            response.getWriter().write(UNAVAILABLE_MESSAGE);
            return;
        }
        doConfiguredPost(request, response);
    }

    protected void doConfiguredPost(
        HttpServletRequest request,
        HttpServletResponse response) throws ServletException, IOException {
        Object attribute = request.getAttribute(SecurityContext.REQUEST_ATTRIBUTE);
        if (!(attribute instanceof SecurityContext context)) {
            throw new ServletException("Authenticated request context is required");
        }
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(context)) {
            super.doPost(request, response);
        }
    }

    @Override
    protected synchronized XmlaHandler getXmlaHandler() {
        if (xmlaHandler == null) {
            xmlaHandler = new SecuredXmlaHandler(securedFactory);
        }
        return xmlaHandler;
    }

    @Override
    protected void handleSoapHeader(
        HttpServletResponse response,
        Element[] requestSoapParts,
        byte[][] responseSoapParts,
        Map<String, Object> context) throws XmlaException {
        Element header = requestSoapParts[0];
        if (header != null && (header.getElementsByTagNameNS("*", "UsernameToken").getLength() != 0
            // The legacy parser reads credentials from any child of this wrapper, regardless of its name.
            || header.getElementsByTagNameNS(NS_SOAP_SECEXT, XMLA_SECURITY).getLength() != 0)) {
            throw new XmlaException(CLIENT_FAULT_FC, CHH_AUTHORIZATION_CODE, CHH_AUTHORIZATION_FAULT_FS,
                new IllegalArgumentException("SOAP credentials are not supported; use bearer authentication"));
        }
        super.handleSoapHeader(response, requestSoapParts, responseSoapParts, context);
    }

    @Override
    protected void handleFault(
        HttpServletResponse response,
        byte[][] responseSoapParts,
        Phase phase,
        Throwable failure) {
        super.handleFault(response, responseSoapParts, phase, failure);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof AccessDeniedException) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
    }

    boolean isConfigured() {
        return configured;
    }
}
