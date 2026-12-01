package org.cubitus.server.authorization;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

public record BootstrapConfiguration(String username, Path passwordFile) {
    public BootstrapConfiguration {
        if (username == null || username.isBlank()) throw new IllegalArgumentException("Bootstrap username is required");
        Objects.requireNonNull(passwordFile);
    }

    public static BootstrapConfiguration from(Map<String, String> environment) {
        return new BootstrapConfiguration(environment.getOrDefault("CUBITUS_BOOTSTRAP_USERNAME", "cubitus-admin"),
            Path.of(environment.getOrDefault("CUBITUS_BOOTSTRAP_PASSWORD_FILE", "/run/secrets/bootstrap-user-password")));
    }

    /** One nonempty line, with at most one LF/CRLF terminator. Caller must clear the returned value. */
    static char[] readPassword(Path path) {
        char[] buffer = new char[4099];
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            int length = 0;
            int count;
            while (length < buffer.length && (count = reader.read(buffer, length, buffer.length - length)) != -1) {
                length += count;
            }
            if (length == buffer.length) throw new IllegalStateException("Bootstrap secret unavailable");
            if (length > 0 && buffer[length - 1] == '\n') {
                length--;
                if (length > 0 && buffer[length - 1] == '\r') length--;
            }
            if (length == 0 || length > 4096) throw new IllegalStateException("Bootstrap secret unavailable");
            for (int index = 0; index < length; index++) {
                if (buffer[index] == '\r' || buffer[index] == '\n' || buffer[index] == '\0') {
                    throw new IllegalStateException("Bootstrap secret unavailable");
                }
            }
            return Arrays.copyOf(buffer, length);
        } catch (IOException | SecurityException failure) {
            throw new IllegalStateException("Bootstrap secret unavailable");
        } finally {
            Arrays.fill(buffer, '\0');
        }
    }

    @Override public String toString() { return "BootstrapConfiguration[redacted]"; }
}
