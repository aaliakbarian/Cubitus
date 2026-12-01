package org.cubitus.server.metadata;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.charset.StandardCharsets;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class ManagedAsslAggregateTransactionTest {
    private static final String NS = AsslCommandParser.ENGINE_NAMESPACE;
    private static final UUID DB = ModelValidatorTest.DB;
    private final AtomicLong ids = new AtomicLong(9700);
    private final CredentialCipher cipher = mock(CredentialCipher.class,
        withSettings().mockMaker(MockMakers.PROXY));

    @Test public void databaseScalarRenameIsPresentationOnlyButFullReplacementRemainsStructural() {
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 4, "Sales"), List.of(), Map.of());
        AsslElement renamed = object("Database", field("ID", "Database"), field("Name", "Renamed Sales"));
        AsslCommand scalar = new AsslCommand.Alter(NS, database(), false,
            AsslCommand.ObjectExpansion.ObjectProperties, renamed);
        var scalarTransaction = transaction(scalar, Optional.of(current));
        scalarTransaction.mutate(scalar, AsslCommandDispatcher.Action.ALTERED);
        assertEquals(Set.of(MetadataChangeKind.PRESENTATION), scalarTransaction.candidate().change().kinds());
        var changed = scalarTransaction.candidate().aggregate().orElseThrow().model();
        assertEquals("Renamed Sales", changed.database().name());
        assertEquals(current.model().database().id(), changed.database().id());
        assertEquals(current.model().sources(), changed.sources());
        assertEquals(current.model().dataSourceViews(), changed.dataSourceViews());
        assertEquals(current.model().dimensions(), changed.dimensions());
        assertEquals(current.model().cubes(), changed.cubes());
        assertEquals(current.model().database().definitionVersion() + 1, changed.database().definitionVersion());
        AsslCommand full = new AsslCommand.Alter(NS, database(), false,
            AsslCommand.ObjectExpansion.ExpandFull, renamed);
        var fullTransaction = transaction(full, Optional.of(current));
        fullTransaction.mutate(full, AsslCommandDispatcher.Action.ALTERED);
        assertEquals(Set.of(MetadataChangeKind.STRUCTURAL), fullTransaction.candidate().change().kinds());
        AsslCommand allowCreate = new AsslCommand.Alter(NS, database(), true,
            AsslCommand.ObjectExpansion.ObjectProperties, renamed);
        var createTransaction = transaction(allowCreate, Optional.empty());
        createTransaction.mutate(allowCreate, AsslCommandDispatcher.Action.CREATED);
        assertEquals(Set.of(MetadataChangeKind.STRUCTURAL), createTransaction.candidate().change().kinds());
    }

    @Test public void createsAnIncrementalDatabaseAndProducesOneStructuredCandidate() {
        AsslCommand command = create(path(AsslObjectType.DATABASE, "Database"),
            object("Database", field("ID", "Database"), field("Name", "Sales")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.empty());

        assertFalse(transaction.exists(command.target()));
        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Candidate candidate = transaction.candidate();
        MutationRequest.Aggregate aggregate = candidate.aggregate().orElseThrow();
        assertEquals("Database", aggregate.model().database().asslId());
        assertEquals("Sales", aggregate.model().database().name());
        assertTrue(aggregate.model().sources().isEmpty());
        assertEquals(Set.of(MetadataChangeKind.STRUCTURAL), candidate.change().kinds());
    }

    @Test public void atomicallyMapsACompleteSupportedDatabaseSubtree() {
        EncryptedCredential encrypted = new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[] {1}, new byte[12], new byte[16]);
        when(cipher.encrypt(any(char[].class), any())).thenReturn(encrypted);
        AsslCommand command = parse("""
            <Create xmlns='%s'><ObjectDefinition><Database><ID>Database</ID><Name>Sales</Name>
              <DataSources><DataSource><ID>Warehouse</ID><Name>Warehouse</Name>
                <ConnectionString>JdbcUrl=jdbc:postgresql://warehouse/db;JdbcDriver=org.postgresql.Driver;User ID=reader;Password=secret</ConnectionString>
              </DataSource></DataSources>
              <DataSourceViews><DataSourceView><ID>Dsv</ID><Name>Warehouse view</Name><DataSourceID>Warehouse</DataSourceID><Schema>
                <xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'
                  xmlns:msdata='urn:schemas-microsoft-com:xml-msdata'
                  xmlns:msprop='urn:schemas-microsoft-com:xml-msprop'>
                  <xs:element name='Dataset' msdata:IsDataSet='true'><xs:complexType>
                    <xs:choice minOccurs='0' maxOccurs='unbounded'>
                      <xs:element name='Fact' msprop:DbSchemaName='public' msprop:DbTableName='fact_sales'
                        msprop:FriendlyName='f'><xs:complexType><xs:sequence>
                          <xs:element name='id' type='xs:int'/><xs:element name='product_id' type='xs:int'/>
                          <xs:element name='amount' type='xs:decimal'/>
                        </xs:sequence></xs:complexType></xs:element>
                    </xs:choice></xs:complexType>
                    <xs:unique name='FactKey' msdata:PrimaryKey='true'>
                      <xs:selector xpath='.//Fact'/><xs:field xpath='id'/>
                    </xs:unique>
                  </xs:element>
                </xs:schema>
              </Schema></DataSourceView></DataSourceViews>
              <Dimensions><Dimension><ID>Product</ID><Name>Product</Name><DataSourceViewID>Dsv</DataSourceViewID>
                <Attributes><Attribute><ID>ProductName</ID><Name>Product</Name><KeyColumns><KeyColumn>
                  <DataType>Integer</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                    xsi:type='ColumnBinding'><TableID>Fact</TableID><ColumnID>product_id</ColumnID></Source>
                </KeyColumn></KeyColumns></Attribute>
                <Attribute><ID>ZAlternativeKey</ID><Name>Alternative Key</Name><KeyColumns><KeyColumn>
                  <DataType>Integer</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                    xsi:type='ColumnBinding'><TableID>Fact</TableID><ColumnID>product_id</ColumnID></Source>
                </KeyColumn></KeyColumns></Attribute></Attributes>
                <Hierarchies><Hierarchy><ID>ProductHierarchy</ID><Name>Product</Name><AllMemberName>All Products</AllMemberName>
                  <Levels><Level><ID>ProductLevel</ID><Name>Product</Name><SourceAttributeID>ProductName</SourceAttributeID>
                  </Level></Levels></Hierarchy></Hierarchies>
                <DimensionPermissions><DimensionPermission><ID>DefaultProductRead</ID>
                  <Name>Default Product Read</Name><RoleID>Readers</RoleID><Read>Allowed</Read>
                  <AttributePermissions><AttributePermission><ID>DefaultProductMembers</ID>
                    <Name>Default Product Members</Name><AttributeID>ProductName</AttributeID>
                    <Read>Allowed</Read><DeniedSet>{[Product].[Product].&amp;[Gadget]}</DeniedSet>
                  </AttributePermission></AttributePermissions>
                </DimensionPermission></DimensionPermissions>
              </Dimension></Dimensions>
              <Cubes><Cube><ID>Sales</ID><Name>Sales</Name><DataSourceViewID>Dsv</DataSourceViewID>
                <Dimensions><Dimension><ID>Product</ID><Name>Product</Name><DimensionID>Product</DimensionID></Dimension></Dimensions>
                <MeasureGroups><MeasureGroup><ID>SalesGroup</ID><Name>Sales</Name>
                  <Measures><Measure><ID>SalesAmount</ID><Name>Sales Amount</Name><AggregateFunction>Sum</AggregateFunction>
                    <DataType>Currency</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                      xsi:type='ColumnBinding'><TableID>Fact</TableID><ColumnID>amount</ColumnID></Source>
                  </Measure></Measures>
                  <Dimensions><Dimension><CubeDimensionID>Product</CubeDimensionID><Attributes><Attribute>
                    <AttributeID>ZAlternativeKey</AttributeID><KeyColumns><KeyColumn><Source
                      xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>
                      <TableID>Fact</TableID><ColumnID>product_id</ColumnID></Source>
                    </KeyColumn></KeyColumns></Attribute></Attributes></Dimension></Dimensions>
                  <Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='TableBinding'>
                    <DataSourceID>Warehouse</DataSourceID><DataSourceViewID>Dsv</DataSourceViewID><TableID>Fact</TableID>
                  </Source>
                </MeasureGroup></MeasureGroups>
                <CubePermissions><CubePermission><ID>ReadSales</ID><Name>Read Sales</Name>
                  <RoleID>Readers</RoleID><Read>Allowed</Read><DimensionPermissions>
                    <DimensionPermission xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                      xsi:type='CubeDimensionPermission'><ID>ReadProduct</ID><Name>Read Product</Name>
                      <CubeDimensionID>Product</CubeDimensionID><Read>Allowed</Read><AttributePermissions>
                        <AttributePermission><ID>ReadProductName</ID><Name>Read Product Name</Name>
                          <AttributeID>ProductName</AttributeID><Read>Allowed</Read>
                          <AllowedSet>{[Product].[Product].&amp;[Widget]}</AllowedSet><VisualTotals>true</VisualTotals>
                        </AttributePermission>
                      </AttributePermissions>
                    </DimensionPermission>
                  </DimensionPermissions>
                </CubePermission></CubePermissions>
              </Cube></Cubes>
              <Roles><Role><ID>Readers</ID><Name>Readers</Name><Members>
                <Member><Name>Subject-A</Name></Member>
              </Members></Role></Roles>
              <DatabasePermissions><DatabasePermission><ID>ManageSales</ID><Name>Manage Sales</Name>
                <RoleID>Readers</RoleID><Administer>true</Administer>
                <ReadDefinition>Allowed</ReadDefinition><Process>true</Process>
              </DatabasePermission></DatabasePermissions>
            </Database></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = new ManagedAsslAggregateTransaction(command,
            Optional.empty(), cipher, () -> new UUID(0, ids.incrementAndGet()), null,
            new AsslSecurityMapper("https://issuer.example/realms/cubitus"));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Aggregate aggregate = transaction.candidate().aggregate().orElseThrow();
        String roundTrip = new org.cubitus.server.xmla.AsslMetadataSerializer().serialize(aggregate.model(),
            new org.cubitus.server.xmla.ManagedDiscoveryRequest(path(AsslObjectType.DATABASE, "Database"),
                org.cubitus.server.xmla.ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
        assertEquals(roundTrip, List.of(true, true, true, true), List.of(
            roundTrip.contains("name=\"id\" type=\"xsd:int\""),
            roundTrip.contains("name=\"amount\" type=\"xsd:decimal\""),
            roundTrip.contains("<AllMemberName>All Products</AllMemberName>"),
            roundTrip.contains("<AttributeID>ZAlternativeKey</AttributeID>")));
        assertEquals("Sales", aggregate.model().database().name());
        assertEquals(1, aggregate.model().sources().size());
        assertEquals(1, aggregate.model().dataSourceViews().size());
        assertEquals(1, aggregate.model().dimensions().size());
        assertEquals(1, aggregate.model().cubes().size());
        assertEquals(1, aggregate.model().cubes().get(0).measureGroups().size());
        assertEquals(1, aggregate.model().cubes().get(0).measureGroups().get(0).measures().size());
        assertEquals(1, aggregate.credentials().size());
        assertSame(encrypted, aggregate.credentials().values().iterator().next().encrypted());
        ManagedRole role = aggregate.roles().get(0);
        assertEquals(0, role.definitionVersion());
        assertEquals(List.of(new ManagedRoleMember("https://issuer.example/realms/cubitus", "Subject-A")),
            role.members());
        ManagedDatabasePermission databasePermission = role.databasePermission().orElseThrow();
        assertEquals(0, databasePermission.definitionVersion());
        assertTrue(databasePermission.administer());
        assertTrue(databasePermission.readDefinition());
        assertTrue(databasePermission.process());
        ManagedCubePermission cubePermission = role.cubePermissions().get(0);
        assertEquals(0, cubePermission.definitionVersion());
        assertEquals(ManagedCubePermission.Read.ALLOWED, cubePermission.read());
        ManagedDimensionPermission databaseDimensionPermission = role.dimensionPermissions().get(0);
        assertEquals(0, databaseDimensionPermission.definitionVersion());
        assertEquals(0, databaseDimensionPermission.attributes().get(0).definitionVersion());
        assertNull(databaseDimensionPermission.dimensionUsageId());
        assertEquals(Optional.of(List.of("[Product].[Product].&[Gadget]")),
            databaseDimensionPermission.attributes().get(0).deniedSet());
        ManagedDimensionPermission dimensionPermission = cubePermission.dimensions().get(0);
        assertEquals(0, dimensionPermission.definitionVersion());
        assertEquals(ManagedCubePermission.Read.ALLOWED, dimensionPermission.read());
        ManagedAttributePermission attributePermission = dimensionPermission.attributes().get(0);
        assertEquals(0, attributePermission.definitionVersion());
        assertEquals(Optional.of(List.of("[Product].[Product].&[Widget]")), attributePermission.allowedSet());
        assertTrue(attributePermission.visualTotals());
        assertFalse(aggregate.toString().contains("secret"));
    }

    @Test public void datasourceMutationPreservesEncryptedCredentialInTheImmutableAggregate() {
        EncryptedCredential encrypted = new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[] {1}, new byte[12], new byte[16]);
        when(cipher.encrypt(any(char[].class), any())).thenReturn(encrypted);
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(), Map.of());
        AsslObjectPath target = database().child(AsslObjectType.DATA_SOURCE, "Warehouse");
        AsslCommand command = create(target, object("DataSource",
            field("ID", "Warehouse"), field("Name", "Warehouse"),
            field("ConnectionString", "JdbcUrl=jdbc:postgresql://warehouse/db;JdbcDriver=org.postgresql.Driver;User ID=reader;Password=secret")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Aggregate replacement = transaction.candidate().aggregate().orElseThrow();
        assertEquals(1, replacement.model().sources().size());
        UUID sourceId = replacement.model().sources().get(0).id();
        assertSame(encrypted, replacement.credentials().get(sourceId).encrypted());
        assertFalse(replacement.toString().contains("secret"));
    }

    @Test public void typedSecurityMutationUsesExactSubjectAndMarksOnlySecurityChange() {
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(), Map.of());
        AsslObjectPath target = database().child(AsslObjectType.ROLE, "Readers");
        AsslCommand command = create(target, object("Role", field("ID", "Readers")));
        var definition = new AsslSecurityMapper.RoleDefinition("Readers", "Readers",
            List.of(new ManagedRoleMember("issuer", "Subject-A")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(new AsslCommandDispatcher.MappedMutation(command,
            AsslCommandDispatcher.Action.CREATED, Optional.of(definition)));

        MutationRequest.Candidate candidate = transaction.candidate();
        ManagedRole role = candidate.aggregate().orElseThrow().roles().get(0);
        assertEquals(List.of(new ManagedRoleMember("issuer", "Subject-A")), role.members());
        assertEquals(Set.of(MetadataChangeKind.SECURITY), candidate.change().kinds());
    }

    @Test public void databasePermissionTargetsItsRoleAndPreservesStandardOperationalFlags() {
        ManagedRole role = emptyRole("Readers");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(role), Map.of());
        AsslObjectPath target = database().child(AsslObjectType.DATABASE_PERMISSION, "ManageSales");
        AsslCommand command = create(target, object("DatabasePermission", field("ID", "ManageSales")));
        var definition = new AsslSecurityMapper.DatabasePermissionDefinition(
            "ManageSales", "Manage Sales", "Readers", true, true, true);
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        assertFalse(transaction.exists(target));
        transaction.mutate(new AsslCommandDispatcher.MappedMutation(command,
            AsslCommandDispatcher.Action.CREATED, Optional.of(definition)));

        MutationRequest.Candidate candidate = transaction.candidate();
        ManagedRole changed = candidate.aggregate().orElseThrow().roles().get(0);
        ManagedDatabasePermission permission = changed.databasePermission().orElseThrow();
        assertTrue(permission.administer());
        assertTrue(permission.readDefinition());
        assertTrue(permission.process());
        assertEquals(role.id(), changed.id());
        assertEquals(Set.of(MetadataChangeKind.SECURITY), candidate.change().kinds());
        assertEquals(List.of(new MetadataReference(permission.id(), "DatabasePermission",
            role.id(), "Role")), candidate.change().references());
    }

    @Test public void cubePermissionResolvesStableCubeUsageDimensionAndAttributeTargets() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        ManagedRole role = emptyRole("Readers");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            new ManagedModel(ModelValidatorTest.model(0, 0, 0, "Sales").database(), List.of(source),
                List.of(view), List.of(dimension), List.of(cube)), List.of(role),
            Map.of(source.id(), credential(source.id())));
        AsslObjectPath target = database().child(AsslObjectType.CUBE, "Sales")
            .child(AsslObjectType.CUBE_PERMISSION, "ReadSales");
        AsslCommand command = create(target, object("CubePermission", field("ID", "ReadSales")));
        var attribute = new AsslSecurityMapper.AttributePermissionDefinition("ProductMembers", "Product members",
            "ProductName", ManagedCubePermission.Read.ALLOWED,
            Optional.of(List.of("[Product].[Product].&[Widget]")), Optional.empty(), true);
        var cubeDimension = new AsslSecurityMapper.DimensionPermissionDefinition("ProductRead", "Product read", "",
            "Product", true, ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        var definition = new AsslSecurityMapper.CubePermissionDefinition("ReadSales", "Read Sales", "Readers",
            ManagedCubePermission.Read.ALLOWED, List.of(cubeDimension));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(new AsslCommandDispatcher.MappedMutation(command,
            AsslCommandDispatcher.Action.CREATED, Optional.of(definition)));

        ManagedCubePermission permission = transaction.candidate().aggregate().orElseThrow().roles().get(0)
            .cubePermissions().get(0);
        assertEquals(cube.id(), permission.cubeId());
        ManagedDimensionPermission resolved = permission.dimensions().get(0);
        assertEquals(dimension.id(), resolved.dimensionId());
        assertEquals(cube.measureGroups().get(0).dimensionUsages().get(0).id(), resolved.dimensionUsageId());
        assertEquals(dimension.attributes().get(0).id(), resolved.attributes().get(0).attributeId());
        assertTrue(resolved.attributes().get(0).visualTotals());
    }

    @Test public void cubePermissionAcceptsOneLogicalUsageSharedByTwoMeasureGroups() {
        ManagedDataSource source = source(); ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view); ManagedCube original = completeCube(source, view, dimension);
        ManagedMeasureGroup first = original.measureGroups().get(0); UUID secondId = new UUID(0, 9870);
        ManagedDimensionUsage firstUsage = first.dimensionUsages().get(0);
        var secondUsage = new ManagedDimensionUsage(new UUID(0, 9871), secondId, firstUsage.dimensionId(),
            firstUsage.asslId(), firstUsage.name(), firstUsage.foreignKey(), firstUsage.attributeId());
        var second = new ManagedMeasureGroup(secondId, first.cubeId(), "Second", "Second", first.dataSourceId(),
            first.dataSourceViewId(), first.factRelationId(), first.grainColumn(), 0, List.of(), List.of(secondUsage));
        var cube = new ManagedCube(original.id(), original.databaseId(), original.asslId(), original.name(),
            original.dataSourceViewId(), original.definitionVersion(), List.of(first, second));
        var current = new MutationRequest.Aggregate(new ManagedModel(ModelValidatorTest.model(0, 0, 0, "Sales").database(),
            List.of(source), List.of(view), List.of(dimension), List.of(cube)), List.of(emptyRole("Readers")),
            Map.of(source.id(), credential(source.id())));
        var target = database().child(AsslObjectType.CUBE, "Sales").child(AsslObjectType.CUBE_PERMISSION, "ReadSales");
        var command = create(target, object("CubePermission", field("ID", "ReadSales")));
        var restriction = new AsslSecurityMapper.DimensionPermissionDefinition("ProductRead", "Product read", "",
            firstUsage.asslId(), true, ManagedCubePermission.Read.ALLOWED, List.of());
        var definition = new AsslSecurityMapper.CubePermissionDefinition("ReadSales", "Read Sales", "Readers",
            ManagedCubePermission.Read.ALLOWED, List.of(restriction));
        var transaction = transaction(command, Optional.of(current));
        try {
            transaction.mutate(new AsslCommandDispatcher.MappedMutation(command,
                AsslCommandDispatcher.Action.CREATED, Optional.of(definition)));
        } catch (RuntimeException failure) { fail("one shared cube dimension was rejected: " + failure); }
        UUID targetId = transaction.candidate().aggregate().orElseThrow().roles().get(0).cubePermissions().get(0)
            .dimensions().get(0).dimensionUsageId();
        assertTrue(Set.of(firstUsage.id(), secondUsage.id()).contains(targetId));
        var created = transaction.candidate().aggregate().orElseThrow();
        var alter = new AsslCommand.Alter(NS, target, false, AsslCommand.ObjectExpansion.ExpandFull,
            object("CubePermission", field("ID", "ReadSales")));
        var alterTransaction = transaction(alter, Optional.of(created));
        alterTransaction.mutate(new AsslCommandDispatcher.MappedMutation(alter,
            AsslCommandDispatcher.Action.ALTERED, Optional.of(definition)));
        assertEquals(targetId, alterTransaction.candidate().aggregate().orElseThrow().roles().get(0)
            .cubePermissions().get(0).dimensions().get(0).dimensionUsageId());
        var surviving = targetId.equals(firstUsage.id()) ? second : first;
        var withoutTarget = new ManagedCube(cube.id(), cube.databaseId(), cube.asslId(), cube.name(), cube.dataSourceViewId(),
            cube.definitionVersion(), List.of(surviving));
        var orphaned = new MutationRequest.Aggregate(new ManagedModel(created.model().database(), created.model().sources(),
            created.model().dataSourceViews(), created.model().dimensions(), List.of(withoutTarget)), created.roles(), created.credentials());
        var noRedirect = transaction(alter, Optional.of(orphaned));
        assertThrows(org.cubitus.server.ddl.AsslParseException.class, () -> noRedirect.mutate(
            new AsslCommandDispatcher.MappedMutation(alter, AsslCommandDispatcher.Action.ALTERED, Optional.of(definition))));
    }

    @Test public void independentlyCreatesAltersAndDeletesDatabaseDimensionPermission() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedRole role = emptyRole("Readers");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            new ManagedModel(ModelValidatorTest.model(0, 0, 0, "Sales").database(), List.of(source),
                List.of(view), List.of(dimension), List.of()), List.of(role),
            Map.of(source.id(), credential(source.id())));
        AsslObjectPath target = database().child(AsslObjectType.DIMENSION, "Product")
            .child(AsslObjectType.DIMENSION_PERMISSION, "ReadProduct");
        var attribute = new AsslSecurityMapper.AttributePermissionDefinition("ProductMembers", "Product members",
            "ProductName", ManagedCubePermission.Read.ALLOWED,
            Optional.of(List.of("[Product].[Product].&[Widget]")), Optional.empty(), true);
        var createDefinition = new AsslSecurityMapper.DimensionPermissionDefinition(
            "ReadProduct", "Read Product", "Readers", "", false,
            ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        AsslCommand create = create(target, object("DimensionPermission", field("ID", "ReadProduct")));
        ManagedAsslAggregateTransaction createTransaction = transaction(create, Optional.of(current));

        assertFalse(createTransaction.exists(target));
        createTransaction.mutate(new AsslCommandDispatcher.MappedMutation(create,
            AsslCommandDispatcher.Action.CREATED, Optional.of(createDefinition)));

        MutationRequest.Aggregate createdAggregate = createTransaction.candidate().aggregate().orElseThrow();
        ManagedDimensionPermission created = createdAggregate.roles().get(0).dimensionPermissions().get(0);
        assertEquals(dimension.id(), created.dimensionId());
        assertNull(created.dimensionUsageId());
        assertEquals(dimension.attributes().get(0).id(), created.attributes().get(0).attributeId());

        var alterDefinition = new AsslSecurityMapper.DimensionPermissionDefinition(
            "ReadProduct", "Renamed Product Read", "Readers", "", false,
            ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        AsslCommand alter = new AsslCommand.Alter(NS, target, false,
            AsslCommand.ObjectExpansion.ExpandFull,
            object("DimensionPermission", field("ID", "ReadProduct")));
        ManagedAsslAggregateTransaction alterTransaction = transaction(alter, Optional.of(createdAggregate));
        alterTransaction.mutate(new AsslCommandDispatcher.MappedMutation(alter,
            AsslCommandDispatcher.Action.ALTERED, Optional.of(alterDefinition)));

        MutationRequest.Aggregate alteredAggregate = alterTransaction.candidate().aggregate().orElseThrow();
        ManagedDimensionPermission altered = alteredAggregate.roles().get(0).dimensionPermissions().get(0);
        assertEquals(created.id(), altered.id());
        assertEquals("Renamed Product Read", altered.name());
        assertEquals(created.definitionVersion() + 1, altered.definitionVersion());

        var wrongAttribute = new AsslSecurityMapper.AttributePermissionDefinition("ProductMembers", "Product members",
            "ProductName", ManagedCubePermission.Read.ALLOWED,
            Optional.of(List.of("[Other].[Product].&[Widget]")), Optional.empty(), true);
        var wrongDefinition = new AsslSecurityMapper.DimensionPermissionDefinition(
            "ReadProduct", "Read Product", "Readers", "", false,
            ManagedCubePermission.Read.ALLOWED, List.of(wrongAttribute));
        var wrongTransaction = transaction(alter, Optional.of(createdAggregate));
        wrongTransaction.mutate(new AsslCommandDispatcher.MappedMutation(alter,
            AsslCommandDispatcher.Action.ALTERED, Optional.of(wrongDefinition)));
        var wrongCandidate = wrongTransaction.candidate().aggregate().orElseThrow();
        assertThrows(org.cubitus.server.ddl.AsslParseException.class,
            () -> new MondrianSecurityCompiler("issuer").apply(wrongCandidate.model(), wrongCandidate.roles()));

        AsslCommand delete = new AsslCommand.Delete(NS, target);
        ManagedAsslAggregateTransaction deleteTransaction = transaction(delete, Optional.of(alteredAggregate));
        assertTrue(deleteTransaction.exists(target));
        deleteTransaction.mutate(new AsslCommandDispatcher.MappedMutation(delete,
            AsslCommandDispatcher.Action.DELETED, Optional.empty()));

        MutationRequest.Aggregate afterDelete = deleteTransaction.candidate().aggregate().orElseThrow();
        assertEquals(DB, afterDelete.model().database().id());
        assertTrue(afterDelete.roles().get(0).dimensionPermissions().isEmpty());
        assertEquals(Set.of(MetadataChangeKind.SECURITY), deleteTransaction.candidate().change().kinds());
    }

    @Test public void standaloneCubeDimensionPermissionIsRejectedRatherThanInventingAManagedTarget() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        ManagedRole role = emptyRole("Readers");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            new ManagedModel(ModelValidatorTest.model(0, 0, 0, "Sales").database(), List.of(source),
                List.of(view), List.of(dimension), List.of(cube)), List.of(role),
            Map.of(source.id(), credential(source.id())));
        AsslObjectPath target = database().child(AsslObjectType.CUBE, "Sales")
            .child(AsslObjectType.CUBE_PERMISSION, "ReadSales")
            .child(AsslObjectType.DIMENSION_PERMISSION, "ProductRead");
        AsslCommand command = create(target, object("DimensionPermission", field("ID", "ProductRead")));
        var definition = new AsslSecurityMapper.DimensionPermissionDefinition("ProductRead", "Product read", "",
            "Product", true, ManagedCubePermission.Read.ALLOWED, List.of());
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> transaction.mutate(
                new AsslCommandDispatcher.MappedMutation(command, AsslCommandDispatcher.Action.CREATED,
                    Optional.of(definition)))).category());
    }

    @Test public void fullDatabaseSubtreeUsesTheConfiguredIssuerForRolesAndOperationalPermissions() {
        AsslCommand command = parse("""
            <Create xmlns='%s'><ObjectDefinition><Database><ID>Database</ID><Name>Sales</Name>
              <Roles><Role><ID>Readers</ID><Name>Readers</Name><Members>
                <Member><Name>Subject-A</Name></Member>
              </Members></Role></Roles>
              <DatabasePermissions><DatabasePermission><ID>ReadDefinition</ID><Name>Read definition</Name>
                <RoleID>Readers</RoleID><ReadDefinition>Allowed</ReadDefinition>
              </DatabasePermission></DatabasePermissions>
            </Database></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = new ManagedAsslAggregateTransaction(command,
            Optional.empty(), cipher, () -> new UUID(0, ids.incrementAndGet()), null,
            new AsslSecurityMapper("https://issuer.example/realms/cubitus"));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        ManagedRole role = transaction.candidate().aggregate().orElseThrow().roles().get(0);
        assertEquals(List.of(new ManagedRoleMember("https://issuer.example/realms/cubitus", "Subject-A")),
            role.members());
        assertTrue(role.databasePermission().orElseThrow().readDefinition());
        assertEquals(Set.of(MetadataChangeKind.STRUCTURAL, MetadataChangeKind.SECURITY),
            transaction.candidate().change().kinds());
    }

    @Test public void expandFullRemovingSecurityMarksTheAuthoritativeReplacementAsSecurityChanged() {
        ManagedRole existing = emptyRole("Readers");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 4, "Sales"), List.of(existing), Map.of());
        AsslCommand command = new AsslCommand.Alter(NS, database(), false,
            AsslCommand.ObjectExpansion.ExpandFull,
            object("Database", field("ID", "Database"), field("Name", "Sales")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.ALTERED);

        MutationRequest.Candidate candidate = transaction.candidate();
        assertTrue(candidate.aggregate().orElseThrow().roles().isEmpty());
        assertTrue(candidate.change().kinds().contains(MetadataChangeKind.SECURITY));
    }

    @Test public void expandFullAdvancesChangedRoleOnlyOnceAndPreservesUnchangedPermissionVersion() {
        ManagedDatabasePermission permission = new ManagedDatabasePermission(new UUID(0, 9791),
            "ManageSales", "Manage Sales", 3, true, true, true);
        ManagedRole existing = new ManagedRole(new UUID(0, 9790), DB, "Readers", "Readers", 4,
            List.of(new ManagedRoleMember("https://issuer.example/realms/cubitus", "Subject-A")),
            Optional.of(permission), List.of(), List.of());
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 4, "Sales"), List.of(existing), Map.of());
        AsslCommand command = parse("""
            <Alter xmlns='%s' ObjectExpansion='ExpandFull'><Object><DatabaseID>Database</DatabaseID></Object>
              <ObjectDefinition><Database><ID>Database</ID><Name>Sales</Name>
                <Roles><Role><ID>Readers</ID><Name>Readers</Name><Members>
                  <Member><Name>Subject-B</Name></Member>
                </Members></Role></Roles>
                <DatabasePermissions><DatabasePermission><ID>ManageSales</ID><Name>Manage Sales</Name>
                  <RoleID>Readers</RoleID><Administer>true</Administer>
                  <ReadDefinition>Allowed</ReadDefinition><Process>true</Process>
                </DatabasePermission></DatabasePermissions>
              </Database></ObjectDefinition></Alter>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = new ManagedAsslAggregateTransaction(command,
            Optional.of(current), cipher, () -> new UUID(0, ids.incrementAndGet()), null,
            new AsslSecurityMapper("https://issuer.example/realms/cubitus"));

        transaction.mutate(command, AsslCommandDispatcher.Action.ALTERED);

        ManagedRole changed = transaction.candidate().aggregate().orElseThrow().roles().get(0);
        assertEquals(5, changed.definitionVersion());
        assertEquals(3, changed.databasePermission().orElseThrow().definitionVersion());
    }

    @Test public void expandFullPreservesAnUnchangedDatasourceDefinitionVersion() {
        ManagedDataSource existing = new ManagedDataSource(source().id(), DB, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/db", "org.postgresql.Driver", Map.of("user", "reader"), 7, true);
        DataSourceCredential credential = credential(existing.id());
        when(cipher.encrypt(any(char[].class), any())).thenReturn(credential.encrypted());
        MutationRequest.Aggregate current = aggregate(List.of(existing), List.of(), List.of(), List.of(),
            Map.of(existing.id(), credential));
        AsslCommand command = parse("""
            <Alter xmlns='%s' ObjectExpansion='ExpandFull'><Object><DatabaseID>Database</DatabaseID></Object>
              <ObjectDefinition><Database><ID>Database</ID><Name>Sales</Name>
                <DataSources><DataSource><ID>Warehouse</ID><Name>Warehouse</Name>
                  <ConnectionString>JdbcUrl=jdbc:postgresql://warehouse/db;JdbcDriver=org.postgresql.Driver;User ID=reader;Password=secret</ConnectionString>
                </DataSource></DataSources>
              </Database></ObjectDefinition></Alter>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.ALTERED);

        assertEquals(7, transaction.candidate().aggregate().orElseThrow().model()
            .sources().get(0).definitionVersion());
    }

    @Test public void mapsDatasourceViewAgainstTheCurrentSourceAndPreservesCredentials() {
        ManagedDataSource source = source();
        DataSourceCredential credential = credential(source.id());
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(), List.of(), List.of(),
            Map.of(source.id(), credential));
        AsslCommand command = parse("""
            <Create xmlns='%s'><ParentObject><DatabaseID>Database</DatabaseID></ParentObject>
            <ObjectDefinition><DataSourceView><ID>Dsv</ID><Name>Warehouse view</Name>
            <DataSourceID>Warehouse</DataSourceID><Schema>
            <xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'
              xmlns:msdata='urn:schemas-microsoft-com:xml-msdata'
              xmlns:msprop='urn:schemas-microsoft-com:xml-msprop'>
              <xs:element name='Dataset' msdata:IsDataSet='true'><xs:complexType>
                <xs:choice minOccurs='0' maxOccurs='unbounded'>
                  <xs:element name='Product' msprop:DbSchemaName='public'
                    msprop:DbTableName='product' msprop:FriendlyName='p'>
                    <xs:complexType><xs:sequence>
                      <xs:element name='id' type='xs:int'/><xs:element name='name' type='xs:string'/>
                    </xs:sequence></xs:complexType>
                  </xs:element>
                </xs:choice>
              </xs:complexType></xs:element>
            </xs:schema></Schema></DataSourceView></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Aggregate replacement = transaction.candidate().aggregate().orElseThrow();
        assertEquals("Dsv", replacement.model().dataSourceViews().get(0).asslId());
        assertEquals(Set.of("id", "name"), replacement.model().dataSourceViews().get(0)
            .relations().get(0).columns());
        assertSame(credential, replacement.credentials().get(source.id()));
        assertEquals(List.of(new MetadataReference(replacement.model().dataSourceViews().get(0).id(),
            "DataSourceView", source.id(), "DataSource")), transaction.candidate().change().references());
    }

    @Test public void dimensionDiscoveryPreservesAuthoredNameColumnType() {
        String xml = serializeDimensionWithNameColumn("<DataType>String</DataType>", "Product", true);
        assertTrue(xml.contains("<KeyColumn><DataType>Integer</DataType>"));
        assertTrue(xml.contains("<NameColumn><DataType>String</DataType>"));
    }

    @Test public void dimensionDiscoveryPreservesOmittedAndAbsentNameColumnType() {
        String withoutType = serializeDimensionWithNameColumn("", "Product", true);
        assertTrue(withoutType.contains("<NameColumn><Source"));
        assertFalse(withoutType.contains("<NameColumn><DataType>"));
        String withoutColumn = serializeDimensionWithNameColumn("", "Product", false);
        assertFalse(withoutColumn.contains("<NameColumn>"));
    }

    @Test public void dimensionNameColumnCannotSilentlySwitchRelations() {
        assertThrows(IllegalArgumentException.class,
            () -> serializeDimensionWithNameColumn("<DataType>String</DataType>", "Fact", true));
    }

    @Test public void dimensionNameColumnRejectsUnsupportedType() {
        var failure = assertThrows(AsslParseException.class,
            () -> serializeDimensionWithNameColumn("<DataType>DefinitelyNotADataType</DataType>", "Product", true));
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE, failure.category());
    }

    @Test public void dimensionNameColumnSupportsManagedTypesAndSurvivesScalarRename() {
        for (String type : List.of("String", "Numeric", "Integer", "Boolean", "Date", "Time", "Timestamp")) {
            String xml = serializeDimensionWithNameColumn("<DataType>" + type + "</DataType>", "Product", true, true);
            assertTrue(type, xml.contains("<NameColumn><DataType>" + type + "</DataType>"));
            assertTrue(xml.contains("<Name>Renamed Product</Name>"));
        }
    }

    private String serializeDimensionWithNameColumn(String type, String relation, boolean present) {
        return serializeDimensionWithNameColumn(type, relation, present, false);
    }

    private String serializeDimensionWithNameColumn(String type, String relation, boolean present, boolean rename) {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        var current = aggregate(List.of(source), List.of(view), List.of(), List.of(),
            Map.of(source.id(), credential(source.id())));
        String name = present ? """
            <NameColumn>%s<Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
             xsi:type='ColumnBinding'><TableID>%s</TableID><ColumnID>%s</ColumnID></Source></NameColumn>
            """.formatted(type, relation, relation.equals("Fact") ? "id" : "name") : "";
        AsslCommand command = parse("""
            <Create xmlns='%s'><ParentObject><DatabaseID>Database</DatabaseID></ParentObject>
              <ObjectDefinition><Dimension><ID>Product</ID><Name>Product</Name><DataSourceViewID>Dsv</DataSourceViewID>
              <Attributes><Attribute><ID>ProductName</ID><Name>Product</Name><KeyColumns><KeyColumn>
                <DataType>Integer</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                  xsi:type='ColumnBinding'><TableID>Product</TableID><ColumnID>id</ColumnID></Source>
              </KeyColumn></KeyColumns>%s</Attribute></Attributes></Dimension></ObjectDefinition></Create>
            """.formatted(NS, name));
        var transaction = transaction(command, Optional.of(current));
        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);
        var result = transaction.candidate().aggregate().orElseThrow();
        if (rename) {
            AsslCommand alter = new AsslCommand.Alter(NS, database().child(AsslObjectType.DIMENSION, "Product"),
                false, AsslCommand.ObjectExpansion.ObjectProperties,
                object("Dimension", field("ID", "Product"), field("Name", "Renamed Product")));
            var renameTransaction = transaction(alter, Optional.of(result));
            renameTransaction.mutate(alter, AsslCommandDispatcher.Action.ALTERED);
            result = renameTransaction.candidate().aggregate().orElseThrow();
        }
        return new org.cubitus.server.xmla.AsslMetadataSerializer().serialize(
            result.model(),
            new org.cubitus.server.xmla.ManagedDiscoveryRequest(database(),
                org.cubitus.server.xmla.ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
    }

    @Test public void deletingDataSourceReferencedByDsvFailsWithDependencyFault() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        var before = aggregate(List.of(source), List.of(view), List.of(), List.of(),
            Map.of(source.id(), credential(source.id())));
        AsslCommand command = new AsslCommand.Delete(NS, database().child(AsslObjectType.DATA_SOURCE, "Warehouse"));
        var transaction = transaction(command, Optional.of(before));
        var failure = assertThrows(AsslParseException.class,
            () -> transaction.mutate(command, AsslCommandDispatcher.Action.DELETED));
        assertEquals(AsslParseException.Category.DEPENDENCY, failure.category());
        assertEquals(List.of(source), before.model().sources());
        assertEquals(List.of(view), before.model().dataSourceViews());
        assertTrue(before.credentials().containsKey(source.id()));
    }

    @Test public void deletingDataSourceReferencedDirectlyByMeasureGroupFailsWithDependencyFault() {
        ManagedDataSource source = source();
        ManagedDataSource other = new ManagedDataSource(new UUID(0, 9800), DB, "Other", "Other",
            "jdbc:postgresql://other/db", "org.postgresql.Driver", Map.of(), 0, false);
        ManagedDataSourceView view = salesView(other);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        var before = aggregate(List.of(source, other), List.of(view), List.of(dimension), List.of(cube),
            Map.of(source.id(), credential(source.id())));
        AsslCommand command = new AsslCommand.Delete(NS, database().child(AsslObjectType.DATA_SOURCE, "Warehouse"));
        var transaction = transaction(command, Optional.of(before));
        var failure = assertThrows(AsslParseException.class,
            () -> transaction.mutate(command, AsslCommandDispatcher.Action.DELETED));
        assertEquals(AsslParseException.Category.DEPENDENCY, failure.category());
    }

    @Test public void deletingUnreferencedDataSourceRemovesItsCredential() {
        ManagedDataSource source = source();
        var before = aggregate(List.of(source), List.of(), List.of(), List.of(),
            Map.of(source.id(), credential(source.id())));
        AsslCommand command = new AsslCommand.Delete(NS, database().child(AsslObjectType.DATA_SOURCE, "Warehouse"));
        var transaction = transaction(command, Optional.of(before));
        transaction.mutate(command, AsslCommandDispatcher.Action.DELETED);
        var after = transaction.candidate().aggregate().orElseThrow();
        assertTrue(after.model().sources().isEmpty());
        assertTrue(after.credentials().isEmpty());
    }

    @Test public void mapsSupportedDimensionAttributesHierarchiesAndLevelsToManagedModel() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = new ManagedDataSourceView(new UUID(0, 9751), DB,
            "Dsv", "Dsv", source.id(), 0,
            List.of(new PhysicalTable(new UUID(0, 9752), source.id(), "Product",
                "public", "product", "p", Set.of("id", "name"))),
            List.of(), List.of(), List.of());
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(), List.of(),
            Map.of(source.id(), credential(source.id())));
        AsslCommand command = parse("""
            <Create xmlns='%s'><ParentObject><DatabaseID>Database</DatabaseID></ParentObject>
            <ObjectDefinition><Dimension><ID>Product</ID><Name>Product</Name><DataSourceViewID>Dsv</DataSourceViewID>
              <Attributes><Attribute><ID>ProductName</ID><Name>Product</Name><KeyColumns><KeyColumn>
                <DataType>Integer</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                  xsi:type='ColumnBinding'><TableID>Product</TableID><ColumnID>id</ColumnID></Source>
              </KeyColumn></KeyColumns><NameColumn><DataType>String</DataType><Source
                xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>
                <TableID>Product</TableID><ColumnID>name</ColumnID></Source></NameColumn></Attribute></Attributes>
              <Hierarchies><Hierarchy><ID>ProductHierarchy</ID><Name>Product</Name><AllMemberName>All Products</AllMemberName>
                <Levels><Level><ID>ProductLevel</ID><Name>Product</Name><SourceAttributeID>ProductName</SourceAttributeID></Level></Levels>
              </Hierarchy></Hierarchies>
            </Dimension></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        ManagedDimension dimension = transaction.candidate().aggregate().orElseThrow().model().dimensions().get(0);
        assertEquals("Product", dimension.asslId());
        assertEquals("id", dimension.keyColumn());
        assertEquals("name", dimension.attributes().get(0).nameColumn());
        assertEquals(dimension.attributes().get(0).id(),
            dimension.hierarchies().get(0).levels().get(0).attributeId());
        assertEquals(List.of(new MetadataReference(dimension.id(), "Dimension",
            view.id(), "DataSourceView")), transaction.candidate().change().references());
    }

    @Test public void mapsPublicCubeMeasureGroupMeasuresAndDimensionUsageWithoutExposingBackingCube() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension product = productDimension(view);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(product), List.of(),
            Map.of(source.id(), credential(source.id())));
        AsslCommand command = parse("""
            <Create xmlns='%s'><ParentObject><DatabaseID>Database</DatabaseID></ParentObject>
            <ObjectDefinition><Cube><ID>Sales</ID><Name>Sales</Name><DataSourceViewID>Dsv</DataSourceViewID>
              <Dimensions><Dimension><ID>Product</ID><Name>Product</Name><DimensionID>Product</DimensionID></Dimension></Dimensions>
              <MeasureGroups><MeasureGroup><ID>SalesGroup</ID><Name>Sales</Name>
                <Measures><Measure><ID>SalesAmount</ID><Name>Sales Amount</Name><AggregateFunction>Sum</AggregateFunction>
                  <DataType>Currency</DataType><FormatString>#,##0.00</FormatString><Source
                    xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>
                    <TableID>Fact</TableID><ColumnID>amount</ColumnID></Source></Measure></Measures>
                <Dimensions><Dimension><CubeDimensionID>Product</CubeDimensionID>
                  <Attributes><Attribute><AttributeID>ProductName</AttributeID><KeyColumns><KeyColumn><Source
                    xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>
                    <TableID>Fact</TableID><ColumnID>product_id</ColumnID></Source>
                  </KeyColumn></KeyColumns></Attribute></Attributes></Dimension></Dimensions>
                <Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='TableBinding'>
                  <DataSourceID>Warehouse</DataSourceID><DataSourceViewID>Dsv</DataSourceViewID><TableID>Fact</TableID>
                </Source>
              </MeasureGroup></MeasureGroups>
            </Cube></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Candidate candidate = transaction.candidate();
        ManagedCube cube = candidate.aggregate().orElseThrow().model().cubes().get(0);
        assertEquals("Sales", cube.asslId());
        assertEquals("Dsv", view.asslId());
        ManagedMeasureGroup group = cube.measureGroups().get(0);
        assertEquals(view.relations().stream().filter(r -> r.asslId().equals("Fact")).findFirst().orElseThrow().id(),
            group.factRelationId());
        assertEquals("id", group.grainColumn());
        assertEquals("sum", group.measures().get(0).aggregator());
        assertEquals("Numeric", group.measures().get(0).dataType());
        assertEquals("amount", group.measures().get(0).column());
        assertEquals(product.id(), group.dimensionUsages().get(0).dimensionId());
        assertEquals("product_id", group.dimensionUsages().get(0).foreignKey());
        assertEquals(Set.of(MetadataChangeKind.SEMANTIC, MetadataChangeKind.BINDING), candidate.change().kinds());
        assertTrue(candidate.change().references().stream().anyMatch(reference ->
            reference.sourceId().equals(cube.id()) && reference.targetId().equals(view.id())));
        assertTrue(candidate.change().references().stream().anyMatch(reference ->
            reference.sourceId().equals(group.id()) && reference.targetId().equals(source.id())));
        assertTrue(candidate.change().references().stream().anyMatch(reference ->
            reference.sourceId().equals(group.dimensionUsages().get(0).id())
                && reference.targetId().equals(product.id())));
    }

    @Test public void incrementalCubeWithoutChildrenIsValidManagedMetadataButNotYetQueryable() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(), List.of(),
            Map.of(source.id(), credential(source.id())));
        AsslObjectPath target = database().child(AsslObjectType.CUBE, "Draft");
        AsslCommand command = create(target, object("Cube", field("ID", "Draft"), field("Name", "Draft"),
            field("DataSourceViewID", "Dsv")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        ManagedCube draft = transaction.candidate().aggregate().orElseThrow().model().cubes().get(0);
        assertEquals("Draft", draft.asslId());
        assertTrue(draft.measureGroups().isEmpty());
        assertEquals(view.id(), draft.dataSourceViewId());
    }

    @Test public void objectPropertiesAlterRenamesCubeAndPreservesItsCompleteChildSubtree() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(dimension),
            List.of(cube), Map.of(source.id(), credential(source.id())));
        AsslCommand command = new AsslCommand.Alter(NS, database().child(AsslObjectType.CUBE, "Sales"),
            false, AsslCommand.ObjectExpansion.ObjectProperties,
            object("Cube", field("ID", "Sales"), field("Name", "Renamed Sales"), field("DataSourceViewID", "Dsv")));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        transaction.mutate(command, AsslCommandDispatcher.Action.ALTERED);

        ManagedCube changed = transaction.candidate().aggregate().orElseThrow().model().cubes().get(0);
        assertEquals(cube.id(), changed.id());
        assertEquals("Renamed Sales", changed.name());
        assertEquals(cube.measureGroups(), changed.measureGroups());
        assertEquals(cube.definitionVersion() + 1, changed.definitionVersion());
    }

    @Test public void cubeDimensionNameRenameKeepsStableIdAndSerializesTheCurrentName() {
        ManagedDataSource source = source(); ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view); ManagedCube cube = completeCube(source, view, dimension);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(dimension),
            List.of(cube), Map.of(source.id(), credential(source.id())));
        String body = cubeCommand("Alter", "AllowCreate='false' ObjectExpansion='ExpandFull'", "Sales")
            .replace("<ID>Product</ID><Name>Product</Name><DimensionID>Product</DimensionID>",
                "<ID>Product</ID><Name>Buyer</Name><DimensionID>Product</DimensionID>");
        AsslCommand command = parse(body);
        var transaction = transaction(command, Optional.of(current));
        transaction.mutate(command, AsslCommandDispatcher.Action.ALTERED);
        var changed = transaction.candidate().aggregate().orElseThrow().model();
        var usage = changed.cubes().get(0).measureGroups().get(0).dimensionUsages().get(0);
        assertEquals(cube.measureGroups().get(0).dimensionUsages().get(0).id(), usage.id());
        assertEquals("Buyer", usage.name());
        String xml = new org.cubitus.server.xmla.AsslMetadataSerializer().serialize(changed,
            new org.cubitus.server.xmla.ManagedDiscoveryRequest(database(),
                org.cubitus.server.xmla.ManagedDiscoveryRequest.Expansion.EXPAND_FULL));
        assertTrue(xml, xml.contains("<ID>Product</ID><Name>Buyer</Name><DimensionID>Product</DimensionID>"));
        assertTrue(xml, xml.contains("<CubeDimensionID>Product</CubeDimensionID>"));
    }
    @Test public void expandFullRetainsStableIdsForChildrenWithTheSameAsslIds() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(dimension),
            List.of(cube), Map.of(source.id(), credential(source.id())));
        AsslCommand create = parse(cubeCommand("Alter", "AllowCreate='false' ObjectExpansion='ExpandFull'", "Sales v2"));
        ManagedAsslAggregateTransaction transaction = transaction(create, Optional.of(current));

        transaction.mutate(create, AsslCommandDispatcher.Action.ALTERED);

        ManagedCube changed = transaction.candidate().aggregate().orElseThrow().model().cubes().get(0);
        assertEquals(cube.id(), changed.id());
        assertEquals(cube.measureGroups().get(0).id(), changed.measureGroups().get(0).id());
        assertEquals(cube.measureGroups().get(0).measures().get(0).id(),
            changed.measureGroups().get(0).measures().get(0).id());
        assertEquals(cube.measureGroups().get(0).dimensionUsages().get(0).id(),
            changed.measureGroups().get(0).dimensionUsages().get(0).id());
        assertEquals("Sales v2", changed.name());
    }

    @Test public void independentlyCreatesMeasureGroupInsideAnExistingDraftCube() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube draft = new ManagedCube(new UUID(0, 9780), DB, "Sales", "Sales", view.id(), 1, List.of());
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(dimension),
            List.of(draft), Map.of(source.id(), credential(source.id())));
        AsslCommand command = parse("""
            <Create xmlns='%s'><ParentObject><DatabaseID>Database</DatabaseID><CubeID>Sales</CubeID></ParentObject>
            <ObjectDefinition><MeasureGroup><ID>SalesGroup</ID><Name>Sales</Name>
              <Measures><Measure><ID>SalesAmount</ID><Name>Sales Amount</Name><AggregateFunction>Sum</AggregateFunction>
                <DataType>Currency</DataType><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'
                  xsi:type='ColumnBinding'><TableID>Fact</TableID><ColumnID>amount</ColumnID></Source></Measure></Measures>
              <Dimensions><Dimension><CubeDimensionID>Product</CubeDimensionID><Attributes><Attribute>
                <AttributeID>ProductName</AttributeID><KeyColumns><KeyColumn><Source
                  xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'>
                  <TableID>Fact</TableID><ColumnID>product_id</ColumnID></Source></KeyColumn></KeyColumns>
                </Attribute></Attributes></Dimension></Dimensions>
              <Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='TableBinding'>
                <DataSourceID>Warehouse</DataSourceID><DataSourceViewID>Dsv</DataSourceViewID><TableID>Fact</TableID>
              </Source></MeasureGroup></ObjectDefinition></Create>
            """.formatted(NS));
        ManagedAsslAggregateTransaction transaction = transaction(command, Optional.of(current));

        assertFalse(transaction.exists(command.target()));
        transaction.mutate(command, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Candidate candidate = transaction.candidate();
        ManagedCube changed = candidate.aggregate().orElseThrow().model().cubes().get(0);
        assertEquals(draft.id(), changed.id());
        assertEquals(1, changed.measureGroups().size());
        assertEquals("SalesGroup", changed.measureGroups().get(0).asslId());
        assertEquals("MeasureGroup", candidate.change().objectType());
    }

    @Test public void independentlyCreatesAndDeletesMeasureWithoutDeletingItsDatabaseOrGroup() {
        ManagedDataSource source = source();
        ManagedDataSourceView view = salesView(source);
        ManagedDimension dimension = productDimension(view);
        ManagedCube cube = completeCube(source, view, dimension);
        MutationRequest.Aggregate current = aggregate(List.of(source), List.of(view), List.of(dimension),
            List.of(cube), Map.of(source.id(), credential(source.id())));
        AsslObjectPath group = database().child(AsslObjectType.CUBE, "Sales")
            .child(AsslObjectType.MEASURE_GROUP, "SalesGroup");
        AsslObjectPath target = group.child(AsslObjectType.MEASURE, "Quantity");
        AsslCommand create = create(target, object("Measure", field("ID", "Quantity"), field("Name", "Quantity"),
            field("AggregateFunction", "Sum"), field("DataType", "Integer"),
            object("Source", field("TableID", "Fact"), field("ColumnID", "amount"))));
        ManagedAsslAggregateTransaction createTransaction = transaction(create, Optional.of(current));

        createTransaction.mutate(create, AsslCommandDispatcher.Action.CREATED);

        MutationRequest.Aggregate withMeasure = createTransaction.candidate().aggregate().orElseThrow();
        ManagedMeasureGroup changedGroup = withMeasure.model().cubes().get(0).measureGroups().get(0);
        assertEquals(2, changedGroup.measures().size());
        assertEquals(cube.measureGroups().get(0).definitionVersion() + 1, changedGroup.definitionVersion());
        assertEquals("Measure", createTransaction.candidate().change().objectType());

        ManagedMeasure created = changedGroup.measures().stream()
            .filter(value -> value.asslId().equals("Quantity")).findFirst().orElseThrow();
        AsslCommand alter = new AsslCommand.Alter(NS, target, false,
            AsslCommand.ObjectExpansion.ObjectProperties,
            object("Measure", field("ID", "Quantity"), field("Name", "Units")));
        ManagedAsslAggregateTransaction alterTransaction = transaction(alter, Optional.of(withMeasure));
        alterTransaction.mutate(alter, AsslCommandDispatcher.Action.ALTERED);

        MutationRequest.Aggregate altered = alterTransaction.candidate().aggregate().orElseThrow();
        ManagedMeasure renamed = altered.model().cubes().get(0).measureGroups().get(0).measures().stream()
            .filter(value -> value.asslId().equals("Quantity")).findFirst().orElseThrow();
        assertEquals(created.id(), renamed.id());
        assertEquals("Units", renamed.name());
        assertEquals(changedGroup.definitionVersion() + 1,
            altered.model().cubes().get(0).measureGroups().get(0).definitionVersion());

        AsslCommand delete = new AsslCommand.Delete(NS, target);
        ManagedAsslAggregateTransaction deleteTransaction = transaction(delete, Optional.of(altered));
        assertTrue(deleteTransaction.exists(target));
        deleteTransaction.mutate(delete, AsslCommandDispatcher.Action.DELETED);

        MutationRequest.Aggregate afterDelete = deleteTransaction.candidate().aggregate().orElseThrow();
        assertEquals(DB, afterDelete.model().database().id());
        assertEquals(List.of("SalesAmount"), afterDelete.model().cubes().get(0).measureGroups().get(0)
            .measures().stream().map(ManagedMeasure::asslId).toList());
    }

    private ManagedAsslAggregateTransaction transaction(AsslCommand command,
        Optional<MutationRequest.Aggregate> current) {
        return new ManagedAsslAggregateTransaction(command, current, cipher,
            () -> new UUID(0, ids.incrementAndGet()));
    }
    private static AsslCommand create(AsslObjectPath target, AsslElement definition) {
        return new AsslCommand.Create(NS, target,
            target.segments().size() == 1 ? Optional.empty() : Optional.of(
                new AsslObjectPath(target.segments().subList(0, target.segments().size() - 1))),
            false, definition);
    }
    private static AsslObjectPath database() { return path(AsslObjectType.DATABASE, "Database"); }
    private static AsslObjectPath path(AsslObjectType type, String id) {
        return new AsslObjectPath(List.of(new AsslObjectPath.Segment(type, id)));
    }
    private static AsslElement object(String name, AsslElement... children) {
        return new AsslElement(new QName(NS, name), Map.of(), "", List.of(children));
    }
    private static AsslElement field(String name, String value) {
        return new AsslElement(new QName(NS, name), Map.of(), value, List.of());
    }
    private static AsslCommand parse(String command) {
        String xml = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>" + command
            + "</Command><Properties><PropertyList/></Properties></Execute>";
        return new AsslCommandParser().parse(xml.getBytes(StandardCharsets.UTF_8));
    }
    private static ManagedDataSource source() {
        return new ManagedDataSource(new UUID(0, 9750), DB, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/db", "org.postgresql.Driver", Map.of("user", "reader"), 0, true);
    }
    private static DataSourceCredential credential(UUID source) {
        return new DataSourceCredential(DB, source, "PASSWORD",
            new EncryptedCredential("AES/GCM/NoPadding", 1, 1, new byte[] {1}, new byte[12], new byte[16]));
    }
    private static ManagedRole emptyRole(String asslId) {
        return new ManagedRole(new UUID(0, 9790), DB, asslId, asslId, 0, List.of(), Optional.empty(),
            List.of(), List.of());
    }
    private static ManagedDataSourceView salesView(ManagedDataSource source) {
        UUID fact = new UUID(0, 9760), product = new UUID(0, 9761);
        return new ManagedDataSourceView(new UUID(0, 9751), DB, "Dsv", "Dsv", source.id(), 0,
            List.of(new PhysicalTable(fact, source.id(), "Fact", "public", "fact_sales", "f",
                    Set.of("id", "product_id", "amount")),
                new PhysicalTable(product, source.id(), "Product", "public", "dim_product", "p",
                    Set.of("id", "name"))),
            List.of(new LogicalPrimaryKey(new UUID(0, 9762), "FactKey", fact, "id"),
                new LogicalPrimaryKey(new UUID(0, 9763), "ProductKey", product, "id")),
            List.of(new InnerRelationship(new UUID(0, 9764), "FactProduct", fact, "product_id", product, "id")),
            List.of());
    }
    private static ManagedDimension productDimension(ManagedDataSourceView view) {
        UUID relation = view.relations().stream().filter(value -> value.asslId().equals("Product"))
            .findFirst().orElseThrow().id();
        UUID dimension = new UUID(0, 9770), attribute = new UUID(0, 9771), hierarchy = new UUID(0, 9772);
        return new ManagedDimension(dimension, DB, "Product", "Product", view.id(), relation, "id", 0,
            List.of(new ManagedDimensionAttribute(attribute, dimension, "ProductName", "Product", relation,
                "id", "name", "Integer")),
            List.of(new ManagedHierarchy(hierarchy, dimension, "ProductHierarchy", "Product", true,
                List.of(new ManagedLevel(new UUID(0, 9773), hierarchy, "ProductLevel", "Product", attribute, 0)))));
    }
    private static ManagedCube completeCube(ManagedDataSource source, ManagedDataSourceView view,
        ManagedDimension dimension) {
        UUID cube = new UUID(0, 9780), group = new UUID(0, 9781);
        UUID fact = view.relations().stream().filter(value -> value.asslId().equals("Fact"))
            .findFirst().orElseThrow().id();
        return new ManagedCube(cube, DB, "Sales", "Sales", view.id(), 4,
            List.of(new ManagedMeasureGroup(group, cube, "SalesGroup", "Sales", source.id(), view.id(),
                fact, "id", 5,
                List.of(new ManagedMeasure(new UUID(0, 9782), group, "SalesAmount", "Sales Amount", fact,
                    "amount", "sum", "Numeric", "#,##0.00")),
                List.of(new ManagedDimensionUsage(new UUID(0, 9783), group, dimension.id(), "Product", "product_id", dimension.attributes().get(0).id())))));
    }
    private static String cubeCommand(String command, String attributes, String name) {
        String target = command.equals("Create")
            ? "<ParentObject><DatabaseID>Database</DatabaseID></ParentObject>"
            : "<Object><DatabaseID>Database</DatabaseID><CubeID>Sales</CubeID></Object>";
        return "<" + command + " xmlns='" + NS + "' " + attributes + ">" + target + "<ObjectDefinition>"
            + "<Cube><ID>Sales</ID><Name>" + name + "</Name><DataSourceViewID>Dsv</DataSourceViewID>"
            + "<Dimensions><Dimension><ID>Product</ID><Name>Product</Name><DimensionID>Product</DimensionID></Dimension></Dimensions>"
            + "<MeasureGroups><MeasureGroup><ID>SalesGroup</ID><Name>Sales</Name><Measures><Measure>"
            + "<ID>SalesAmount</ID><Name>Sales Amount</Name><AggregateFunction>Sum</AggregateFunction><DataType>Currency</DataType>"
            + "<FormatString>#,##0.00</FormatString><Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xsi:type='ColumnBinding'><TableID>Fact</TableID><ColumnID>amount</ColumnID></Source></Measure></Measures>"
            + "<Dimensions><Dimension><CubeDimensionID>Product</CubeDimensionID><Attributes><Attribute>"
            + "<AttributeID>ProductName</AttributeID><KeyColumns><KeyColumn><Source "
            + "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='ColumnBinding'><TableID>Fact</TableID>"
            + "<ColumnID>product_id</ColumnID></Source></KeyColumn></KeyColumns></Attribute></Attributes></Dimension></Dimensions>"
            + "<Source xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:type='TableBinding'>"
            + "<DataSourceID>Warehouse</DataSourceID><DataSourceViewID>Dsv</DataSourceViewID><TableID>Fact</TableID>"
            + "</Source></MeasureGroup></MeasureGroups></Cube></ObjectDefinition></" + command + ">";
    }
    private static MutationRequest.Aggregate aggregate(List<ManagedDataSource> sources,
        List<ManagedDataSourceView> views, List<ManagedDimension> dimensions, List<ManagedCube> cubes,
        Map<UUID, DataSourceCredential> credentials) {
        ManagedModel empty = ModelValidatorTest.model(0, 0, 0, "Sales");
        return new MutationRequest.Aggregate(new ManagedModel(empty.database(), sources, views,
            dimensions, cubes), List.of(), credentials);
    }
}
