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
