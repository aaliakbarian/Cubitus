package org.cubitus.server.metadata.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MetadataMigrationSource {
    private static final String ROOT = "org/cubitus/server/metadata/migrations/";
    private static final Pattern NAME = Pattern.compile("V([0-9]{3})__([A-Za-z0-9_]+)\\.sql");
    private final ClassLoader loader;
    private final List<String> resources;

    /** Explicit classpath manifest works from exploded classes and packaged WARs. */
    public MetadataMigrationSource() {
        this(MetadataMigrationSource.class.getClassLoader(), List.of(ROOT + "V001__metadata_foundation.sql",
            ROOT + "V002__server_administrators.sql", ROOT + "V003__operational_permissions.sql",
            ROOT + "V004__managed_datasources.sql", ROOT + "V005__datasource_views.sql",
            ROOT + "V006__multidimensional_model.sql", ROOT + "V007__managed_security.sql",
            ROOT + "V008__durable_metadata_deletion_audit.sql", ROOT + "V009__discovery_fidelity.sql",
            ROOT + "V010__dimension_usage_identity.sql", ROOT + "V011__security_member_bindings.sql",
            ROOT + "V012__name_column_data_type.sql"));
    }

    public MetadataMigrationSource(ClassLoader loader, List<String> resources) {
        this.loader = java.util.Objects.requireNonNull(loader);
        this.resources = List.copyOf(resources);
    }

    public List<MetadataMigration> load() {
        List<MetadataMigration> migrations = new ArrayList<>();
        for (String resource : resources) {
            Matcher match = NAME.matcher(resource.substring(resource.lastIndexOf('/') + 1));
            if (!match.matches()) throw new IllegalArgumentException("Invalid metadata migration resource name");
            migrations.add(new MetadataMigration(Integer.parseInt(match.group(1)), match.group(2), digest(bytes(resource)), resource));
        }
        migrations.sort(Comparator.comparingInt(MetadataMigration::version));
        for (int index = 0; index < migrations.size(); index++) {
            if (migrations.get(index).version() != index + 1) {
                throw new IllegalArgumentException("Duplicate or gapped metadata migration versions");
            }
        }
        return List.copyOf(migrations);
    }

    String sql(MetadataMigration migration) {
        byte[] bytes = bytes(migration.resourceName());
        if (!digest(bytes).equals(migration.checksum())) throw new IllegalStateException("Metadata migration resource changed");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] bytes(String resource) {
        try (InputStream stream = loader.getResourceAsStream(resource)) {
            if (stream == null) throw new IllegalArgumentException("Missing metadata migration resource");
            return stream.readAllBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read metadata migration resource");
        }
    }

    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is unavailable", e); }
    }
}
