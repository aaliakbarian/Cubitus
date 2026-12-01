package org.cubitus.server.metadata.source;

import java.util.*;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.AsslElement;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.cubitus.server.metadata.crypto.AesGcmCredentialCipherTest.keys;

public class DataSourceDefinitionMapperTest {
    private static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    private final UUID db = UUID.randomUUID(), id = UUID.randomUUID();
    private AsslElement field(String name, String text) { return new AsslElement(new QName(NS, name), Map.of(), text, List.of()); }
    private AsslElement definition(String name, String connection) {
        return new AsslElement(new QName(NS, "DataSource"), Map.of(), "",
            List.of(field("ID", "Warehouse"), field("Name", name), field("ConnectionString", connection)));
    }
    private String connection() {
        return "JdbcUrl=jdbc:postgresql://offline.invalid/warehouse;JdbcDriver=org.postgresql.Driver;User ID=reader;Password=offline-secret";
    }
    @Test public void mapsAndRenamesOfflineWithStableIdentityAndOnlyEncryptedSecretOutput() {
        var cipher = new AesGcmCredentialCipher(keys((byte) 3));
        var mapper = new DataSourceDefinitionMapper(cipher);
        var first = mapper.map(db, id, definition("First", connection()), 0, true);
        var renamed = mapper.map(db, id, definition("Renamed", connection()), 1, true);
        assertEquals(id, renamed.source().id());
        assertEquals(db, renamed.source().databaseId());
        assertEquals("Warehouse", renamed.source().asslId());
        assertEquals("Renamed", renamed.source().name());
        assertEquals(1, renamed.source().definitionVersion());
        assertEquals("reader", first.source().properties().get("user"));
        assertFalse(first.toString().contains("offline-secret"));
        assertFalse(first.source().toString().contains("offline-secret"));
        assertArrayEquals("offline-secret".toCharArray(), cipher.decrypt(first.credential().encrypted(),
            new CredentialIdentity(db, id, "PASSWORD", 1)));
        mapper.validateCredential(first.source(), first.credential());
        assertThrows(IllegalArgumentException.class, () -> mapper.validateCredential(
            new ManagedDataSource(UUID.randomUUID(), db, "other", "Other",
                "jdbc:postgresql://offline.invalid/warehouse", "org.postgresql.Driver", Map.of(), 0, false),
            first.credential()));
    }
    @Test public void rejectsCredentialBearingPublicMetadataUnknownPropertiesAndMalformedShape() {
        for (String url : List.of("jdbc:postgresql://user:secret@host/db",
            "jdbc:postgresql://host/db?password=secret", "jdbc:postgresql://host/db;PWD=secret",
            "jdbc:postgresql://host/db?pass%77ord=secret", "not-jdbc")) {
            assertThrows(IllegalArgumentException.class, () -> new ManagedDataSource(id, db, "S", "Name",
                url, "org.postgresql.Driver", Map.of(), 0, true));
        }
        for (String key : List.of("password", "PASSWORD", "pwd", "token", "sslpassword", "unknown")) {
            assertThrows(IllegalArgumentException.class, () -> new ManagedDataSource(id, db, "S", "Name",
                "jdbc:postgresql://host/db", "org.postgresql.Driver", Map.of(key, "secret"), 0, true));
        }
        assertThrows(IllegalArgumentException.class, () -> new ManagedDataSource(id, db, "S", "Name",
            "jdbc:postgresql://host/db", "bad driver", Map.of(), 0, true));
        var mapper = new DataSourceDefinitionMapper(new AesGcmCredentialCipher(keys((byte) 3)));
        assertThrows(IllegalArgumentException.class, () -> mapper.map(db, id,
            definition("Name", connection() + ";Password=again"), 0, true));
        assertThrows(IllegalArgumentException.class, () -> mapper.map(db, id,
            definition("Name", connection() + ";TrustStorePassword=hidden"), 0, true));
    }
    @Test public void multipleMetadataSourcesAllowOneExecutableAndRejectCrossSourceBindings() {
        var a = new ManagedDataSource(id, db, "A", "A", "jdbc:postgresql://host/a", "org.postgresql.Driver", Map.of(), 0, true);
        var b = new ManagedDataSource(UUID.randomUUID(), db, "B", "B", "jdbc:postgresql://host/b", "org.postgresql.Driver", Map.of(), 0, false);
        DataSourceDefinitionMapper.validateBindings(db, List.of(a, b), Set.of(id), true);
        DataSourceDefinitionMapper.validateBindings(db, List.of(b), Set.of(), false);
        assertThrows(IllegalArgumentException.class, () -> DataSourceDefinitionMapper.validateBindings(db, List.of(b), Set.of(), true));
        assertThrows(IllegalArgumentException.class, () -> DataSourceDefinitionMapper.validateBindings(db, List.of(a, b), Set.of(b.id()), true));
        var executableB = new ManagedDataSource(b.id(), db, "B", "B", b.jdbcUrl(), b.driverClass(), Map.of(), 0, true);
        assertThrows(IllegalArgumentException.class, () -> DataSourceDefinitionMapper.validateBindings(db, List.of(a, executableB), Set.of(), false));
        assertThrows(IllegalArgumentException.class, () -> DataSourceDefinitionMapper.validateBindings(UUID.randomUUID(), List.of(a), Set.of(id), true));
    }
}
