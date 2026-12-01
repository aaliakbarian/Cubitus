package org.cubitus.server.ddl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import mondrian.xmla.XmlaException;
import org.junit.Test;
import static org.junit.Assert.*;

public class AsslXmlaResponseWriterTest {
    @Test public void successIsStandardXmlaEmptyExecuteResponseInRequestedEncoding() throws Exception {
        byte[] bytes = new AsslXmlaResponseWriter().write("UTF-16LE");
        String text = new String(bytes, StandardCharsets.UTF_16LE);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var root = factory.newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
            .getDocumentElement();
        assertEquals("ExecuteResponse", root.getLocalName());
        assertEquals("urn:schemas-microsoft-com:xml-analysis", root.getNamespaceURI());
        assertEquals(1, root.getElementsByTagNameNS("urn:schemas-microsoft-com:xml-analysis:empty", "root").getLength());
        assertFalse(text.contains("Cubitus"));
    }
    @Test public void faultsKeepClientCategoryAndCauseForInheritedSoapHandling() {
        AsslParseException failure = new AsslParseException(AsslParseException.Category.UNSUPPORTED_FEATURE,
            "Unsupported object");
        XmlaException fault = new AsslXmlaResponseWriter().fault(failure);
        assertSame(failure, fault.getCause());
        assertTrue(fault.getCode().contains("Unsupported"));
    }
}
