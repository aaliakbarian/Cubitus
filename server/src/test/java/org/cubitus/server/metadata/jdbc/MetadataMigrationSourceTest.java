package org.cubitus.server.metadata.jdbc;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetadataMigrationSourceTest {
    private static final String ROOT = "org/cubitus/server/metadata/migrations/";
    @Test public void discoversOrderedImmutableMigrationsWithExactByteChecksum() {
        List<MetadataMigration> migrations = new MetadataMigrationSource(getClass().getClassLoader(),
            List.of(ROOT + "V002__second.sql", ROOT + "V001__first.sql")).load();
        assertEquals(1, migrations.get(0).version());
        assertEquals("first", migrations.get(0).description());
        assertEquals("b4e0497804e46e0a0b0b8c31975b062152d551bac49c3c2e80932567b4085dcd", migrations.get(0).checksum());
        assertEquals(2, migrations.get(1).version());
        assertThrows(UnsupportedOperationException.class, () -> migrations.clear());
    }
    @Test public void rejectsDuplicateGappedMalformedAndMissingResources() {
        for (List<String> resources : List.of(List.of(ROOT + "V001__first.sql", ROOT + "V001__first.sql"),
            List.of(ROOT + "V002__second.sql"), List.of(ROOT + "bad.sql"), List.of(ROOT + "V001__missing.sql"))) {
            assertThrows(IllegalArgumentException.class, () -> new MetadataMigrationSource(getClass().getClassLoader(), resources).load());
        }
    }
    @Test public void defaultSourceLoadsFoundation() {
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), new MetadataMigrationSource().load().stream().map(MetadataMigration::version).toList());
    }
    @Test public void databaseDeleteAuditSurvivesRemovalOfTheLiveDatabaseRow() throws Exception {
        try (var stream = getClass().getClassLoader().getResourceAsStream(
                ROOT + "V008__durable_metadata_deletion_audit.sql")) {
            assertNotNull(stream);
            String sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sql.contains("DROP CONSTRAINT"));
            assertTrue(sql.contains("cubitus_metadata_change_database_id_fkey"));
            assertFalse(sql.matches("(?s).*ADD\\s+CONSTRAINT.*cubitus_metadata_change.*"
                + "FOREIGN\\s+KEY.*database_id.*"));
        }
    }
    @Test public void discoveryFidelityUpgradePreservesEveryValidLegacyDimensionUsage() throws Exception {
        try (var stream = getClass().getClassLoader().getResourceAsStream(
                ROOT + "V009__discovery_fidelity.sql")) {
            assertNotNull(stream);
            String sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(sql.contains("ORDER BY CASE WHEN a.relation_id = d.relation_id"
                + " AND a.key_column = d.key_column THEN 0 ELSE 1 END"));
            assertFalse("a valid legacy dimension may have no key-matching attribute",
                sql.contains("AND a.relation_id = d.relation_id AND a.key_column = d.key_column\n"));
        }
    }
    @Test public void multidimensionalMutableUniquenessAllowsTransactionWideReplacement() throws Exception {
        // In-place retained-ID updates may temporarily collide; only the complete candidate must be unique.
        Set<String> expected = Set.of("cubitus_cube:name", "cubitus_dimension:name", "cubitus_measure_group:name",
            "cubitus_measure:name", "cubitus_dimension_attribute:name", "cubitus_hierarchy:name",
            "cubitus_level:name", "cubitus_level:ordinal", "cubitus_dimension_usage:name");
        Set<String> found = new HashSet<>();
        var tables = Pattern.compile("CREATE TABLE (\\w+) \\((.*?)\\n\\);", Pattern.DOTALL).matcher(multidimensionalSql());
        while (tables.find()) {
            var constraints = uniqueConstraints(tables.group(2));
            while (constraints.find()) {
                String[] columns = constraints.group(1).strip().split("\\s*,\\s*");
                String field = columns[columns.length - 1];
                if (!Set.of("name", "ordinal").contains(field)) continue;
                String key = tables.group(1) + ":" + field;
                assertNotNull(key + " must defer transient replacement collisions until transaction validation", constraints.group(2));
                assertTrue("unexpected mutable uniqueness: " + key, expected.contains(key));
                assertTrue("duplicate mutable uniqueness: " + key, found.add(key));
            }
        }
        assertEquals(expected, found);
    }
    @Test public void multidimensionalImmutableIdentityUniquenessRemainsImmediate() throws Exception {
        int identities = 0;
        var constraints = uniqueConstraints(multidimensionalSql());
        while (constraints.find()) {
            String[] columns = constraints.group(1).strip().split("\\s*,\\s*");
            if (Set.of("name", "ordinal").contains(columns[columns.length - 1])) continue;
            assertNull("identity/FK target uniqueness must remain immediate: " + constraints.group(1), constraints.group(2));
            identities++;
        }
        assertTrue("identity constraints must be present", identities > 0);
    }
    private java.util.regex.Matcher uniqueConstraints(String sql) {
        return Pattern.compile("UNIQUE\\s*\\(([^)]+)\\)\\s*(DEFERRABLE\\s+INITIALLY\\s+DEFERRED)?", Pattern.CASE_INSENSITIVE).matcher(sql);
    }
    private String multidimensionalSql() throws Exception {
        try (var stream = getClass().getClassLoader().getResourceAsStream(ROOT + "V006__multidimensional_model.sql")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
