package org.cubitus.server.ddl;

import java.nio.charset.Charset;
import mondrian.xmla.XmlaException;
import static mondrian.xmla.XmlaConstants.CLIENT_FAULT_FC;

/** Emits the standard Execute response fragment; the servlet owns SOAP envelopes and fault marshalling. */
public final class AsslXmlaResponseWriter {
    public byte[] write(String encoding) {
        return ("<ExecuteResponse xmlns=\"urn:schemas-microsoft-com:xml-analysis\"><return>"
            + "<root xmlns=\"urn:schemas-microsoft-com:xml-analysis:empty\"/></return></ExecuteResponse>")
            .getBytes(Charset.forName(encoding == null ? "UTF-8" : encoding));
    }
    public XmlaException fault(AsslParseException failure) {
        String code = switch (failure.category()) {
        case CLIENT -> "DDLClient";
        case UNSUPPORTED_FEATURE -> "DDLUnsupportedFeature";
        case ALREADY_EXISTS -> "DDLAlreadyExists";
        case NOT_FOUND -> "DDLNotFound";
        case DEPENDENCY -> "DDLDependencyViolation";
        case BOOTSTRAP_PROTECTED -> "DDLBootstrapProtected";
        };
        return new XmlaException(CLIENT_FAULT_FC, code, "Invalid XMLA management request", failure);
    }
}
