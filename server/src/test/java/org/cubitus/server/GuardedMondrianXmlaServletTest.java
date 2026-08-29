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
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Properties;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaServlet;
import org.junit.Test;
import org.mockito.MockMakers;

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

        assertSame(configuredFactory, actual);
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
