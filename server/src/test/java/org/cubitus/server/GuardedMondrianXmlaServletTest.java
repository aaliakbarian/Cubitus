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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Properties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ReadListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaServlet;
import mondrian.xmla.XmlaException;
import mondrian.xmla.Enumeration.ResponseMimeType;
import mondrian.olap.MondrianDef;
import mondrian.olap4j.MondrianOlap4jConnection;
import mondrian.rolap.RolapConnection;
import mondrian.rolap.RolapSchema;
import org.cubitus.server.security.AccessDeniedException;
import org.cubitus.server.security.RequestSecurityContext;
import org.cubitus.server.security.SecurityContext;
import org.cubitus.server.security.SecuredConnectionFactory;
import org.cubitus.server.security.SecuredXmlaHandler;
import org.junit.Test;
import org.mockito.MockMakers;
import org.w3c.dom.Element;
import static java.nio.charset.StandardCharsets.UTF_8;
import static mondrian.xmla.XmlaConstants.*;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.inOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.when;

public class GuardedMondrianXmlaServletTest {
    @Test public void createDebugLoggingDoesNotDiscloseCredentialsOrDefinition() throws Exception {
        assertDdlLoggingRedacted("Create");
    }

    @Test public void alterDebugLoggingDoesNotDiscloseCredentialsOrDefinition() throws Exception {
        assertDdlLoggingRedacted("Alter");
    }

    @Test public void deleteDebugLoggingDoesNotDiscloseCredentialsOrObjectPath() throws Exception {
        assertDdlLoggingRedacted("Delete");
    }

    private static void assertDdlLoggingRedacted(String kind) throws Exception {
        BridgeServlet servlet = bridge();
        String secret = "ddl-credential-sentinel";
        String definition = "private-definition-sentinel";
        String content = "Delete".equals(kind)
            ? "<Object><DatabaseID>D</DatabaseID><DataSourceID>" + definition + "</DataSourceID></Object>"
            : "<ObjectDefinition><DataSource><ID>" + definition + "</ID><ConnectionString>Password="
                + secret + "</ConnectionString></DataSource></ObjectDefinition>";
        Element envelope = element("<soap:Envelope xmlns:soap='" + NS_SOAP_ENV_1_1 + "'><soap:Header>"
            + "<Password>" + secret + "</Password></soap:Header><soap:Body>"
            + management("<" + kind + " xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>"
                + content + "</" + kind + ">") + "</soap:Body></soap:Envelope>");
        String original = envelope.getTextContent();
        try (CapturedRequestLog log = new CapturedRequestLog()) {
            servlet.logEnvelope(envelope);
            String emitted = log.text();
            assertFalse("Credential input was logged", emitted.contains(secret));
            assertFalse("Management definition/path was logged", emitted.contains(definition));
            assertTrue("A fixed command classification should remain observable", emitted.contains(kind));
            assertEquals("Logging must not mutate the request DOM", original, envelope.getTextContent());
        }
    }

    @Test public void nonDdlDebugLoggingRetainsInheritedRequestSerialization() throws Exception {
        BridgeServlet servlet = bridge();
        for (String body : List.of(management("<Statement>inherited-statement-marker</Statement>"),
            management("<Cancel>inherited-cancel-marker</Cancel>"),
            discover("DISCOVER_PROPERTIES", "<Catalog>inherited-discover-marker</Catalog>"))) {
            try (CapturedRequestLog log = new CapturedRequestLog()) {
                servlet.logEnvelope(element("<soap:Envelope xmlns:soap='" + NS_SOAP_ENV_1_1
                    + "'><soap:Body>" + body + "</soap:Body></soap:Envelope>"));
                assertTrue(log.text(), log.text().contains("XML/A request content"));
                assertTrue(log.text(), log.text().contains("inherited-"));
            }
        }
    }
    @Test public void malformedBodyNamespaceCannotExposeDdlCredentials() throws Exception {
        assertMalformedDdlWrapperLoggingRedacted("Body");
    }
    @Test public void malformedExecuteNamespaceCannotExposeDdlCredentials() throws Exception {
        assertMalformedDdlWrapperLoggingRedacted("Execute");
    }
    @Test public void malformedCommandNamespaceCannotExposeDdlCredentials() throws Exception {
        assertMalformedDdlWrapperLoggingRedacted("Command");
    }
    private static void assertMalformedDdlWrapperLoggingRedacted(String wrapper) throws Exception {
        BridgeServlet servlet = bridge();
        for (String kind : List.of("Create", "Alter")) {
            for (String invalidNamespace : List.of("urn:untrusted-wrapper", "")) {
                String bodyNamespace = "Body".equals(wrapper) ? invalidNamespace : NS_SOAP_ENV_1_1;
                String executeNamespace = "Execute".equals(wrapper) ? invalidNamespace : NS_XMLA;
                String commandNamespace = "Command".equals(wrapper) ? invalidNamespace : NS_XMLA;
                Element envelope = element("<soap:Envelope xmlns:soap='" + NS_SOAP_ENV_1_1 + "'>"
                    + "<Body xmlns='" + bodyNamespace + "'><Execute xmlns='" + executeNamespace + "'>"
                    + "<Command xmlns='" + commandNamespace + "'><" + kind
                    + " xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>"
                    + "<ObjectDefinition><DataSource><ID>private-model-sentinel</ID>"
                    + "<ConnectionString>Password=malformed-wrapper-credential-sentinel</ConnectionString>"
                    + "</DataSource></ObjectDefinition></" + kind + "></Command>"
                    + "<Properties xmlns='" + NS_XMLA + "'><PropertyList/></Properties>"
                    + "</Execute></Body></soap:Envelope>");
                String original = envelope.getTextContent();
                try (CapturedRequestLog log = new CapturedRequestLog()) {
                    servlet.logEnvelope(envelope);
                    assertFalse(wrapper + " " + kind + " credential disclosure",
                        log.text().contains("malformed-wrapper-credential-sentinel"));
                    assertFalse(wrapper + " " + kind + " definition disclosure",
                        log.text().contains("private-model-sentinel"));
                    assertTrue(log.text(), log.text().contains(kind));
                    assertEquals(original, envelope.getTextContent());
                }
            }
        }
    }

