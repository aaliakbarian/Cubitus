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
import mondrian.xmla.XmlaUtil;
import mondrian.xmla.impl.MondrianXmlaServlet;
import org.cubitus.server.ddl.AsslCommand;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.ddl.AsslCommandParser;
import org.cubitus.server.ddl.AsslParseException;
import org.cubitus.server.ddl.AsslXmlaResponseWriter;
import org.cubitus.server.metadata.MetadataConfiguration;
import org.cubitus.server.metadata.MetadataMode;
import org.cubitus.server.runtime.ManagedRuntime;
import org.cubitus.server.runtime.ManagedRuntimeAssembler;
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
import org.w3c.dom.Node;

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
    private XmlaHandler.ConnectionFactory activeFactory;
    private ManagedRuntime managedRuntime;

    public GuardedMondrianXmlaServlet() {
        this(DatasourceConfigResolver.runtime());
    }

    GuardedMondrianXmlaServlet(DatasourceConfigResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    protected XmlaHandler.ConnectionFactory createConnectionFactory(
        ServletConfig servletConfig) throws ServletException {
        MetadataConfiguration metadata = metadataConfiguration();
        if (metadata.mode() == MetadataMode.MANAGED) {
            ManagedRuntime runtime = createManagedRuntime(servletConfig);
            managedRuntime = runtime;
            try {
                runtime.start();
                activeFactory = runtime.connectionFactory();
                configured = true;
                LOGGER.info("Cubitus XMLA managed metadata runtime initialized.");
                return activeFactory;
            } catch (RuntimeException | Error failure) {
                configured = false;
                managedRuntime = null;
                try { runtime.close(); }
                catch (RuntimeException | Error closeFailure) {
                    if (closeFailure != failure) failure.addSuppressed(closeFailure);
                }
                throw new ServletException("Cubitus managed metadata runtime initialization failed", failure);
            }
        }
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
        activeFactory = new SecuredConnectionFactory(factory, new CatalogRoleResolver());
        configured = true;
        LOGGER.info(
            "Cubitus XMLA datasource configuration initialized from {}.",
            resolution.path().toAbsolutePath().normalize());
        return activeFactory;
    }

    protected MetadataConfiguration metadataConfiguration() {
        return MetadataConfiguration.runtime();
    }

    /** Production assembly is supplied by the managed runtime assembler; tests may replace this seam. */
    protected ManagedRuntime createManagedRuntime(ServletConfig servletConfig) throws ServletException {
        return createManagedRuntimeAssembler().assemble(metadataConfiguration());
    }

    protected ManagedRuntimeAssembler createManagedRuntimeAssembler() {
        return new ManagedRuntimeAssembler();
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
            xmlaHandler = managedRuntime == null
                ? new SecuredXmlaHandler(activeFactory)
                : new SecuredXmlaHandler(activeFactory, managedRuntime.cubeAccessPolicy(),
                    managedRuntime::validateRequest, managedRuntime.discovery(), managedRuntime::publicModel,
                    managedRuntime.sessions());
        }
        return xmlaHandler;
    }

    @Override
    protected void logXmlaRequest(Element envelope) {
        // This runs before protocol validation: malformed wrapper namespaces must not disclose definitions.
        for (Element body : XmlaUtil.filterChildElements(envelope, null, "Body")) {
            for (Element execute : XmlaUtil.filterChildElements(body, null, "Execute")) {
                for (Element wrapper : XmlaUtil.filterChildElements(execute, null, "Command")) {
                    for (Node node = wrapper.getFirstChild(); node != null; node = node.getNextSibling()) {
                        if (node instanceof Element command) {
                            String kind = command.getLocalName();
                            if ("Create".equals(kind) || "Alter".equals(kind) || "Delete".equals(kind)) {
                                // Log no supplied values, even when later namespace/definition validation fails.
                                LOGGER.debug("XML/A management request: {}", kind);
                                return;
                            }
                        }
                    }
                }
            }
        }
        super.logXmlaRequest(envelope);
    }

    @Override
    protected synchronized void handleSoapHeader(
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
        Element session = null;
        if (managedRuntime != null && header != null) {
            for (Node node = header.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element element) || !NS_XMLA.equals(element.getNamespaceURI())) continue;
                String kind = element.getLocalName();
                if (!java.util.Set.of("BeginSession", "Session", "EndSession").contains(kind)) continue;
                String understand = element.hasAttributeNS(NS_SOAP_ENV_1_1, "mustUnderstand")
                    ? element.getAttributeNS(NS_SOAP_ENV_1_1, "mustUnderstand") : element.getAttribute("mustUnderstand");
                if (!"1".equals(understand)) continue;
                if (session != null) throw new XmlaException(CLIENT_FAULT_FC, HSH_BAD_SESSION_ID_CODE,
                    HSH_BAD_SESSION_ID_FAULT_FS, new IllegalArgumentException("Multiple session headers"));
                session = element;
            }
            if (session != null && !session.getLocalName().equals("BeginSession")) {
                String id = session.getAttribute("SessionId");
                if (!managedRuntime.sessions().contains(id)) throw new XmlaException(CLIENT_FAULT_FC, HSH_BAD_SESSION_ID_CODE,
                    HSH_BAD_SESSION_ID_FAULT_FS, new IllegalArgumentException("Unknown XMLA session"));
                try { managedRuntime.sessions().requireOwner(id, RequestSecurityContext.require()); }
                catch (AccessDeniedException denied) { throw new XmlaException(CLIENT_FAULT_FC,
                    HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS, denied); }
            }
        }
        super.handleSoapHeader(response, requestSoapParts, responseSoapParts, context);
        if (managedRuntime != null && session != null) {
            String id = (String) context.get(CONTEXT_XMLA_SESSION_ID);
            if (session.getLocalName().equals("BeginSession")) managedRuntime.sessions().begin(id, RequestSecurityContext.require());
            else if (session.getLocalName().equals("EndSession")) {
                managedRuntime.sessions().end(id, RequestSecurityContext.require());
                context.remove(CONTEXT_XMLA_SESSION_ID);
            }
        }
    }

    @Override
    protected void handleSoapBody(
        HttpServletResponse response,
        Element[] requestSoapParts,
        byte[][] responseSoapParts,
        Map<String, Object> context) throws XmlaException {
        Element body = requestSoapParts[1];
        Element execute = null;
        int requests = 0;
        if (body != null) {
            for (Node node = body.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element element) {
                    requests++;
                    if (NS_XMLA.equals(element.getNamespaceURI()) && "Execute".equals(element.getLocalName()))
                        execute = element;
                }
            }
        }
        if (execute == null || requests != 1 || inheritedCommand(execute)) {
            super.handleSoapBody(response, requestSoapParts, responseSoapParts, context);
            return;
        }
        AsslXmlaResponseWriter writer = new AsslXmlaResponseWriter();
        try {
            AsslCommand command = new AsslCommandParser().parse(execute);
            if (context.get(CONTEXT_MIME_TYPE) != null
                && context.get(CONTEXT_MIME_TYPE) != mondrian.xmla.Enumeration.ResponseMimeType.SOAP) {
                throw new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
                    "Management responses require SOAP");
            }
            SecurityContext actor = RequestSecurityContext.require();
            createAsslCommandDispatcher().execute(command, actor);
            responseSoapParts[1] = writer.write(response.getCharacterEncoding());
        } catch (AsslParseException failure) {
            throw writer.fault(failure);
        } catch (AccessDeniedException denied) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS, denied);
        } catch (XmlaException failure) {
            throw failure;
        } catch (Exception failure) {
            // Supplied definitions can contain secrets; inherited fault detail must not expose infrastructure messages.
            throw new XmlaException(SERVER_FAULT_FC, HSB_PROCESS_CODE, HSB_PROCESS_FAULT_FS,
                new IllegalStateException("Management operation failed"));
        }
    }

    /** Durable wiring is supplied by the managed application service in Task 9. */
    protected AsslCommandDispatcher createAsslCommandDispatcher() {
        if (managedRuntime != null) return managedRuntime.commandDispatcher();
        throw new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
            "Managed XMLA mutation service is not configured");
    }

    @Override public void destroy() {
        RuntimeException failure = null;
        ManagedRuntime runtime = managedRuntime;
        managedRuntime = null;
        configured = false;
        if (runtime != null) {
            try { runtime.close(); }
            catch (RuntimeException caught) { failure = caught; }
        }
        try { super.destroy(); }
        catch (RuntimeException caught) {
            if (failure == null) failure = caught; else failure.addSuppressed(caught);
        }
        if (failure != null) throw failure;
    }

    private static boolean inheritedCommand(Element execute) {
        Element wrapper = null;
        for (Node node = execute.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && NS_XMLA.equals(element.getNamespaceURI())
                && "Command".equals(element.getLocalName())) {
                if (wrapper != null) return false;
                wrapper = element;
            }
        }
        if (wrapper == null) return false;
        Element command = null;
        for (Node node = wrapper.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                if (command != null) return false;
                command = element;
            }
        }
        // DefaultXmlaRequest already accepts these names case-insensitively in any child namespace.
        return command != null && ("Statement".equalsIgnoreCase(command.getLocalName())
            || "Cancel".equalsIgnoreCase(command.getLocalName()));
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
