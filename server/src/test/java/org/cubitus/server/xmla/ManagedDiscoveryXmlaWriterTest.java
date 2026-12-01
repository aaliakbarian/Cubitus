package org.cubitus.server.xmla;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import mondrian.xmla.Enumeration.ResponseMimeType;
import mondrian.xmla.impl.DefaultXmlaResponse;
import org.junit.Test;
import static org.junit.Assert.*;

public class ManagedDiscoveryXmlaWriterTest {
    @Test public void schemaAndDataContentIncludesSchemaAndOneMetadataRow() throws Exception {
        var output = new ByteArrayOutputStream();
        var response = new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP);
        new ManagedDiscoveryXmlaWriter().write(response, "<Database/>", "SchemaData");
        var factory = DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(1, document.getElementsByTagNameNS("http://www.w3.org/2001/XMLSchema", "schema").getLength());
        assertEquals(1, document.getElementsByTagNameNS("urn:schemas-microsoft-com:xml-analysis:rowset", "row").getLength());
        var elements = document.getElementsByTagNameNS("http://www.w3.org/2001/XMLSchema", "element");
        var names = new java.util.HashSet<String>();
        for (int i = 0; i < elements.getLength(); i++) names.add(((org.w3c.dom.Element) elements.item(i)).getAttribute("name"));
        assertTrue(names.containsAll(java.util.Set.of("METADATA", "DatabaseID", "DimensionID", "CubeID",
            "MeasureGroupID", "DimensionPermissionID", "RoleID", "DatabasePermissionID", "DataSourceID",
            "CubePermissionID", "DataSourceViewID", "ObjectExpansion")));
    }
    @Test public void schemaOnlyContentHasNoDataRow() throws Exception {
        var output = new ByteArrayOutputStream();
        var response = new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP);
        new ManagedDiscoveryXmlaWriter().write(response, "<Database/>", "Schema");
        var factory = DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(1, document.getElementsByTagNameNS("http://www.w3.org/2001/XMLSchema", "schema").getLength());
        assertEquals(0, document.getElementsByTagNameNS("urn:schemas-microsoft-com:xml-analysis:rowset", "row").getLength());
    }
    @Test public void metadataIsEscapedIntoExactlyOneStandardRow() throws Exception {
        var output = new ByteArrayOutputStream();
        var response = new DefaultXmlaResponse(output, "UTF-8", ResponseMimeType.SOAP);
        String metadata = "<Database xmlns=\"http://schemas.microsoft.com/analysisservices/2003/engine\"><ID>a&amp;b</ID></Database>";
        new ManagedDiscoveryXmlaWriter().write(response, metadata);
        var factory = DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(output.toByteArray()));
        var rows = document.getElementsByTagNameNS("urn:schemas-microsoft-com:xml-analysis:rowset", "row");
        assertEquals(1, rows.getLength());
        var fields = document.getElementsByTagNameNS("urn:schemas-microsoft-com:xml-analysis:rowset", "METADATA");
        assertEquals(1, fields.getLength());
        assertEquals(metadata, fields.item(0).getTextContent());
    }
}
