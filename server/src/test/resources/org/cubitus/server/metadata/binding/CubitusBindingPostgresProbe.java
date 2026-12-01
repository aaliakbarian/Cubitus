import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.source.jdbc.JdbcDataSourceRepository;
import org.cubitus.server.model.*;
import org.cubitus.server.model.jdbc.JdbcManagedModelRepository;
import org.cubitus.server.model.relational.jdbc.JdbcDataSourceViewRepository;
import org.cubitus.server.model.security.*;
import org.cubitus.server.model.security.jdbc.JdbcManagedSecurityRepository;

class CubitusBindingPostgresProbe {
    static UUID id(String name) throws Exception {
        var bytes = MessageDigest.getInstance("MD5").digest(name.getBytes(StandardCharsets.UTF_8));
        var b = ByteBuffer.wrap(bytes); return new UUID(b.getLong(), b.getLong());
    }
    static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
    }
    static ManagedRole addedRole(String key, Optional<List<String>> allowed) throws Exception {
        var attribute = new ManagedAttributePermission(id(key + "-a"), key + "-a", key + " attribute", 0,
            id("attribute"), ManagedCubePermission.Read.ALLOWED, allowed, Optional.empty(), false).bind("Customer", "Name");
        var dimension = new ManagedDimensionPermission(id(key + "-d"), key + "-d", key + " dimension", 0,
            id("dimension"), null, ManagedCubePermission.Read.ALLOWED, List.of(attribute));
        return new ManagedRole(id(key), id("db"), key, key, 0, List.of(), Optional.empty(), List.of(), List.of(dimension));
    }
    public static void main(String[] args) throws Exception {
        try (Connection c = DriverManager.getConnection(args[0], "postgres", "")) {
            c.setAutoCommit(false);
            var security = new JdbcManagedSecurityRepository();
            var initial = security.load(c, id("db"));
            var legacy = initial.stream().filter(r -> r.asslId().equals("role")).findFirst().orElseThrow();
            var global = legacy.dimensionPermissions().get(0).attributes().get(0);
            var scoped = legacy.cubePermissions().get(0).dimensions().get(0).attributes().get(0);
            check(global.binding().orElseThrow().dimensionName().equals("Customer")
                && global.allowedSet().orElseThrow().equals(List.of("[Customer].[Name].&[A]]B]")), "JDBC loads original global literal and binding");
            check(scoped.binding().orElseThrow().dimensionName().equals("Buyer")
                && scoped.deniedSet().orElseThrow().equals(List.of("[Buyer].[Name].&[Blocked]")), "JDBC loads original cube denial and binding");
            var empty = addedRole("empty", Optional.of(List.of())); var absent = addedRole("absent", Optional.empty());
            var replacement = new ArrayList<>(initial); replacement.add(empty); replacement.add(absent);
            check(security.replace(c, id("db"), 0, replacement) == 1, "JDBC inserts new bound empty and unbound absent sets");
            c.commit();
            var loaded = security.load(c, id("db"));
            check(loaded.contains(empty) && loaded.contains(absent) && loaded.containsAll(initial), "JDBC preserves empty versus absent and prior literals");
            check(security.replace(c, id("db"), 1, loaded) == 1, "unchanged JDBC roundtrip retains security version");
            c.commit();
            CredentialCipher unused = new CredentialCipher() {
                public EncryptedCredential encrypt(char[] text, CredentialIdentity identity) { throw new AssertionError("unexpected encryption"); }
                public char[] decrypt(EncryptedCredential value, CredentialIdentity identity) { throw new AssertionError("unexpected decryption"); }
            };
            var models = new JdbcManagedModelRepository(new JdbcDataSourceRepository(unused), new JdbcDataSourceViewRepository());
            var old = models.load(c, id("db")).orElseThrow();
            var oldDimension = old.dimensions().get(0); var oldAttribute = oldDimension.attributes().get(0);
            check(oldAttribute.nameColumn().equals("id") && oldAttribute.nameColumnDataType() == null,
                "legacy NameColumn retains unknown authored type");
            var metadataRequest = new org.cubitus.server.xmla.ManagedDiscoveryRequest(
                new org.cubitus.server.ddl.AsslObjectPath(List.of(
                    new org.cubitus.server.ddl.AsslObjectPath.Segment(org.cubitus.server.ddl.AsslObjectType.DATABASE, "db"))),
                org.cubitus.server.xmla.ManagedDiscoveryRequest.Expansion.EXPAND_FULL);
            var serializer = new org.cubitus.server.xmla.AsslMetadataSerializer();
            check(serializer.serialize(old, metadataRequest).contains("<NameColumn><Source"),
                "legacy unknown type omitted from public ASSL");
            var typedAttribute = new ManagedDimensionAttribute(oldAttribute.id(), oldAttribute.dimensionId(),
                oldAttribute.asslId(), oldAttribute.name(), oldAttribute.relationId(), oldAttribute.keyColumn(),
                oldAttribute.nameColumn(), oldAttribute.dataType(), "Integer");
            var typedDimension = new ManagedDimension(oldDimension.id(), oldDimension.databaseId(), oldDimension.asslId(),
                oldDimension.name(), oldDimension.dataSourceViewId(), oldDimension.relationId(), oldDimension.keyColumn(),
                oldDimension.definitionVersion() + 1, List.of(typedAttribute), oldDimension.hierarchies());
            models.replace(c, new ManagedModel(old.database(), old.sources(), old.dataSourceViews(),
                List.of(typedDimension), old.cubes())); c.commit();
            old = models.load(c, id("db")).orElseThrow();
            check("Integer".equals(old.dimensions().get(0).attributes().get(0).nameColumnDataType())
                && serializer.serialize(old, metadataRequest).contains("<NameColumn><DataType>Integer</DataType>"),
                "JDBC roundtrips authored NameColumn type into public ASSL");
            var oldCube = old.cubes().get(0);
            var oldGroup = oldCube.measureGroups().get(0); var oldUsage = oldGroup.dimensionUsages().get(0);
            check(oldUsage.asslId().equals("Buyer") && oldUsage.name().equals("Buyer"), "JDBC loads backfilled usage ID and name");
            var usage = new ManagedDimensionUsage(oldUsage.id(), oldUsage.measureGroupId(), oldUsage.dimensionId(),
                oldUsage.asslId(), "Recipient", oldUsage.foreignKey(), oldUsage.attributeId());
            var group = new ManagedMeasureGroup(oldGroup.id(), oldGroup.cubeId(), oldGroup.asslId(), oldGroup.name(),
                oldGroup.dataSourceId(), oldGroup.dataSourceViewId(), oldGroup.factRelationId(), oldGroup.grainColumn(),
                oldGroup.definitionVersion() + 1, oldGroup.measures(), List.of(usage));
            var cube = new ManagedCube(oldCube.id(), oldCube.databaseId(), oldCube.asslId(), oldCube.name(),
                oldCube.dataSourceViewId(), oldCube.definitionVersion() + 1, List.of(group));
            var changed = new ManagedModel(old.database(), old.sources(), old.dataSourceViews(), old.dimensions(), List.of(cube));
            models.replace(c, changed); c.commit();
            var again = models.load(c, id("db")).orElseThrow().cubes().get(0).measureGroups().get(0).dimensionUsages().get(0);
            check(again.id().equals(oldUsage.id()) && again.asslId().equals("Buyer") && again.name().equals("Recipient"),
                "JDBC roundtrips renamed usage with stable UUID and ASSL ID");
            check(security.load(c, id("db")).equals(loaded), "usage rename does not rewrite security sets or bindings");
            c.rollback();
        }
    }
}
