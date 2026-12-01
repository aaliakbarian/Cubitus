package org.cubitus.server.model.security;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.cubitus.server.ddl.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AsslSecurityMapperTest {
    static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    final AsslSecurityMapper mapper = new AsslSecurityMapper("https://Issuer.example/Realm");
    @Test public void standardMemberNameIsExactSubjectInConfiguredIssuer() {
        var role = (AsslSecurityMapper.RoleDefinition) mapper.map(AsslObjectType.ROLE,
            definition("<Role><ID>r</ID><Name>Readers</Name><Members><Member><Name>Subject-A</Name></Member>"
                + "<Member><Name>subject-a</Name></Member></Members></Role>"));
        assertEquals(List.of(new ManagedRoleMember("https://Issuer.example/Realm", "Subject-A"),
            new ManagedRoleMember("https://Issuer.example/Realm", "subject-a")), role.members());
        assertThrows(UnsupportedOperationException.class, () -> role.members().clear());
        unsupported(AsslObjectType.ROLE, "<Role><ID>r</ID><Name>R</Name><Members><Member><Name>x</Name></Member>"
            + "<Member><Name>x</Name></Member></Members></Role>");
        unsupported(AsslObjectType.ROLE, "<Role><ID>r</ID><Members><Member><Name> Subject-A </Name></Member></Members></Role>");
        unsupported(AsslObjectType.ROLE, "<Role><ID>r</ID><Members><Member><Name>&#160;Subject-A</Name></Member></Members></Role>");
        unsupported(AsslObjectType.ROLE, "<Role><ID>r</ID><Members><Member><Name>Subject-A&#160;</Name></Member></Members></Role>");
    }
    @Test public void databaseFlagsUseStandardValuesAndDoNotExpandBasicDefinitionAccess() {
        var permission = (AsslSecurityMapper.DatabasePermissionDefinition) mapper.map(AsslObjectType.DATABASE_PERMISSION,
            definition("<DatabasePermission><ID>p</ID><Name>P</Name><RoleID>r</RoleID><Administer>true</Administer>"
                + "<ReadDefinition>Allowed</ReadDefinition><Process>1</Process></DatabasePermission>"));
        assertTrue(permission.administer()); assertTrue(permission.readDefinition()); assertTrue(permission.process());
        assertEquals("r", permission.roleId());
        for (String value : List.of("Basic", "true", "ALL")) unsupported(AsslObjectType.DATABASE_PERMISSION,
            "<DatabasePermission><ID>p</ID><RoleID>r</RoleID><ReadDefinition>" + value + "</ReadDefinition></DatabasePermission>");
    }
    @Test public void mapsCubeDimensionAndAttributeReadsWithStaticSetsAndVisualTotals() {
        var cube = (AsslSecurityMapper.CubePermissionDefinition) mapper.map(AsslObjectType.CUBE_PERMISSION,
            definition("<CubePermission><ID>p</ID><RoleID>r</RoleID><Read>Allowed</Read>"
                + "<DimensionPermissions><DimensionPermission xsi:type='CubeDimensionPermission'><ID>d</ID><CubeDimensionID>Customer</CubeDimensionID>"
                + "<Read>Allowed</Read><AttributePermissions><AttributePermission><ID>a</ID><AttributeID>Name</AttributeID>"
                + "<Read>Allowed</Read><AllowedSet>{[Customer].[Name].&amp;[A]}</AllowedSet><VisualTotals>true</VisualTotals>"
                + "</AttributePermission></AttributePermissions></DimensionPermission></DimensionPermissions></CubePermission>"));
        assertEquals(ManagedCubePermission.Read.ALLOWED, cube.read());
        var dimension = cube.dimensions().get(0); assertEquals("Customer", dimension.dimensionId());
        var attribute = dimension.attributes().get(0);
        assertEquals("Name", attribute.attributeId()); assertTrue(attribute.visualTotals());
        assertEquals(List.of("[Customer].[Name].&[A]"), attribute.allowedSet().orElseThrow());
        var denied = (AsslSecurityMapper.AttributePermissionDefinition) mapper.map(AsslObjectType.ATTRIBUTE_PERMISSION,
            definition("<AttributePermission><ID>a</ID><AttributeID>Name</AttributeID><Read>Allowed</Read>"
                + "<DeniedSet>{[Customer].[Name].&amp;[B]}</DeniedSet><VisualTotals>false</VisualTotals></AttributePermission>"));
        assertEquals(List.of("[Customer].[Name].&[B]"), denied.deniedSet().orElseThrow()); assertFalse(denied.visualTotals());
        var databaseDimension = (AsslSecurityMapper.DimensionPermissionDefinition) mapper.map(AsslObjectType.DIMENSION_PERMISSION,
            definition("<DimensionPermission><ID>d</ID><RoleID>r</RoleID><Read>None</Read></DimensionPermission>"));
        assertEquals(ManagedCubePermission.Read.NONE, databaseDimension.read());
    }
    @Test public void rejectsUnsupportedGrantShapesInsteadOfApproximatingThem() {
        for (String field : List.of("<VisualTotals>HIDDEN</VisualTotals>", "<Read>ReadWrite</Read>",
            "<AllowedSet>{[D].[H].[M]}</AllowedSet><DeniedSet>{[D].[H].[N]}</DeniedSet>",
            "<AllowedSet>{UserName()}</AllowedSet>", "<Unknown>true</Unknown>")) {
            unsupported(AsslObjectType.ATTRIBUTE_PERMISSION,
                "<AttributePermission><ID>a</ID><AttributeID>Name</AttributeID>" + field + "</AttributePermission>");
        }
        unsupported(AsslObjectType.CUBE_PERMISSION,
            "<CubePermission><ID>p</ID><RoleID>r</RoleID><Read>Allowed</Read><Process>true</Process></CubePermission>");
        unsupported(AsslObjectType.CUBE_PERMISSION,
            "<CubePermission><ID>p</ID><RoleID>r</RoleID><CubeDimensionPermissions><CubeDimensionPermission>"
                + "<ID>d</ID><CubeDimensionID>Customer</CubeDimensionID></CubeDimensionPermission></CubeDimensionPermissions></CubePermission>");
    }
    @Test public void officialCubeDimensionTypeAndCollectionPassActualParserBeforeMapping() {
        String xml = "<Create xmlns='" + NS + "' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>"
            + "<ParentObject><DatabaseID>D</DatabaseID><CubeID>Sales</CubeID></ParentObject><ObjectDefinition>"
            + "<CubePermission><ID>p</ID><RoleID>r</RoleID><Read>Allowed</Read><DimensionPermissions>"
            + "<DimensionPermission xsi:type='CubeDimensionPermission'><ID>d</ID><CubeDimensionID>Customer</CubeDimensionID>"
            + "<Read>None</Read></DimensionPermission></DimensionPermissions></CubePermission></ObjectDefinition></Create>";
        String execute = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>" + xml
            + "</Command><Properties><PropertyList/></Properties></Execute>";
        var command = (AsslCommand.Create) new AsslCommandParser().parse(execute.getBytes(StandardCharsets.UTF_8));
        var permission = (AsslSecurityMapper.CubePermissionDefinition) mapper.map(AsslObjectType.CUBE_PERMISSION, command.definition());
        assertEquals(ManagedCubePermission.Read.NONE, permission.dimensions().get(0).read());
    }
    @Test public void standaloneCubeDimensionPermissionUsesStandardObjectPathForAllThreeCommands() {
        String parent = "<DatabaseID>D</DatabaseID><CubeID>Sales</CubeID><CubePermissionID>p</CubePermissionID>";
        String object = "<Object>" + parent + "<DimensionPermissionID>d</DimensionPermissionID></Object>";
        String definition = "<ObjectDefinition><DimensionPermission xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xsi:type='CubeDimensionPermission'><ID>d</ID><CubeDimensionID>Customer</CubeDimensionID><Read>Allowed</Read>"
            + "</DimensionPermission></ObjectDefinition>";
        for (String command : List.of("<Create><ParentObject>" + parent + "</ParentObject>" + definition + "</Create>",
            "<Alter>" + object + definition + "</Alter>", "<Delete>" + object + "</Delete>")) {
            var parsed = management(command);
            assertEquals(AsslObjectType.DIMENSION_PERMISSION, parsed.target().last().type());
            AsslElement element = parsed instanceof AsslCommand.Create create ? create.definition()
                : parsed instanceof AsslCommand.Alter alter ? alter.definition() : null;
            if (element != null) assertTrue(((AsslSecurityMapper.DimensionPermissionDefinition)
                mapper.map(AsslObjectType.DIMENSION_PERMISSION, element)).cubeScoped());
        }
    }
    @Test public void legacyCubeDimensionPathAndWrongTypeHostAreUnsupported() {
        for (String command : List.of(
            "<Delete><Object><DatabaseID>D</DatabaseID><CubeID>C</CubeID><CubePermissionID>p</CubePermissionID>"
                + "<CubeDimensionPermissionID>d</CubeDimensionPermissionID></Object></Delete>",
            "<Create><ParentObject><DatabaseID>D</DatabaseID><DimensionID>Customer</DimensionID></ParentObject><ObjectDefinition>"
                + "<DimensionPermission xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='CubeDimensionPermission'>"
                + "<ID>d</ID><CubeDimensionID>Customer</CubeDimensionID></DimensionPermission></ObjectDefinition></Create>")) {
            assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
                assertThrows(AsslParseException.class, () -> management(command)).category());
        }
    }
    private static AsslCommand management(String command) {
        command = command.replaceFirst(">", " xmlns='" + NS + "'>");
        return new AsslCommandParser().parse(("<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>" + command
            + "</Command><Properties><PropertyList/></Properties></Execute>").getBytes(StandardCharsets.UTF_8));
    }
    static AsslElement definition(String xml) {
        try {
            var factory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance(); factory.setNamespaceAware(true);
            var root = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(
                xml.replaceFirst(">", " xmlns=\"" + NS + "\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">")
                    .getBytes(StandardCharsets.UTF_8))).getDocumentElement();
            return copy(root);
        } catch (Exception failure) { throw new AssertionError(failure); }
    }
    private static AsslElement copy(org.w3c.dom.Element element) {
        List<AsslElement> children = new ArrayList<>(); StringBuilder text = new StringBuilder();
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof org.w3c.dom.Element nested) children.add(copy(nested));
            else text.append(child.getNodeValue());
        }
        Map<javax.xml.namespace.QName, String> attributes = new HashMap<>();
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            var attribute = element.getAttributes().item(i);
            attributes.put(new javax.xml.namespace.QName(attribute.getNamespaceURI() == null ? "" : attribute.getNamespaceURI(),
                attribute.getLocalName()), attribute.getNodeValue());
        }
        return new AsslElement(new javax.xml.namespace.QName(element.getNamespaceURI(), element.getLocalName()),
            attributes, text.toString(), children);
    }
    private void unsupported(AsslObjectType type, String xml) {
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> mapper.map(type, definition(xml))).category());
    }
}
