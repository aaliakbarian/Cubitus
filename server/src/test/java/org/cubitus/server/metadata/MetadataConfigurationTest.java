package org.cubitus.server.metadata;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetadataConfigurationTest {
    @Test public void propertyValuesOverrideEnvironment() {
        Map<String, String> properties = Map.of("cubitus.metadata.mode", "managed",
            "cubitus.metadata.jdbcUrl", "jdbc:postgresql://metadata/cubitus",
            "cubitus.metadata.jdbcUser", "cubitus", "cubitus.metadata.passwordFile", "/run/secrets/metadata");
        MetadataConfiguration config = MetadataConfiguration.load(properties::get, key -> "invalid");
        assertEquals(MetadataMode.MANAGED, config.mode());
        assertEquals("jdbc:postgresql://metadata/cubitus", config.jdbcUrl());
        assertEquals("cubitus", config.jdbcUser());
        assertEquals(Path.of("/run/secrets/metadata"), config.passwordFile());
    }

    @Test public void externalModeNeedsNoJdbcConfigurationAndIsDefaultOutsideCompose() {
        assertEquals(MetadataMode.EXTERNAL, MetadataConfiguration.load(key -> null, key -> null).mode());
        assertEquals(MetadataMode.EXTERNAL, MetadataConfiguration.load(key -> null,
            Map.of("CUBITUS_METADATA_MODE", "external")::get).mode());
    }

    @Test public void rejectsInvalidModeMissingManagedValuesAndCredentialUrls() {
        for (Map<String, String> env : java.util.List.of(Map.of("CUBITUS_METADATA_MODE", "unknown"),
            Map.of("CUBITUS_METADATA_MODE", "managed"),
            Map.of("CUBITUS_METADATA_MODE", "managed", "CUBITUS_METADATA_JDBC_URL",
                "jdbc:postgresql://metadata/db?password=sensitive", "CUBITUS_METADATA_JDBC_USER", "user",
                "CUBITUS_METADATA_PASSWORD_FILE", "/secret"))) {
            assertThrows(IllegalArgumentException.class, () -> MetadataConfiguration.load(key -> null, env::get));
        }
    }

    @Test public void blankPropertyDoesNotFallBackAndDiagnosticsContainNoConfigurationValues() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> MetadataConfiguration.load(Map.of("cubitus.metadata.mode", " ")::get, key -> "sensitive"));
        assertFalse(failure.toString().contains("sensitive"));
        MetadataConfiguration config = new MetadataConfiguration(MetadataMode.MANAGED,
            "jdbc:postgresql://sensitive-host/db", "sensitive-user", Path.of("/sensitive-file"));
        assertFalse(config.toString().contains("sensitive"));
    }

    @Test public void databaseStartsAtZeroAndRejectsNegativeVersions() {
        ManagedDatabase database = ManagedDatabase.create(UUID.randomUUID(), "stable-assl", "Mutable Name");
        assertEquals(0, database.modelVersion());
        assertEquals(0, database.securityVersion());
        assertEquals(0, database.definitionVersion());
        assertFalse(database.queryable());
        assertNull(database.currentGenerationId());
        assertThrows(IllegalArgumentException.class, () -> new ManagedDatabase(database.id(), database.asslId(),
            database.name(), -1, 0, 0, false, null));
    }

    @Test public void changeFactsAreImmutableAndNeverContainCredentials() {
        UUID id = UUID.randomUUID();
        var kinds = new java.util.HashSet<>(java.util.Set.of(MetadataChangeKind.SEMANTIC));
        var references = new java.util.ArrayList<>(java.util.List.of(new MetadataReference(id, "Cube", UUID.randomUUID(), "Dimension")));
        MetadataChange change = new MetadataChange(UUID.randomUUID(), id, 0, 1, 0, 0, id, "Database",
            0, 1, kinds, references, "https://issuer.example", "subject", UUID.randomUUID(), java.time.Instant.EPOCH);
        kinds.clear();
        references.clear();
        assertEquals(1, change.kinds().size());
        assertEquals(1, change.references().size());
        assertThrows(UnsupportedOperationException.class, () -> change.references().clear());
        for (java.lang.reflect.RecordComponent component : MetadataChange.class.getRecordComponents()) {
            assertFalse(component.getName().toLowerCase().matches(".*(password|credential|token|secret).*"));
        }
    }
}