    @Test public void nullDdlCommandNamespaceIsExplicitUnsupportedClientFault() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.installDdl(true);
        HttpServletResponse response = response();
        servlet.post(soapRequest("", management("<Create xmlns=''><ObjectDefinition><Database><ID>D</ID>"
            + "</Database></ObjectDefinition></Create>"), IDENTITY), response);
        assertTrue(servlet.body(), servlet.body().contains("Client.DDLUnsupportedFeature"));
        assertFalse(servlet.body(), servlet.body().contains("Server."));
        assertEquals(0, servlet.ddlTransactions);
        verify(response).setStatus(200);
        assertNoScope();
    }

    private static final class CapturedRequestLog implements AutoCloseable {
        private final java.util.List<String> messages = new java.util.ArrayList<>();
        private final org.apache.logging.log4j.core.Logger[] loggers = {
            (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(XmlaServlet.class),
            (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(GuardedMondrianXmlaServlet.class)
        };
        private final org.apache.logging.log4j.Level[] previous = new org.apache.logging.log4j.Level[loggers.length];
        private final org.apache.logging.log4j.core.appender.AbstractAppender appender =
            new org.apache.logging.log4j.core.appender.AbstractAppender("ddl-request-capture", null,
                org.apache.logging.log4j.core.layout.PatternLayout.createDefaultLayout(), false,
                org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
                @Override public void append(org.apache.logging.log4j.core.LogEvent event) {
                    messages.add(event.getMessage().getFormattedMessage());
                }
            };
        CapturedRequestLog() {
            appender.start();
            for (int i = 0; i < loggers.length; i++) {
                previous[i] = loggers[i].getLevel();
                loggers[i].addAppender(appender);
            }
            // Attaching a new LoggerConfig refreshes all loggers; enable DEBUG after both attachments.
            for (var logger : loggers) logger.setLevel(org.apache.logging.log4j.Level.DEBUG);
        }
        String text() { return String.join("\n", messages); }
        @Override public void close() {
            for (int i = 0; i < loggers.length; i++) {
                loggers[i].removeAppender(appender);
                loggers[i].setLevel(previous[i]);
            }
            appender.stop();
        }
    }

    @Test public void malformedDdlIsClientFaultBeforeDispatchAndKeepsInheritedStatus() throws Exception {
        BridgeServlet servlet = bridge();
        HttpServletResponse response = response();
        servlet.post(soapRequest("", "<Execute xmlns='" + NS_XMLA + "'><Command>"
            + "<Create xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>"
            + "<ObjectDefinition><Database><Name>Missing ID</Name></Database></ObjectDefinition>"
            + "</Create></Command><Properties><PropertyList/></Properties></Execute>", IDENTITY), response);
        assertTrue(servlet.body(), servlet.body().contains("Client"));
        assertTrue(servlet.body(), servlet.body().contains("ID"));
        verify(response).setStatus(200);
        assertNoScope();
    }

    @Test public void unsupportedManagementCommandHasExplicitFaultAndNoConnection() throws Exception {
        BridgeServlet servlet = bridge();
        for (String command : List.of("Batch", "Process")) {
            servlet.post(soapRequest("", "<Execute xmlns='" + NS_XMLA + "'><Command><" + command
                + " xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'/></Command>"
                + "<Properties><PropertyList/></Properties></Execute>", IDENTITY), response());
            assertTrue(servlet.body(), servlet.body().contains("Unsupported"));
            assertNoScope();
        }
        verify(servlet.delegate, never()).getConnection(any(), any(), any(), any());
    }

    @Test
    public void unavailableConfigurationReturnsInertFactory() throws Exception {
        TestServlet servlet = new TestServlet(resolver(
            Paths.get("missing-datasources.xml"), false));

        XmlaHandler.ConnectionFactory factory =
            servlet.initialize(servletConfig());

        assertFalse(servlet.isConfigured());
        assertEquals(0, servlet.configuredFactoryCalls());
        assertNull(factory.getPreConfiguredDiscoverDatasourcesResponse());
        try {
            factory.getConnection(null, null, null, new Properties());
            fail("Expected SQLException");
        } catch (SQLException error) {
            assertEquals(
                "Cubitus datasource configuration is unavailable.",
                error.getMessage());
        }
    }

    @Test
    public void unconfiguredPostReturnsFixedUnavailableResponse()
        throws Exception {
        TestServlet servlet = new TestServlet(resolver(
            Paths.get("missing-datasources.xml"), false));
        servlet.initialize(servletConfig());
        HttpServletRequest request = mock(
            HttpServletRequest.class,
            withSettings().mockMaker(MockMakers.PROXY));
        HttpServletResponse response = mock(
            HttpServletResponse.class,
            withSettings().mockMaker(MockMakers.PROXY));
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        servlet.post(request, response);

        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response).setContentType("text/plain; charset=UTF-8");
        assertEquals(
            "Cubitus XMLA service is unavailable: datasource configuration "
                + "is missing or unreadable.",
            body.toString());
        assertEquals(0, servlet.configuredPostCalls());
        assertNull(servlet.xmlaHandler());
    }

    @Test
    public void availableConfigurationUsesResolvedConfigBeforeSettingState()
        throws Exception {
        Path datasource = Paths.get("config", "..", "datasources.xml");
        XmlaHandler.ConnectionFactory configuredFactory = mock(
            XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        TestServlet servlet = new TestServlet(
            resolver(datasource, true), configuredFactory);
        ServletConfig original = servletConfig();

        XmlaHandler.ConnectionFactory actual = servlet.initialize(original);

        assertTrue(actual instanceof SecuredConnectionFactory);
        assertEquals(1, servlet.configuredFactoryCalls());
        assertFalse(servlet.configuredDuringFactoryCreation());
        assertTrue(servlet.isConfigured());
        ServletConfig resolved = servlet.capturedServletConfig();
        assertEquals(
            datasource.toAbsolutePath().normalize().toUri().toString(),
            resolved.getInitParameter(XmlaServlet.PARAM_DATASOURCES_CONFIG));
        assertEquals("callback.Class", resolved.getInitParameter("Callbacks"));
    }

    @Test
    public void configuredInitializationFailurePropagatesAndLeavesStateFalse()
        throws Exception {
        ServletException expectedFailure =
            new ServletException("configured initialization failed");
        TestServlet servlet = new TestServlet(
            resolver(Paths.get("datasources.xml"), true), null);
        servlet.failConfiguredFactoryWith(expectedFailure);

        try {
            servlet.initialize(servletConfig());
            fail("Expected ServletException");
        } catch (ServletException actual) {
            assertSame(expectedFailure, actual);
            assertFalse(servlet.isConfigured());
        }
    }

    @Test
    public void configuredPostDelegatesOnce() throws Exception {
        XmlaHandler.ConnectionFactory configuredFactory = mock(
            XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        TestServlet servlet = new TestServlet(
            resolver(Paths.get("datasources.xml"), true), configuredFactory);
        servlet.initialize(servletConfig());
        HttpServletRequest request = mock(
            HttpServletRequest.class,
            withSettings().mockMaker(MockMakers.PROXY));
        HttpServletResponse response = mock(
            HttpServletResponse.class,
            withSettings().mockMaker(MockMakers.PROXY));

        servlet.post(request, response);

        assertEquals(1, servlet.configuredPostCalls());
        assertSame(request, servlet.configuredPostRequest());
        assertSame(response, servlet.configuredPostResponse());
    }

    @Test public void configuredPostRequiresTypedRequestAttribute() throws Exception {
        BridgeServlet servlet = bridge();
        for (Object attribute : new Object[] {null, "Subject-A"}) {
            HttpServletRequest request = soapRequest("", discover("DISCOVER_PROPERTIES", ""), attribute);
            assertThrows(ServletException.class, () -> servlet.post(request, response()));
            assertNoScope();
        }
        assertEquals(0, servlet.parseCalls);
    }

    @Test public void configuredPostOpensScopeBeforeParentAndClearsFinally() throws Exception {
        BridgeServlet servlet = bridge();
        HttpServletResponse response = response();
        servlet.post(soapRequest("", discover("DISCOVER_PROPERTIES", ""), IDENTITY), response);
        assertSame(IDENTITY, servlet.observedIdentity);
        assertEquals(1, servlet.parseCalls);
        assertTrue(servlet.body(), servlet.body().contains("<DiscoverResponse"));
        verify(response).setStatus(200);
        assertNoScope();
    }

    @Test public void configuredPostClearsScopeWhenParentThrows() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.failMarshall = true;
        assertThrows(IllegalStateException.class, () -> servlet.post(
            soapRequest("", discover("DISCOVER_PROPERTIES", ""), IDENTITY), response()));
        assertSame(IDENTITY, servlet.observedIdentity);
        assertNoScope();
    }

    @Test public void configuredFactoryIsWrappedExactlyOnce() throws Exception {
        XmlaHandler.ConnectionFactory delegate = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapConnection rolap = mock(RolapConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapSchema schema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        MondrianDef.RoleMember member = new MondrianDef.RoleMember();
        member.name = "Subject-A";
        MondrianDef.Role role = new MondrianDef.Role();
        role.name = "Reader";
        role.members = new MondrianDef.RoleMember[] {member};
        MondrianDef.Schema xml = new MondrianDef.Schema();
        xml.roles = new MondrianDef.Role[] {role};
        when(delegate.getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class))).thenReturn(connection);
        when(connection.getMondrianConnection()).thenReturn(rolap);
        when(rolap.getSchema()).thenReturn(schema);
        when(schema.getXMLSchema()).thenReturn(xml);
        TestServlet servlet = new TestServlet(resolver(Paths.get("datasources.xml"), true), delegate);
        XmlaHandler.ConnectionFactory factory = servlet.initialize(servletConfig());
        try (RequestSecurityContext.Scope scope = RequestSecurityContext.open(IDENTITY)) {
            assertSame(connection, factory.getConnection(null, "Catalog", null, new Properties()));
        }
        verify(delegate, times(1)).getConnection(isNull(), eq("Catalog"), isNull(), any(Properties.class));
        verify(connection, times(1)).setRoleNames(List.of("Reader"));
    }

    @Test public void getXmlaHandlerReturnsSecuredHandler() throws Exception {
        BridgeServlet servlet = bridge();
        assertTrue(servlet.handler() instanceof SecuredXmlaHandler);
        assertSame(servlet.handler(), servlet.handler());
    }

    @Test public void accessDeniedFaultBecomes403AndKeepsSoapFault() throws Exception {
        BridgeServlet servlet = bridge();
        HttpServletResponse response = response();
        byte[][] parts = servlet.fault(response, new XmlaException(CLIENT_FAULT_FC,
            HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS,
            new RuntimeException("wrapper", new AccessDeniedException("Catalog access denied"))));
        var order = inOrder(response);
        order.verify(response).setStatus(200);
        order.verify(response).setStatus(403);
        String body = new String(parts[1], UTF_8);
        assertTrue(body, body.contains("Fault"));
        assertTrue(body, body.contains(HSB_ACCESS_DENIED_CODE));
        assertTrue(body, body.contains("Catalog access denied"));
    }

    @Test public void ordinaryXmlaFaultKeepsInheritedStatus() throws Exception {
        BridgeServlet servlet = bridge();
        for (Throwable cause : List.of(new SQLException("Unknown catalog"),
            new SecurityException("Unrelated security failure"))) {
            HttpServletResponse response = response();
            servlet.fault(response, new XmlaException(CLIENT_FAULT_FC,
                HSB_CONNECTION_DATA_SOURCE_CODE, HSB_CONNECTION_DATA_SOURCE_FAULT_FS, cause));
            verify(response).setStatus(200);
            verify(response, never()).setStatus(403);
        }
    }

    @Test public void malformedCatalogAndUnknownRequestFaultsRetainInheritedStatusAndClearScope() throws Exception {
        BridgeServlet servlet = bridge();
        for (String type : List.of("MDSCHEMA_PROPERTIES", "UNKNOWN_ROWSET")) {
            HttpServletResponse response = response();
            servlet.post(soapRequest("", discover(type, ""), IDENTITY), response);
            verify(response).setStatus(200);
            verify(response, never()).setStatus(403);
            assertTrue(servlet.body(), servlet.body().contains("Fault"));
            assertNoScope();
        }
    }

    @Test public void usernameTokenIsRejectedBeforeParentHeaderHandling() throws Exception {
        BridgeServlet servlet = bridge();
        for (String namespace : List.of(NS_SOAP_SECEXT,
            "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd")) {
            Map<String, Object> context = new HashMap<>();
            Element header = element("<Header>" + session("BeginSession", null)
                + "<Security xmlns=\"" + namespace + "\">\n<UsernameToken>\n"
                + "<Username>client</Username>\n<Password>secret</Password>\n"
                + "</UsernameToken>\n</Security></Header>");
            XmlaException failure = assertThrows(XmlaException.class,
                () -> servlet.header(header, context));
            assertEquals(CLIENT_FAULT_FC, failure.getFaultCode());
            assertTrue(context.isEmpty());
            assertFalse(failure.getCause() instanceof AccessDeniedException);
            assertFalse(failure.getMessage().contains("secret"));
        }
    }

    @Test public void legacySecurityHeaderCannotStoreCredentialsWithRenamedToken() throws Exception {
        BridgeServlet servlet = bridge();
        Map<String, Object> context = new HashMap<>();
        Element header = element("<Header><Security xmlns=\"" + NS_SOAP_SECEXT + "\">\n"
            + "<RenamedToken>\n<Username>client</Username>\n<Password>secret</Password>\n"
            + "</RenamedToken>\n</Security>" + session("BeginSession", null) + "</Header>");
        assertThrows(XmlaException.class, () -> servlet.header(header, context));
        assertTrue(context.isEmpty());
    }

    @Test public void beginSessionSessionAndEndSessionHeadersStillDelegate() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.post(soapRequest(session("BeginSession", null), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        String sessionId = element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId");
        assertFalse(sessionId.isBlank());
        servlet.post(soapRequest(session("Session", sessionId), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertEquals(sessionId, element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId"));
        assertTrue(servlet.body(), servlet.body().contains("<DiscoverResponse"));
        servlet.post(soapRequest(session("EndSession", sessionId), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertEquals(sessionId, element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId"));
        assertTrue(servlet.body(), servlet.body().contains("<DiscoverResponse"));
        servlet.post(soapRequest(session("Session", sessionId), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains(HSH_BAD_SESSION_ID_CODE));
        assertNoScope();
        servlet.post(soapRequest(session("Session", "unknown"), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains(HSH_BAD_SESSION_ID_CODE));
        assertNoScope();
        assertThrows(ServletException.class, () -> servlet.post(
            soapRequest(session("Session", sessionId), discover("DISCOVER_PROPERTIES", ""), null), response()));
        assertNoScope();
    }

    @Test public void managedSessionCannotBeBorrowedByDifferentBearer() throws Exception {
        assertManagedSessionRejectsForeignRequest(false);
    }
    @Test public void managedSessionCannotBeEndedByDifferentBearer() throws Exception {
        assertManagedSessionRejectsForeignRequest(true);
    }
    private void assertManagedSessionRejectsForeignRequest(boolean end) throws Exception {
        var factory = mock(XmlaHandler.ConnectionFactory.class, withSettings().mockMaker(MockMakers.PROXY));
        var authority = mock(org.cubitus.server.runtime.ManagedSchemaRegistry.Authority.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var registry = new org.cubitus.server.runtime.ManagedSchemaRegistry(authority);
        var lifecycle = mock(org.cubitus.server.runtime.ManagedRuntime.Lifecycle.class,
            withSettings().mockMaker(MockMakers.PROXY));
        when(lifecycle.databaseIds()).thenReturn(List.of());
        var dispatcher = mock(org.cubitus.server.ddl.AsslCommandDispatcher.class);
        var runtime = new org.cubitus.server.runtime.ManagedRuntime(lifecycle, registry,
            new org.cubitus.server.security.CatalogRoleResolver(), factory, dispatcher);
        BridgeServlet servlet = new BridgeServlet() {
            @Override protected org.cubitus.server.metadata.MetadataConfiguration metadataConfiguration() {
                return new org.cubitus.server.metadata.MetadataConfiguration(
                    org.cubitus.server.metadata.MetadataMode.MANAGED, "jdbc:postgresql://localhost/test", "user", Paths.get("/tmp/unused"));
            }
            @Override protected org.cubitus.server.runtime.ManagedRuntime createManagedRuntime(ServletConfig config) { return runtime; }
        };
        ServletConfig config = servletConfig(); when(config.getInitParameter("Callbacks")).thenReturn("");
        servlet.init(config);
        servlet.post(soapRequest(session("BeginSession", null), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        String id = element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId");
        var foreign = new SecurityContext("issuer", "Subject-B");
        var foreignResponse = response();
        servlet.post(soapRequest(session(end ? "EndSession" : "Session", id), discover("DISCOVER_PROPERTIES", ""), foreign), foreignResponse);
        assertTrue("Foreign session request must be denied", org.mockito.Mockito.mockingDetails(foreignResponse).getInvocations().stream()
            .anyMatch(invocation -> invocation.getMethod().getName().equals("setStatus")
                && invocation.getArgument(0).equals(403)));
        servlet.post(soapRequest(session("Session", id), discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<DiscoverResponse"));
        servlet.destroy();
    }

    @Test public void unqualifiedMustUnderstandRemainsBackwardCompatible() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.post(soapRequest("<BeginSession xmlns=\"" + NS_XMLA + "\" mustUnderstand=\"1\"/>",
            discover("DISCOVER_PROPERTIES", ""), IDENTITY), response());
        assertFalse(element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId").isBlank());
    }

    @Test public void executeStillUsesInheritedXmlaProcessing() throws Exception {
        BridgeServlet servlet = bridge();
        MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapConnection rolap = mock(RolapConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapSchema schema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        MondrianDef.RoleMember member = new MondrianDef.RoleMember();
        member.name = "Subject-A";
        MondrianDef.Role role = new MondrianDef.Role();
        role.name = "Reader";
        role.members = new MondrianDef.RoleMember[] {member};
        MondrianDef.Schema xml = new MondrianDef.Schema();
        xml.roles = new MondrianDef.Role[] {role};
        when(connection.getMondrianConnection()).thenReturn(rolap);
        when(rolap.getSchema()).thenReturn(schema);
        when(schema.getXMLSchema()).thenReturn(xml);
        when(servlet.delegate.getConnection(isNull(), isNull(), isNull(), any(Properties.class)))
            .thenReturn(connection);
        String execute = "<Execute xmlns=\"" + NS_XMLA + "\"><Command><Statement/></Command>"
            + "<Properties><PropertyList/></Properties></Execute>";
        servlet.post(soapRequest("", execute, IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        verify(connection).setRoleNames(List.of("Reader"));
        assertNoScope();
    }

    private static final SecurityContext IDENTITY = new SecurityContext("issuer", "Subject-A");

    @Test public void createAlterDeleteUseAuthenticatedTransactionAndStandardSessionResponse() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.installDdl(true);
        String ns = "http://schemas.microsoft.com/analysisservices/2003/engine";
        String create = "<Create xmlns='" + ns + "'><ObjectDefinition><Database><ID>D</ID>"
            + "</Database></ObjectDefinition></Create>";
        HttpServletResponse response = response();
        servlet.post(soapRequest(session("BeginSession", null), management(create), IDENTITY), response);
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        assertTrue(servlet.body(), servlet.body().contains("xml-analysis:empty"));
        String sessionId = element(new String(servlet.parts[0], UTF_8)).getAttribute("SessionId");
        assertFalse(sessionId.isBlank());
        assertSame(IDENTITY, servlet.ddlActor);
        assertEquals(org.cubitus.server.ddl.AsslCommandDispatcher.Action.CREATED, servlet.ddlAction);
        servlet.ddlExists = true;
        servlet.post(soapRequest(session("Session", sessionId), management("<Alter xmlns='" + ns + "'>"
            + "<Object><DatabaseID>D</DatabaseID></Object><ObjectDefinition><Database><ID>D</ID>"
            + "<Name>Changed</Name></Database></ObjectDefinition></Alter>"), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        assertEquals(org.cubitus.server.ddl.AsslCommandDispatcher.Action.ALTERED, servlet.ddlAction);
        servlet.post(soapRequest(session("EndSession", sessionId), management("<Delete xmlns='" + ns + "'>"
            + "<Object><DatabaseID>D</DatabaseID></Object></Delete>"), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        assertEquals(org.cubitus.server.ddl.AsslCommandDispatcher.Action.DELETED, servlet.ddlAction);
        assertEquals(3, servlet.ddlTransactions);
        verify(servlet.delegate, never()).getConnection(any(), any(), any(), any());
        verify(response).setStatus(200);
        assertNoScope();
    }

    @Test public void bootstrapGuardCrossesRealJdbcServiceAndXmlaBoundaryWithoutLeakingFailures() throws Exception {
        var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        var datasource = mock(javax.sql.DataSource.class, withSettings().mockMaker(MockMakers.PROXY));
        var connection = mock(java.sql.Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        var lock = mock(java.sql.PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
        var query = mock(java.sql.PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
        var delete = mock(java.sql.PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
        var insert = mock(java.sql.PreparedStatement.class, withSettings().mockMaker(MockMakers.PROXY));
        var rows = mock(java.sql.ResultSet.class, withSettings().mockMaker(MockMakers.PROXY));
        when(datasource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(startsWith("LOCK TABLE"))).thenReturn(lock);
        when(connection.prepareStatement(startsWith("SELECT issuer"))).thenReturn(query);
        when(connection.prepareStatement(startsWith("DELETE"))).thenReturn(delete);
        when(connection.prepareStatement(startsWith("INSERT"))).thenReturn(insert);
        when(query.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, false, true, false, true, false, true, false);
        when(rows.getString("issuer")).thenReturn("issuer");
        when(rows.getString("subject")).thenReturn("Subject-A");
        when(rows.getBoolean("bootstrap")).thenReturn(true);
        var permissions = new org.cubitus.server.authorization.jdbc.JdbcOperationalPermissionRepository(
            org.cubitus.server.metadata.jdbc.MetadataTransactionManager.jdbc(datasource));
        when(administrators.isAdministrator(new org.cubitus.server.authorization.PrincipalIdentity("issuer", "Subject-A")))
            .thenReturn(true);
        var authorization = new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions);
        var router = new org.cubitus.server.metadata.ManagedAsslMutationRouter(
            (command, actor, work) -> { throw new AssertionError("Unexpected database mutation"); },
            new org.cubitus.server.authorization.ServerAdministrationService(authorization, permissions));
        BridgeServlet servlet = bridge();
        servlet.dispatcher = new org.cubitus.server.ddl.AsslCommandDispatcher(authorization, router,
            new org.cubitus.server.model.security.AsslSecurityMapper("issuer").mappers());
        String prefix = "<Alter xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>"
            + "<Object><RoleID>Administrators</RoleID></Object><ObjectDefinition><Role>"
            + "<ID>Administrators</ID><Name>Administrators</Name><Members>";
        String suffix = "</Members></Role></ObjectDefinition></Alter>";
        String bootstrap = "<Member><Name>Subject-A</Name></Member>";
        String other = "<Member><Name>Other</Name></Member>";
        HttpServletResponse rejected = response();
        servlet.post(soapRequest("", management(prefix + other + suffix), IDENTITY), rejected);
        verify(query).executeQuery();
        assertTrue(servlet.body(), servlet.body().contains("Client.DDLBootstrapProtected"));
        assertTrue(servlet.body(), servlet.body().contains("The Mondrian XML: Bootstrap administrator cannot be removed"));
        verify(connection).rollback();
        verify(delete, never()).executeUpdate();
        verify(rejected).setStatus(200);
        servlet.post(soapRequest("", management(prefix + bootstrap + other + suffix), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        servlet.post(soapRequest("", management(prefix + bootstrap + suffix), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("<ExecuteResponse"));
        verify(connection, times(2)).commit();
        verify(delete, times(2)).executeUpdate();
        when(delete.executeUpdate()).thenThrow(new SQLException("sensitive-infrastructure-detail"));
        servlet.post(soapRequest("", management(prefix + bootstrap + suffix), IDENTITY), response());
        assertTrue(servlet.body(), servlet.body().contains("00HSBB01"));
        assertFalse(servlet.body(), servlet.body().contains("sensitive-infrastructure-detail"));
    }

    @Test public void ddlAuthorizationDenialUsesExisting403FaultContract() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.installDdl(false);
        HttpServletResponse response = response();
        servlet.post(soapRequest("", management("<Create xmlns='http://schemas.microsoft.com/analysisservices/2003/engine'>"
            + "<ObjectDefinition><Database><ID>D</ID></Database></ObjectDefinition></Create>"), IDENTITY), response);
        assertTrue(servlet.body(), servlet.body().contains(HSB_ACCESS_DENIED_CODE));
        verify(response).setStatus(403);
        assertNull(servlet.ddlAction);
        assertNoScope();
    }

    @Test public void cancelAndInheritedCaseNamespaceVariantsKeepOriginalPath() throws Exception {
        BridgeServlet servlet = bridge();
        when(servlet.delegate.getConnection(any(), any(), any(), any()))
            .thenThrow(new SQLException("Inherited execution marker"));
        for (String child : List.of("<Cancel/>", "<CANCEL xmlns='urn:old-client'/>", "<STATEMENT xmlns=''/>") ) {
            servlet.post(soapRequest("", management(child), IDENTITY), response());
            assertTrue(servlet.body(), servlet.body().contains("Inherited execution marker"));
            assertNoScope();
        }
    }

    private static String management(String command) {
        return "<Execute xmlns='" + NS_XMLA + "'><Command>" + command
            + "</Command><Properties><PropertyList/></Properties></Execute>";
    }
    @Test public void nonSoapDdlNegotiationIsRejectedBeforeMutation() throws Exception {
        BridgeServlet servlet = bridge();
        servlet.installDdl(true);
        HttpServletRequest request = soapRequest("", management("<Create xmlns='"
            + "http://schemas.microsoft.com/analysisservices/2003/engine'><ObjectDefinition><Database><ID>D</ID>"
            + "</Database></ObjectDefinition></Create>"), IDENTITY);
        when(request.getHeader("Accept")).thenReturn("application/json");
        servlet.post(request, response());
        assertTrue(servlet.body(), servlet.body().contains("Unsupported"));
        assertEquals(0, servlet.ddlTransactions);
        assertNoScope();
    }

    private static void assertNoScope() {
        assertThrows(SecurityException.class, RequestSecurityContext::require);
    }

    private static BridgeServlet bridge() throws Exception {
        BridgeServlet servlet = new BridgeServlet();
        ServletConfig config = mock(ServletConfig.class, withSettings().mockMaker(MockMakers.PROXY));
        when(config.getInitParameterNames()).thenReturn(Collections.emptyEnumeration());
        servlet.init(config);
        return servlet;
    }

    private static HttpServletResponse response() {
        HttpServletResponse response = mock(HttpServletResponse.class, withSettings().mockMaker(MockMakers.PROXY));
        when(response.getCharacterEncoding()).thenReturn("UTF-8");
        return response;
    }

    private static String discover(String type, String restrictions) {
        return "<Discover xmlns=\"" + NS_XMLA + "\"><RequestType>" + type + "</RequestType>"
            + "<Restrictions><RestrictionList>" + restrictions + "</RestrictionList></Restrictions>"
            + "<Properties><PropertyList><Content>Data</Content></PropertyList></Properties></Discover>";
    }

    private static String session(String name, String id) {
        return "<" + name + " xmlns=\"" + NS_XMLA + "\" xmlns:soap=\"" + NS_SOAP_ENV_1_1
            + "\" soap:mustUnderstand=\"1\""
            + (id == null ? "" : " SessionId=\"" + id + "\"") + "/>";
    }

    private static Element element(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(UTF_8))).getDocumentElement();
    }

    private static HttpServletRequest soapRequest(String header, String body, Object identity) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class, withSettings().mockMaker(MockMakers.PROXY));
        when(request.getAttribute(SecurityContext.REQUEST_ATTRIBUTE)).thenReturn(identity);
        when(request.getContentType()).thenReturn("text/xml");
        when(request.getCharacterEncoding()).thenReturn("UTF-8");
        ByteArrayInputStream stream = new ByteArrayInputStream(("<soap:Envelope xmlns:soap=\""
            + NS_SOAP_ENV_1_1 + "\"><soap:Header>" + header + "</soap:Header><soap:Body>"
            + body + "</soap:Body></soap:Envelope>").getBytes(UTF_8));
        when(request.getInputStream()).thenReturn(new ServletInputStream() {
            @Override public int read() { return stream.read(); }
            @Override public boolean isFinished() { return stream.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener listener) { }
        });
        return request;
    }

    private static class BridgeServlet extends GuardedMondrianXmlaServlet {
        private final XmlaHandler.ConnectionFactory delegate = mock(XmlaHandler.ConnectionFactory.class,
            withSettings().mockMaker(MockMakers.PROXY));
        private SecurityContext observedIdentity;
        private int parseCalls;
        private boolean failMarshall;
        private byte[][] parts;
        private org.cubitus.server.ddl.AsslCommandDispatcher dispatcher;
        private boolean ddlExists;
        private int ddlTransactions;
        private SecurityContext ddlActor;
        private org.cubitus.server.ddl.AsslCommandDispatcher.Action ddlAction;

        void installDdl(boolean admin) {
            var administrators = mock(org.cubitus.server.authorization.ServerAdministratorRepository.class,
                withSettings().mockMaker(MockMakers.PROXY));
            var permissions = mock(org.cubitus.server.authorization.OperationalPermissionRepository.class,
                withSettings().mockMaker(MockMakers.PROXY));
            when(administrators.isAdministrator(any())).thenReturn(admin);
            dispatcher = new org.cubitus.server.ddl.AsslCommandDispatcher(
                new org.cubitus.server.authorization.OperationalAuthorizationService(administrators, permissions),
                (command, actor, work) -> {
                    ddlTransactions++;
                    ddlActor = actor;
                    return work.apply(new org.cubitus.server.ddl.AsslCommandDispatcher.Transaction() {
                        public java.util.Optional<java.util.UUID> databaseIdentity(org.cubitus.server.ddl.AsslObjectPath path) {
                            return java.util.Optional.of(java.util.UUID.fromString("b4e33c34-9252-437b-b1de-423d010dc4d1"));
                        }
                        public boolean exists(org.cubitus.server.ddl.AsslObjectPath path) { return ddlExists; }
                        public void mutate(org.cubitus.server.ddl.AsslCommand command,
                            org.cubitus.server.ddl.AsslCommandDispatcher.Action action) { ddlAction = action; }
                    });
                });
        }
        @Override protected org.cubitus.server.ddl.AsslCommandDispatcher createAsslCommandDispatcher() {
            return dispatcher == null ? super.createAsslCommandDispatcher() : dispatcher;
        }

        BridgeServlet() { super(resolver(Paths.get("datasources.xml"), true)); }

        @Override protected XmlaHandler.ConnectionFactory createConfiguredConnectionFactory(ServletConfig config) {
            when(delegate.getPreConfiguredDiscoverDatasourcesResponse()).thenReturn(null);
            return delegate;
        }

        @Override protected void unmarshallSoapMessage(HttpServletRequest request, Element[] parts) {
            parseCalls++;
            observedIdentity = RequestSecurityContext.require();
            super.unmarshallSoapMessage(request, parts);
        }

        @Override protected void marshallSoapMessage(HttpServletResponse response, byte[][] parts,
            ResponseMimeType mimeType) {
            if (failMarshall) {
                throw new IllegalStateException("Test transport failure");
            }
            this.parts = parts;
        }

        void post(HttpServletRequest request, HttpServletResponse response) throws Exception { doPost(request, response); }
        void logEnvelope(Element envelope) { logXmlaRequest(envelope); }
        XmlaHandler handler() { return getXmlaHandler(); }
        String body() { return new String(parts[1], UTF_8); }
        byte[][] fault(HttpServletResponse response, Throwable failure) {
            byte[][] parts = new byte[2][];
            handleFault(response, parts, Phase.PROCESS_BODY, failure);
            return parts;
        }
        void header(Element header, Map<String, Object> context) {
            handleSoapHeader(response(), new Element[] {header, null}, new byte[2][], context);
        }
    }

    private static DatasourceConfigResolver resolver(
        Path path, boolean available) {
        return new DatasourceConfigResolver(
            () -> path.toString(),
            () -> null,
            Paths.get("unused-default.xml"),
            candidate -> available);
    }

    private static ServletConfig servletConfig() {
        ServletConfig config = mock(
            ServletConfig.class,
            withSettings().mockMaker(MockMakers.PROXY));
        when(config.getInitParameter("Callbacks")).thenReturn("callback.Class");
        when(config.getInitParameterNames()).thenReturn(
            Collections.enumeration(Collections.singleton("Callbacks")));
        return config;
    }

    private static class TestServlet extends GuardedMondrianXmlaServlet {
        private final XmlaHandler.ConnectionFactory configuredFactory;
        private int configuredFactoryCalls;
        private int configuredPostCalls;
        private boolean configuredDuringFactoryCreation;
        private ServletConfig capturedServletConfig;
        private ServletException configuredFactoryFailure;
        private HttpServletRequest configuredPostRequest;
        private HttpServletResponse configuredPostResponse;

        TestServlet(DatasourceConfigResolver resolver) {
            this(resolver, null);
        }

        TestServlet(
            DatasourceConfigResolver resolver,
            XmlaHandler.ConnectionFactory configuredFactory) {
            super(resolver);
            this.configuredFactory = configuredFactory;
        }

        XmlaHandler.ConnectionFactory initialize(ServletConfig servletConfig)
            throws ServletException {
            return createConnectionFactory(servletConfig);
        }

        void post(
            HttpServletRequest request,
            HttpServletResponse response) throws Exception {
            doPost(request, response);
        }

        XmlaHandler xmlaHandler() {
            return xmlaHandler;
        }

        int configuredFactoryCalls() {
            return configuredFactoryCalls;
        }

        int configuredPostCalls() {
            return configuredPostCalls;
        }

        HttpServletRequest configuredPostRequest() {
            return configuredPostRequest;
        }

        HttpServletResponse configuredPostResponse() {
            return configuredPostResponse;
        }

        boolean configuredDuringFactoryCreation() {
            return configuredDuringFactoryCreation;
        }

        ServletConfig capturedServletConfig() {
            return capturedServletConfig;
        }

        void failConfiguredFactoryWith(ServletException failure) {
            configuredFactoryFailure = failure;
        }

        @Override
        protected XmlaHandler.ConnectionFactory createConfiguredConnectionFactory(
            ServletConfig servletConfig) throws ServletException {
            configuredFactoryCalls++;
            configuredDuringFactoryCreation = isConfigured();
            capturedServletConfig = servletConfig;
            if (configuredFactoryFailure != null) {
                throw configuredFactoryFailure;
            }
            return configuredFactory;
        }

        @Override
        protected void doConfiguredPost(
            HttpServletRequest request,
            HttpServletResponse response) {
            configuredPostCalls++;
            configuredPostRequest = request;
            configuredPostResponse = response;
        }
    }
}
