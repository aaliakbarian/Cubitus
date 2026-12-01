package org.cubitus.server.metadata.crypto;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class FileMasterKeyProviderTest {
    private Path file(String content, String permissions) throws Exception {
        Path path = Files.createTempFile("cubitus-key-", ".secret");
        Files.writeString(path, content);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        return path;
    }
    @Test public void loadsOneVersioned256BitKeyAndReturnsDefensiveCopies() throws Exception {
        byte[] key = new byte[32]; Arrays.fill(key, (byte) 19);
        Path path = file("v7:" + Base64.getEncoder().encodeToString(key) + "\n", "r--------");
        try {
            var provider = new FileMasterKeyProvider(path);
            assertEquals(7, provider.currentVersion());
            assertArrayEquals(key, provider.key(7));
            byte[] changed = provider.key(7); changed[0] = 0;
            assertArrayEquals(key, provider.key(7));
            assertThrows(IllegalArgumentException.class, () -> provider.key(8));
            assertFalse(provider.toString().contains(Base64.getEncoder().encodeToString(key)));
        } finally { Files.delete(path); }
    }
    @Test public void rejectsMissingSymlinkPermissiveWritableMalformedAndMultipleKeys() throws Exception {
        String good = "v1:" + Base64.getEncoder().encodeToString(new byte[32]);
        for (String value : List.of("raw-key", "v0:" + good, good + "\n" + good,
            "v1:" + Base64.getEncoder().encodeToString(new byte[16]), good + " ")) {
            Path path = file(value, "r--------");
            try { assertThrows(IllegalArgumentException.class, () -> new FileMasterKeyProvider(path)); }
            finally { Files.delete(path); }
        }
        for (String mode : List.of("rw-------", "r--r-----", "r-----r--")) {
            Path path = file(good, mode);
            try { assertThrows(IllegalArgumentException.class, () -> new FileMasterKeyProvider(path)); }
            finally { Files.delete(path); }
        }
        Path path = file(good, "r--------");
        Path link = path.resolveSibling(path.getFileName() + ".link");
        try {
            Files.createSymbolicLink(link, path);
            assertThrows(IllegalArgumentException.class, () -> new FileMasterKeyProvider(link));
            Files.delete(path);
            assertThrows(IllegalArgumentException.class, () -> new FileMasterKeyProvider(path));
        } finally { Files.deleteIfExists(link); Files.deleteIfExists(path); }
    }
}
