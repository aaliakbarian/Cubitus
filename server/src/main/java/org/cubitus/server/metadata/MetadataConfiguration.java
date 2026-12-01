package org.cubitus.server.metadata;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;

/** Configuration stores secret references only; loading does not contact PostgreSQL. */
public record MetadataConfiguration(MetadataMode mode, String jdbcUrl, String jdbcUser, Path passwordFile) {
    public MetadataConfiguration {
        Objects.requireNonNull(mode, "Metadata mode is required");
        if (mode == MetadataMode.MANAGED) {
            jdbcUrl = required(jdbcUrl);
            jdbcUser = required(jdbcUser);
            if (!jdbcUrl.matches("jdbc:postgresql://[A-Za-z0-9.\\-\\[\\]:,]+/[A-Za-z0-9_\\-]+")
                || passwordFile == null || !passwordFile.isAbsolute()) {
                throw new IllegalArgumentException("Invalid managed metadata configuration");
            }
        }
    }

    public static MetadataConfiguration runtime() {
        return load(System::getProperty, System::getenv);
    }

    static MetadataConfiguration load(Function<String, String> properties, Function<String, String> environment) {
        String configuredMode = value(properties, environment, "mode", "MODE");
        MetadataMode mode;
        try {
            mode = configuredMode == null ? MetadataMode.EXTERNAL
                : MetadataMode.valueOf(required(configuredMode).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid metadata mode");
        }
        if (mode == MetadataMode.EXTERNAL) return new MetadataConfiguration(mode, null, null, null);
        try {
            return new MetadataConfiguration(mode, value(properties, environment, "jdbcUrl", "JDBC_URL"),
                value(properties, environment, "jdbcUser", "JDBC_USER"),
                Path.of(required(value(properties, environment, "passwordFile", "PASSWORD_FILE"))));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid managed metadata configuration");
        }
    }

    private static String value(Function<String, String> properties, Function<String, String> environment,
        String property, String variable) {
        String value = properties.apply("cubitus.metadata." + property);
        return value != null ? value : environment.apply("CUBITUS_METADATA_" + variable);
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing metadata configuration");
        return value.trim();
    }

    @Override public String toString() { return "MetadataConfiguration[mode=" + mode + "]"; }
}
