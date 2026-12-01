package org.cubitus.server.authorization;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class BootstrapConfigurationTest {
    @Test public void acceptsOneOptionalLfOrCrLfWithoutChangingPassword() throws Exception {
        for (String ending : List.of("", "\n", "\r\n")) {
            Path secret = Files.createTempFile("cubitus-password-lines-", ".secret");
            try {
                Files.writeString(secret, " password " + ending);
                char[] password = BootstrapConfiguration.readPassword(secret);
                try { assertArrayEquals(" password ".toCharArray(), password); }
                finally { Arrays.fill(password, '\0'); }
            } finally { Files.deleteIfExists(secret); }
        }
    }

    @Test public void rejectsEmbeddedAndBareLineBreaksAndNulWithoutLeakingThePassword() throws Exception {
        for (String invalid : List.of("", "\n", "\r\n", "secret\r", "secret\nother", "secret\r\nother",
            "secret\rother", "secret\n\n", "secret\r\n\r\n", "secret\0other")) {
            Path secret = Files.createTempFile("cubitus-password-invalid-", ".secret");
            try {
                Files.writeString(secret, invalid);
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> BootstrapConfiguration.readPassword(secret));
                if (!invalid.isEmpty()) assertFalse(failure.toString().contains(invalid));
                assertFalse(failure.toString().contains(secret.toString()));
            } finally { Files.deleteIfExists(secret); }
        }
    }

    @Test public void acceptsMaximumPasswordBeforeOptionalTerminatorAndRejectsLongerValues() throws Exception {
        Path secret = Files.createTempFile("cubitus-password-limit-", ".secret");
        try {
            for (String ending : List.of("", "\n", "\r\n")) {
                Files.writeString(secret, "x".repeat(4096) + ending);
                char[] password = BootstrapConfiguration.readPassword(secret);
                try { assertEquals(4096, password.length); }
                finally { Arrays.fill(password, '\0'); }
            }
            Files.writeString(secret, "x".repeat(4097));
            assertThrows(IllegalStateException.class, () -> BootstrapConfiguration.readPassword(secret));
        } finally { Files.deleteIfExists(secret); }
    }
}
