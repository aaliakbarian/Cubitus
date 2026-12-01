package org.cubitus.server.metadata.crypto;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;

public class AesGcmCredentialCipherTest {
    private static final UUID DB = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SOURCE = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private final CredentialIdentity identity = new CredentialIdentity(DB, SOURCE, "PASSWORD", 1);
    public static MasterKeyProvider keys(byte value) {
        return new MasterKeyProvider() {
            public int currentVersion() { return 7; }
            public byte[] key(int version) {
                if (version != 7) throw new IllegalArgumentException("Unknown key version");
                byte[] key = new byte[32]; Arrays.fill(key, value); return key;
            }
        };
    }
    @Test public void roundTripUsesFreshNoncesAndConsumesPlaintext() {
        var cipher = new AesGcmCredentialCipher(keys((byte) 3));
        Set<String> nonces = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            char[] secret = "warehouse-sëcret-🔒".toCharArray();
            var encrypted = cipher.encrypt(secret, identity);
            assertArrayEquals(new char[secret.length], secret);
            assertEquals(12, encrypted.nonce().length);
            assertEquals(16, encrypted.tag().length);
            assertTrue(nonces.add(Base64.getEncoder().encodeToString(encrypted.nonce())));
            char[] clear = cipher.decrypt(encrypted, identity);
            assertArrayEquals("warehouse-sëcret-🔒".toCharArray(), clear);
            Arrays.fill(clear, '\0');
            assertFalse(encrypted.toString().contains("warehouse"));
        }
    }
    @Test public void failsClosedOnIdentityMovementTamperWrongKeyAndVersions() {
        var cipher = new AesGcmCredentialCipher(keys((byte) 3));
        var encrypted = cipher.encrypt("secret".toCharArray(), identity);
        for (CredentialIdentity moved : List.of(
            new CredentialIdentity(UUID.randomUUID(), SOURCE, "PASSWORD", 1),
            new CredentialIdentity(DB, UUID.randomUUID(), "PASSWORD", 1),
            new CredentialIdentity(DB, SOURCE, "OTHER", 1),
            new CredentialIdentity(DB, SOURCE, "PASSWORD", 2))) {
            assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(encrypted, moved));
        }
        byte[] changed = encrypted.ciphertext(); changed[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new EncryptedCredential(
            encrypted.algorithm(), 1, 7, changed, encrypted.nonce(), encrypted.tag()), identity));
        byte[] tag = encrypted.tag(); tag[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new EncryptedCredential(
            encrypted.algorithm(), 1, 7, encrypted.ciphertext(), encrypted.nonce(), tag), identity));
        assertThrows(IllegalArgumentException.class, () -> new AesGcmCredentialCipher(keys((byte) 4)).decrypt(encrypted, identity));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new EncryptedCredential(
            encrypted.algorithm(), 1, 8, encrypted.ciphertext(), encrypted.nonce(), encrypted.tag()), identity));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new EncryptedCredential(
            encrypted.algorithm(), 2, 7, encrypted.ciphertext(), encrypted.nonce(), encrypted.tag()), identity));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new EncryptedCredential(
            "AES/CBC/PKCS5Padding", 1, 7, encrypted.ciphertext(), encrypted.nonce(), encrypted.tag()), identity));
    }
    @Test public void encryptedArraysAreDefensiveAndFailureStillClearsInput() {
        var cipher = new AesGcmCredentialCipher(keys((byte) 3));
        var encrypted = cipher.encrypt("secret".toCharArray(), identity);
        byte[] original = encrypted.nonce(); original[0] ^= 1;
        assertArrayEquals("secret".toCharArray(), cipher.decrypt(encrypted, identity));
        char[] input = "erase-me".toCharArray();
        assertThrows(IllegalArgumentException.class, () -> cipher.encrypt(input,
            new CredentialIdentity(DB, SOURCE, "PASSWORD", 2)));
        assertArrayEquals(new char[input.length], input);
    }
}
