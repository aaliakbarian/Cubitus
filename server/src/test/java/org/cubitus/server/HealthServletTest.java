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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.Test;
import org.mockito.MockMakers;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

public class HealthServletTest {
    @Test
    public void getReturnsOkLivenessResponse() throws Exception {
        HealthServlet servlet = new HealthServlet();
        HttpServletRequest request = mock(
            HttpServletRequest.class,
            withSettings().mockMaker(MockMakers.PROXY));
        HttpServletResponse response = mock(
            HttpServletResponse.class,
            withSettings().mockMaker(MockMakers.PROXY));
        StringWriter body = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        servlet.doGet(request, response);

        verify(response).setStatus(HttpServletResponse.SC_OK);
        verify(response).setContentType("text/plain; charset=UTF-8");
        assertEquals("OK", body.toString());
    }
}
