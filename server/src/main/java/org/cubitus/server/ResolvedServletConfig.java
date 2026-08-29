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

import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Objects;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;

import mondrian.xmla.XmlaServlet;

final class ResolvedServletConfig implements ServletConfig {
    private final ServletConfig delegate;
    private final String dataSourcesUri;

    ResolvedServletConfig(ServletConfig delegate, String dataSourcesUri) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.dataSourcesUri = Objects.requireNonNull(dataSourcesUri, "dataSourcesUri");
    }

    @Override
    public String getServletName() {
        return delegate.getServletName();
    }

    @Override
    public ServletContext getServletContext() {
        return delegate.getServletContext();
    }

    @Override
    public String getInitParameter(String name) {
        return XmlaServlet.PARAM_DATASOURCES_CONFIG.equals(name)
            ? dataSourcesUri
            : delegate.getInitParameter(name);
    }

    @Override
    public Enumeration<String> getInitParameterNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        delegate.getInitParameterNames().asIterator().forEachRemaining(names::add);
        names.add(XmlaServlet.PARAM_DATASOURCES_CONFIG);
        return Collections.enumeration(names);
    }
}
