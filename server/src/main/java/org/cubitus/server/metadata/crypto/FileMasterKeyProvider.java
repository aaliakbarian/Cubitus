package org.cubitus.server.metadata.crypto;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Exactly v<positive version>:<canonical Base64 AES-256 key>, optionally followed by one LF.
 * The operator must supply an absolute, regular, non-symlink file with mode 0400.
 * No key bytes are retained between calls.
 */
public final class FileMasterKeyProvider implements MasterKeyProvider {
    private final Path path;
    private final int version;

    public FileMasterKeyProvider(Path path) {
        if (path == null || !path.isAbsolute()) throw invalid();
        this.path = path;
        Key loaded = read();
        try { version = loaded.version; }
        finally { Arrays.fill(loaded.bytes, (byte) 0); }
    }

    public static FileMasterKeyProvider runtime() {
        String configured = System.getProperty("cubitus.metadata.masterKeyFile",
            System.getenv("CUBITUS_METADATA_MASTER_KEY_FILE"));
        try { return new FileMasterKeyProvider(configured == null ? null : Path.of(configured)); }
        catch (RuntimeException failure) { throw invalid(); }
    }

    @Override public int currentVersion() { return version; }

    @Override public byte[] key(int requestedVersion) {
        if (requestedVersion != version) throw invalid();
        Key loaded = read();
        if (loaded.version != requestedVersion) {
            Arrays.fill(loaded.bytes, (byte) 0);
            throw invalid();
        }
        return loaded.bytes;
    }

    private Key read() {
        byte[] file = new byte[80];
        byte[] encoded = null, decoded = null, canonical = null;
        try {
            PosixFileAttributes attributes = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()
                || !attributes.permissions().equals(Set.of(PosixFilePermission.OWNER_READ))
                || attributes.size() < 47 || attributes.size() > 60) throw invalid();
            int length;
            try (SeekableByteChannel channel = Files.newByteChannel(path, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                ByteBuffer buffer = ByteBuffer.wrap(file);
                while (channel.read(buffer) > 0) { }
                length = buffer.position();
                if (channel.size() != length || length == file.length) throw invalid();
            }
            if (length > 0 && file[length - 1] == '\n') length--;
            int colon = 0;
            while (colon < length && file[colon] != ':') colon++;
            if (colon < 2 || colon > 11 || file[0] != 'v' || length - colon - 1 != 44) throw invalid();
            String number = new String(file, 1, colon - 1, StandardCharsets.US_ASCII);
            if (!number.matches("[1-9][0-9]{0,9}")) throw invalid();
            int parsed = Integer.parseInt(number);
            encoded = Arrays.copyOfRange(file, colon + 1, length);
            decoded = Base64.getDecoder().decode(encoded);
            canonical = Base64.getEncoder().encode(decoded);
            if (decoded.length != 32 || !Arrays.equals(encoded, canonical)) throw invalid();
            Key key = new Key(parsed, decoded);
            decoded = null;
            return key;
        } catch (IOException | RuntimeException failure) {
            throw invalid();
        } finally {
            Arrays.fill(file, (byte) 0);
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
            if (decoded != null) Arrays.fill(decoded, (byte) 0);
            if (canonical != null) Arrays.fill(canonical, (byte) 0);
        }
    }

    private record Key(int version, byte[] bytes) {
        @Override public String toString() { return "MasterKey[redacted]"; }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid master key file or version"); }
    @Override public String toString() { return "FileMasterKeyProvider[redacted]"; }
}
