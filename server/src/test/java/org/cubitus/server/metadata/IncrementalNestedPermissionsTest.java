package org.cubitus.server.metadata;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.xml.parsers.DocumentBuilderFactory;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.security.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Real managed request definitions through the aggregate transaction boundary. */
public class IncrementalNestedPermissionsTest {
    private static final String NS = AsslCommandParser.ENGINE_NAMESPACE;
    private final AtomicLong ids = new AtomicLong(100000);
    private final CredentialCipher cipher = new CredentialCipher() {
        @Override public EncryptedCredential encrypt(char[] plaintext, CredentialIdentity identity) {
            return new EncryptedCredential("AES/GCM/NoPadding", 1, 1, new byte[]{1}, new byte[12], new byte[16]);
        }
        @Override public char[] decrypt(EncryptedCredential credential, CredentialIdentity identity) {
            throw new UnsupportedOperationException();
        }
    };

    private AsslCommand.Create full() throws Exception {
        String xml;
        try (var input = getClass().getResourceAsStream("/managed/create-full-database.xml.template")) {
            xml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String global = "<DimensionPermissions><DimensionPermission><ID>GlobalProduct</ID>"
            + "<Name>Global Product</Name><RoleID>WidgetAccess</RoleID><Read>Allowed</Read>"
            + "<AttributePermissions><AttributePermission><ID>GlobalMembers</ID><Name>Global Members</Name>"
            + "<AttributeID>ProductName</AttributeID><Read>Allowed</Read>"
            + "<AllowedSet>{[Product].[Product Name].&amp;[1]}</AllowedSet>"
            + "</AttributePermission></AttributePermissions></DimensionPermission></DimensionPermissions>";
        xml = xml.replace("</Hierarchies>\n</Dimension></Dimensions>",
            "</Hierarchies>" + global + "\n</Dimension></Dimensions>");
        var factory = DocumentBuilderFactory.newDefaultInstance(); factory.setNamespaceAware(true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        var execute = (org.w3c.dom.Element) document.getElementsByTagNameNS(
            "urn:schemas-microsoft-com:xml-analysis", "Execute").item(0);
        return (AsslCommand.Create) new AsslCommandParser().parse(execute);
    }
    private ManagedAsslAggregateTransaction transaction(AsslCommand command, Optional<MutationRequest.Aggregate> previous) {
        return new ManagedAsslAggregateTransaction(command, previous, cipher,
            () -> new UUID(0, ids.incrementAndGet()), null, new AsslSecurityMapper("issuer"));
    }
    private MutationRequest.Aggregate baseline(AsslCommand.Create full) {
        var tx = transaction(full, Optional.empty());
        tx.mutate(full, AsslCommandDispatcher.Action.CREATED);
        return tx.candidate().aggregate().orElseThrow();
    }
    private static AsslElement child(AsslElement parent, String local) {
        return parent.children().stream().filter(e -> e.name().getLocalPart().equals(local)).findFirst().orElseThrow();
    }
    private static ManagedRole without(ManagedRole role, boolean cube, boolean dimension) {
        return new ManagedRole(role.id(), role.databaseId(), role.asslId(), role.name(), role.definitionVersion(),
            role.members(), role.databasePermission(), cube ? List.of() : role.cubePermissions(),
            dimension ? List.of() : role.dimensionPermissions());
    }
    private static ManagedRole widget(MutationRequest.Aggregate aggregate) {
        return aggregate.roles().stream().filter(r -> r.asslId().equals("WidgetAccess")).findFirst().orElseThrow();
    }
    private AsslCommand.Create incremental(AsslObjectType type, String id, AsslElement definition) {
        var db = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "HelloWorld")));
        return new AsslCommand.Create(NS, db.child(type, id), Optional.of(db), false, definition);
    }
    private static AsslElement replaceWidgetMember(AsslElement value) {
        String text = value.name().getLocalPart().equals("AllowedSet")
            ? value.text().replace("&[1]", "&[2]") : value.text();
        return new AsslElement(value.name(), value.attributes(), text,
            value.children().stream().map(IncrementalNestedPermissionsTest::replaceWidgetMember).toList());
    }
    @Test public void cubeDefinitionInstallsItsNestedPermissionsForExistingRoles() throws Exception {
        var full = full(); var baseline = baseline(full); var model = baseline.model();
        var before = new MutationRequest.Aggregate(new ManagedModel(model.database(), model.sources(), model.dataSourceViews(),
            model.dimensions(), List.of()), baseline.roles().stream().map(r -> without(r, true, false)).toList(), baseline.credentials());
        var cube = child(child(full.definition(), "Cubes"), "Cube");
        var command = incremental(AsslObjectType.CUBE, "Sales", cube);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.CREATED);
        var after = tx.candidate().aggregate().orElseThrow();
        var permission = widget(after).cubePermissions().stream().filter(p -> p.asslId().equals("WidgetReadSales")).findFirst().orElseThrow();
        assertEquals(Optional.of(List.of("[Product.Product Name].[Product Name].&[1]")),
            permission.dimensions().get(0).attributes().get(0).allowedSet());
        assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
        assertEquals(widget(before).dimensionPermissions(), widget(after).dimensionPermissions());
    }
    @Test public void dimensionDefinitionInstallsItsNestedDatabaseDimensionPermissions() throws Exception {
        var full = full(); var baseline = baseline(full); var model = baseline.model();
        var before = new MutationRequest.Aggregate(new ManagedModel(model.database(), model.sources(), model.dataSourceViews(),
            List.of(), List.of()), baseline.roles().stream().map(r -> without(r, true, true)).toList(), baseline.credentials());
        var dimension = child(child(full.definition(), "Dimensions"), "Dimension");
        var command = incremental(AsslObjectType.DIMENSION, "Product", dimension);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.CREATED);
        var permission = widget(tx.candidate().aggregate().orElseThrow()).dimensionPermissions().stream()
            .filter(p -> p.asslId().equals("GlobalProduct")).findFirst().orElseThrow();
        assertEquals(Optional.of(List.of("[Product].[Product Name].&[1]")), permission.attributes().get(0).allowedSet());
        assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
    }
    @Test public void completeCubeReplacementUpdatesPermissionsWithStableIdentities() throws Exception {
        var full = full(); var before = baseline(full);
        var old = widget(before).cubePermissions().stream().filter(p -> p.asslId().equals("WidgetReadSales")).findFirst().orElseThrow();
        var cube = replaceWidgetMember(child(child(full.definition(), "Cubes"), "Cube"));
        var command = incremental(AsslObjectType.CUBE, "Sales", cube);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.REPLACED);
        var after = widget(tx.candidate().aggregate().orElseThrow());
        var changed = after.cubePermissions().stream().filter(p -> p.asslId().equals("WidgetReadSales")).findFirst().orElseThrow();
        assertEquals(old.id(), changed.id());
        assertEquals(old.dimensions().get(0).id(), changed.dimensions().get(0).id());
        assertEquals(old.dimensions().get(0).attributes().get(0).id(), changed.dimensions().get(0).attributes().get(0).id());
        assertEquals(Optional.of(List.of("[Product.Product Name].[Product Name].&[2]")), changed.dimensions().get(0).attributes().get(0).allowedSet());
        assertEquals(old.definitionVersion() + 1, changed.definitionVersion());
        assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
        assertEquals(widget(before).dimensionPermissions(), after.dimensionPermissions());
    }
    @Test public void completeCubeReplacementWithoutPermissionSubtreeRemovesItsContainedGrants() throws Exception {
        var full = full(); var before = baseline(full); var cube = child(child(full.definition(), "Cubes"), "Cube");
        cube = new AsslElement(cube.name(), cube.attributes(), cube.text(), cube.children().stream()
            .filter(value -> !value.name().getLocalPart().equals("CubePermissions")).toList());
        var command = incremental(AsslObjectType.CUBE, "Sales", cube);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.REPLACED);
        var after = widget(tx.candidate().aggregate().orElseThrow());
        assertTrue(after.cubePermissions().isEmpty());
        assertEquals(widget(before).dimensionPermissions(), after.dimensionPermissions());
        assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
    }
    @Test public void completeDimensionReplacementUpdatesOnlyItsNestedGlobalPermissions() throws Exception {
        var full = full(); var before = baseline(full);
        var old = widget(before).dimensionPermissions().get(0);
        var dimension = replaceWidgetMember(child(child(full.definition(), "Dimensions"), "Dimension"));
        var command = incremental(AsslObjectType.DIMENSION, "Product", dimension);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.REPLACED);
        var after = widget(tx.candidate().aggregate().orElseThrow());
        var changed = after.dimensionPermissions().get(0);
        assertEquals(old.id(), changed.id());
        assertEquals(old.attributes().get(0).id(), changed.attributes().get(0).id());
        assertEquals(Optional.of(List.of("[Product].[Product Name].&[2]")), changed.attributes().get(0).allowedSet());
        assertEquals(old.definitionVersion() + 1, changed.definitionVersion());
        assertEquals(widget(before).cubePermissions(), after.cubePermissions());
        assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
    }
    @Test public void fullDatabaseReplacementRenamingCubeDoesNotBumpUnchangedSecurity() throws Exception {
        var full = full(); var before = baseline(full);
        var cubes = child(full.definition(), "Cubes"); var cube = child(cubes, "Cube");
        var renamedCube = new AsslElement(cube.name(), cube.attributes(), cube.text(), cube.children().stream().map(child ->
            child.name().getLocalPart().equals("Name") ? new AsslElement(child.name(), child.attributes(), "Sales Next", child.children()) : child).toList());
        var renamedCubes = new AsslElement(cubes.name(), cubes.attributes(), cubes.text(), List.of(renamedCube));
        var definition = new AsslElement(full.definition().name(), full.definition().attributes(), full.definition().text(),
            full.definition().children().stream().map(child -> child == cubes ? renamedCubes : child).toList());
        var command = new AsslCommand.Create(NS, full.target(), full.parentObject(), true, definition);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.REPLACED);
        var after = tx.candidate().aggregate().orElseThrow();
        assertEquals("Sales Next", after.model().cubes().get(0).name());
        assertEquals(before.roles(), after.roles());
        assertFalse(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
    }
    @Test public void dimensionRenameRetainsUnchangedGlobalBindingAndSecurityVersion() throws Exception {
        var full = full(); var before = baseline(full);
        var dimension = child(child(full.definition(), "Dimensions"), "Dimension");
        var renamed = new AsslElement(dimension.name(), dimension.attributes(), dimension.text(), dimension.children().stream().map(child ->
            child.name().getLocalPart().equals("Name") ? new AsslElement(child.name(), child.attributes(), "Customer", child.children()) : child)
            .filter(child -> Set.of("ID", "Name").contains(child.name().getLocalPart())).toList());
        var path = incremental(AsslObjectType.DIMENSION, "Product", renamed).target();
        var command = new AsslCommand.Alter(NS, path, false, AsslCommand.ObjectExpansion.ObjectProperties, renamed);
        var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.ALTERED);
        var after = tx.candidate().aggregate().orElseThrow();
        assertEquals("Customer", after.model().dimensions().get(0).name());
        assertEquals(widget(before).dimensionPermissions(), widget(after).dimensionPermissions());
        assertFalse(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
    }
    private static AsslElement rebaseGlobal(AsslElement value, boolean current) {
        String text = value.name().getLocalPart().equals("AllowedSet") && current
            ? value.text().replace("[Product].[Product Name]", "[Customer].[Product Name]") : value.text();
        return new AsslElement(value.name(), value.attributes(), text,
            value.children().stream().map(child -> rebaseGlobal(child, current)).toList());
    }
    @Test public void standaloneResubmissionAfterDimensionRenameRequiresCurrentNameEvenWithChangedFlags() throws Exception {
        var full = full(); var before = baseline(full); var model = before.model();
        var old = model.dimensions().get(0);
        var renamed = new ManagedDimension(old.id(), old.databaseId(), old.asslId(), "Customer",
            old.dataSourceViewId(), old.relationId(), old.keyColumn(), old.definitionVersion() + 1,
            old.attributes(), old.hierarchies());
        var afterRename = new MutationRequest.Aggregate(new ManagedModel(model.database(), model.sources(),
            model.dataSourceViews(), List.of(renamed), model.cubes()), before.roles(), before.credentials());
        var target = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "HelloWorld")))
            .child(AsslObjectType.DIMENSION, "Product").child(AsslObjectType.DIMENSION_PERMISSION, "GlobalProduct");
        var definitionElement = child(child(child(child(full.definition(), "Dimensions"), "Dimension"), "DimensionPermissions"), "DimensionPermission");
        var command = new AsslCommand.Alter(NS, target, false, AsslCommand.ObjectExpansion.ExpandFull, definitionElement);
        for (boolean current : List.of(false, true)) {
            var attribute = new AsslSecurityMapper.AttributePermissionDefinition("GlobalMembers", "Changed members",
                "ProductName", ManagedCubePermission.Read.ALLOWED,
                Optional.of(List.of("[" + (current ? "Customer" : "Product") + "].[Product Name].&[1]")),
                Optional.empty(), true);
            var definition = new AsslSecurityMapper.DimensionPermissionDefinition("GlobalProduct", "Global Product",
                "WidgetAccess", "", false, ManagedCubePermission.Read.ALLOWED, List.of(attribute));
            var tx = transaction(command, Optional.of(afterRename));
            tx.mutate(new AsslCommandDispatcher.MappedMutation(command, AsslCommandDispatcher.Action.ALTERED, Optional.of(definition)));
            var after = tx.candidate().aggregate().orElseThrow();
            Runnable validate = () -> new MondrianModelCompiler().compile(after.model(), 1, after.roles(), new MondrianSecurityCompiler("issuer"));
            if (current) validate.run(); else assertThrows(IllegalArgumentException.class, validate::run);
        }
    }
    @Test public void standaloneCubeGrantResubmissionAfterUsageRenameRequiresCurrentUsageName() throws Exception {
        var full = full(); var before = baseline(full); var model = before.model();
        var cube = model.cubes().get(0); var group = cube.measureGroups().get(0); var usage = group.dimensionUsages().get(0);
        var renamedUsage = new ManagedDimensionUsage(usage.id(), usage.measureGroupId(), usage.dimensionId(),
            usage.asslId(), "Buyer", usage.foreignKey(), usage.attributeId());
        var renamedGroup = new ManagedMeasureGroup(group.id(), group.cubeId(), group.asslId(), group.name(),
            group.dataSourceId(), group.dataSourceViewId(), group.factRelationId(), group.grainColumn(),
            group.definitionVersion() + 1, group.measures(), List.of(renamedUsage));
        var renamedCube = new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(),
            cube.dataSourceViewId(), cube.definitionVersion() + 1, List.of(renamedGroup));
        var afterRename = new MutationRequest.Aggregate(new ManagedModel(model.database(), model.sources(),
            model.dataSourceViews(), model.dimensions(), List.of(renamedCube)), before.roles(), before.credentials());
        var target = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "HelloWorld")))
            .child(AsslObjectType.CUBE, "Sales").child(AsslObjectType.CUBE_PERMISSION, "WidgetReadSales");
        var element = child(child(child(child(full.definition(), "Cubes"), "Cube"), "CubePermissions"), "CubePermission");
        var command = new AsslCommand.Alter(NS, target, false, AsslCommand.ObjectExpansion.ExpandFull, element);
        for (boolean current : List.of(false, true)) {
            var attribute = new AsslSecurityMapper.AttributePermissionDefinition("WidgetMembers", "Changed members",
                "ProductName", ManagedCubePermission.Read.ALLOWED,
                Optional.of(List.of(current ? "[Buyer].[Product Name].&[1]" : "[Product.Product Name].[Product Name].&[1]")),
                Optional.empty(), false);
            var dimension = new AsslSecurityMapper.DimensionPermissionDefinition("WidgetReadProduct", "Widget Product Access",
                "", "Product", true, ManagedCubePermission.Read.ALLOWED, List.of(attribute));
            var definition = new AsslSecurityMapper.CubePermissionDefinition("WidgetReadSales", "Widget Sales Access",
                "WidgetAccess", ManagedCubePermission.Read.ALLOWED, List.of(dimension));
            var tx = transaction(command, Optional.of(afterRename));
            tx.mutate(new AsslCommandDispatcher.MappedMutation(command, AsslCommandDispatcher.Action.ALTERED, Optional.of(definition)));
            var after = tx.candidate().aggregate().orElseThrow();
            Runnable validate = () -> new MondrianModelCompiler().compile(after.model(), 1, after.roles(), new MondrianSecurityCompiler("issuer"));
            if (current) validate.run(); else assertThrows(IllegalArgumentException.class, validate::run);
        }
    }
    @Test public void standaloneGrantResubmissionAfterAttributeRenameRequiresCurrentAttributeName() throws Exception {
        var full = full(); var before = baseline(full); var model = before.model(); var dimension = model.dimensions().get(0);
        var attribute = dimension.attributes().stream().filter(a -> a.asslId().equals("ProductName")).findFirst().orElseThrow();
        var renamedAttribute = new ManagedDimensionAttribute(attribute.id(), attribute.dimensionId(), attribute.asslId(),
            "Product Label", attribute.relationId(), attribute.keyColumn(), attribute.nameColumn(), attribute.dataType());
        var renamedDimension = new ManagedDimension(dimension.id(), dimension.databaseId(), dimension.asslId(), dimension.name(),
            dimension.dataSourceViewId(), dimension.relationId(), dimension.keyColumn(), dimension.definitionVersion() + 1,
            dimension.attributes().stream().map(a -> a.id().equals(attribute.id()) ? renamedAttribute : a).toList(), dimension.hierarchies());
        var afterRename = new MutationRequest.Aggregate(new ManagedModel(model.database(), model.sources(),
            model.dataSourceViews(), List.of(renamedDimension), model.cubes()), before.roles(), before.credentials());
        var target = new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "HelloWorld")))
            .child(AsslObjectType.DIMENSION, "Product").child(AsslObjectType.DIMENSION_PERMISSION, "GlobalProduct");
        var element = child(child(child(child(full.definition(), "Dimensions"), "Dimension"), "DimensionPermissions"), "DimensionPermission");
        var command = new AsslCommand.Alter(NS, target, false, AsslCommand.ObjectExpansion.ExpandFull, element);
        for (boolean current : List.of(false, true)) {
            var grant = new AsslSecurityMapper.AttributePermissionDefinition("GlobalMembers", "Changed members",
                "ProductName", ManagedCubePermission.Read.ALLOWED,
                Optional.of(List.of("[Product].[" + (current ? "Product Label" : "Product Name") + "].&[1]")),
                Optional.empty(), true);
            var definition = new AsslSecurityMapper.DimensionPermissionDefinition("GlobalProduct", "Global Product",
                "WidgetAccess", "", false, ManagedCubePermission.Read.ALLOWED, List.of(grant));
            var tx = transaction(command, Optional.of(afterRename));
            tx.mutate(new AsslCommandDispatcher.MappedMutation(command, AsslCommandDispatcher.Action.ALTERED, Optional.of(definition)));
            var after = tx.candidate().aggregate().orElseThrow();
            Runnable validate = () -> new MondrianModelCompiler().compile(after.model(), 1, after.roles(), new MondrianSecurityCompiler("issuer"));
            if (current) validate.run(); else assertThrows(IllegalArgumentException.class, validate::run);
        }
    }
    @Test public void resubmittedGlobalGrantMustUseCurrentDimensionName() throws Exception {
        var full = full(); var before = baseline(full);
        var dimension = child(child(full.definition(), "Dimensions"), "Dimension");
        var renamed = new AsslElement(dimension.name(), dimension.attributes(), dimension.text(), dimension.children().stream().map(child ->
            child.name().getLocalPart().equals("Name") ? new AsslElement(child.name(), child.attributes(), "Customer", child.children()) : child).toList());
        for (boolean current : List.of(false, true)) {
            var command = incremental(AsslObjectType.DIMENSION, "Product", rebaseGlobal(renamed, current));
            var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.REPLACED);
            var after = tx.candidate().aggregate().orElseThrow();
            Runnable validate = () -> new MondrianModelCompiler().compile(after.model(), 1, after.roles(), new MondrianSecurityCompiler("issuer"));
            if (current) validate.run(); else assertThrows(IllegalArgumentException.class, validate::run);
        }
    }
    @Test public void cubeObjectPropertiesPreservesOmittedPermissionsAndAppliesProvidedPermissions() throws Exception {
        var full = full(); var before = baseline(full); var cube = child(child(full.definition(), "Cubes"), "Cube");
        var path = incremental(AsslObjectType.CUBE, "Sales", cube).target();
        for (boolean include : List.of(false, true)) {
            var changed = replaceWidgetMember(cube);
            var properties = new AsslElement(changed.name(), changed.attributes(), changed.text(), changed.children().stream()
                .filter(c -> Set.of("ID", "Name", "DataSourceViewID").contains(c.name().getLocalPart())
                    || include && c.name().getLocalPart().equals("CubePermissions")).toList());
            var command = new AsslCommand.Alter(NS, path, false, AsslCommand.ObjectExpansion.ObjectProperties, properties);
            var tx = transaction(command, Optional.of(before)); tx.mutate(command, AsslCommandDispatcher.Action.ALTERED);
            var after = widget(tx.candidate().aggregate().orElseThrow());
            if (!include) {
                assertEquals(widget(before).cubePermissions(), after.cubePermissions());
                assertFalse(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
            } else {
                assertEquals(Optional.of(List.of("[Product.Product Name].[Product Name].&[2]")),
                    after.cubePermissions().get(0).dimensions().get(0).attributes().get(0).allowedSet());
                assertTrue(tx.candidate().change().kinds().contains(MetadataChangeKind.SECURITY));
            }
        }
    }
}
