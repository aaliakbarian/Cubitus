package org.cubitus.server.xmla;

import mondrian.xmla.SaxWriter;
import mondrian.xmla.XmlaResponse;
import static mondrian.xmla.XmlaConstants.*;

/** Emits the XMLA rowset with the ASSL document as escaped METADATA text. */
public final class ManagedDiscoveryXmlaWriter {
    public void write(XmlaResponse response, String metadata) {
        write(response, metadata, "Data");
    }
    public void write(XmlaResponse response, String metadata, String content) {
        if (!java.util.Set.of("Data", "Schema", "SchemaData", "None").contains(content))
            throw new IllegalArgumentException("Invalid XMLA Content");
        SaxWriter writer = response.getWriter();
        writer.startDocument();
        writer.startElement("DiscoverResponse", "xmlns", NS_XMLA);
        writer.startElement("return");
        writer.startElement("root", "xmlns", NS_XMLA_ROWSET, "xmlns:xsi", NS_XSI, "xmlns:xsd", NS_XSD);
        if (content.equals("Schema") || content.equals("SchemaData")) {
            writer.startElement("xsd:schema", "targetNamespace", NS_XMLA_ROWSET,
                "xmlns:xsd", NS_XSD, "xmlns", NS_XMLA_ROWSET, "elementFormDefault", "qualified");
            writer.startElement("xsd:element", "name", "root");
            writer.startElement("xsd:complexType"); writer.startElement("xsd:sequence");
            writer.startElement("xsd:element", "name", "row", "minOccurs", "0", "maxOccurs", "unbounded");
            writer.startElement("xsd:complexType"); writer.startElement("xsd:sequence");
            writer.element("xsd:element", "name", "METADATA", "type", "xsd:string");
            writer.element("xsd:element", "name", "DatabaseID", "type", "xsd:string", "minOccurs", "0");
            for (String restriction : java.util.List.of("DimensionID", "CubeID", "MeasureGroupID", "DimensionPermissionID",
                "RoleID", "DatabasePermissionID", "DataSourceID", "CubePermissionID", "DataSourceViewID"))
                writer.element("xsd:element", "name", restriction, "type", "xsd:string", "minOccurs", "0");
            writer.element("xsd:element", "name", "ObjectExpansion", "type", "xsd:string", "minOccurs", "0");
            writer.endElement(); writer.endElement(); writer.endElement();
            writer.endElement(); writer.endElement(); writer.endElement(); writer.endElement();
        }
        if (content.equals("Data") || content.equals("SchemaData")) {
            writer.startSequence(null, "row"); writer.startElement("row"); writer.textElement("METADATA", metadata);
            writer.endElement(); writer.endSequence();
        }
        writer.endElement(); writer.endElement(); writer.endElement();
        writer.endDocument();
    }
}
