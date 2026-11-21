package org.cubitus.server.security;

import java.sql.SQLException;
import java.util.Properties;
import mondrian.olap.MondrianException;
import mondrian.xmla.XmlaException;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import mondrian.xmla.XmlaResponse;
import org.olap4j.OlapConnection;
import static mondrian.xmla.XmlaConstants.*;

/** Applies connectionless policy before entering the inherited XMLA implementation. */
public final class SecuredXmlaHandler extends XmlaHandler {
    private final XmlaRequestAuthorization authorization;

    public SecuredXmlaHandler(ConnectionFactory factory) {
        super(factory);
        authorization = new XmlaRequestAuthorization(factory);
    }

    @Override public void process(XmlaRequest request, XmlaResponse response) throws XmlaException {
        RequestSecurityContext.require();
        try {
            var requirement = authorization.classify(request);
            if (requirement.level() == XmlaRequestAuthorization.Level.CATALOG_PREFLIGHT) {
                Properties properties = new Properties();
                if (request.getUsername() != null) {
                    properties.setProperty("user", request.getUsername());
                }
                if (request.getPassword() != null) {
                    properties.setProperty("password", request.getPassword());
                }
                // The inherited seam takes DataSourceInfo first and XMLA Catalog second.
                try (OlapConnection connection = getConnection(request.getProperties().get("DataSourceInfo"),
                    requirement.catalog(), request.getRoleName(), properties)) {
                    // Opening through the secured factory applies roles before returning.
                } catch (XmlaException e) {
                    throw e;
                } catch (SQLException | MondrianException e) {
                    throw new XmlaException(CLIENT_FAULT_FC, HSB_CONNECTION_DATA_SOURCE_CODE,
                        HSB_CONNECTION_DATA_SOURCE_FAULT_FS, e);
                }
            }
            super.process(request, response);
        } catch (AccessDeniedException e) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_ACCESS_DENIED_CODE, HSB_ACCESS_DENIED_FAULT_FS, e);
        }
    }
}
