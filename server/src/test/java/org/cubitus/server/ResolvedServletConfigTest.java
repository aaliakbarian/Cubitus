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

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;

import mondrian.xmla.XmlaServlet;
import org.junit.Test;
import org.mockito.MockMakers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.when;

public class ResolvedServletConfigTest {
    @Test
    public void delegatesServletPropertiesAndOverridesDatasourceParameter() {
        ServletConfig delegate = mock(
            ServletConfig.class, withSettings().mockMaker(MockMakers.PROXY));
        ServletContext context = mock(
            ServletContext.class, withSettings().mockMaker(MockMakers.PROXY));
        when(delegate.getServletName()).thenReturn("xmla");
        when(delegate.getServletContext()).thenReturn(context);
        when(delegate.getInitParameter("Callbacks")).thenReturn("callback.Class");
        when(delegate.getInitParameter(XmlaServlet.PARAM_DATASOURCES_CONFIG))
            .thenReturn("obsolete.xml");
        when(delegate.getInitParameterNames()).thenReturn(
            Collections.enumeration(Arrays.asList(
                "Callbacks", XmlaServlet.PARAM_DATASOURCES_CONFIG)));

        ResolvedServletConfig resolved = new ResolvedServletConfig(
            delegate, "file:///opt/cubitus/config/datasources.xml");

        assertEquals("xmla", resolved.getServletName());
        assertSame(context, resolved.getServletContext());
        assertEquals("callback.Class", resolved.getInitParameter("Callbacks"));
        assertEquals(
            "file:///opt/cubitus/config/datasources.xml",
            resolved.getInitParameter(XmlaServlet.PARAM_DATASOURCES_CONFIG));

        List<String> names = Collections.list(resolved.getInitParameterNames());
        assertEquals(
            Set.of("Callbacks", XmlaServlet.PARAM_DATASOURCES_CONFIG),
            names.stream().collect(Collectors.toSet()));
        assertEquals(1, Collections.frequency(
            names, XmlaServlet.PARAM_DATASOURCES_CONFIG));
    }

    @Test
    public void addsDatasourceParameterWhenDelegateOmitsIt() {
        ServletConfig delegate = mock(
            ServletConfig.class, withSettings().mockMaker(MockMakers.PROXY));
        when(delegate.getInitParameterNames()).thenReturn(
            Collections.enumeration(Collections.singleton("Callbacks")));

        ResolvedServletConfig resolved = new ResolvedServletConfig(
            delegate, "file:///opt/cubitus/config/datasources.xml");

        assertEquals(
            Arrays.asList("Callbacks", XmlaServlet.PARAM_DATASOURCES_CONFIG),
            Collections.list(resolved.getInitParameterNames()));
    }
}
