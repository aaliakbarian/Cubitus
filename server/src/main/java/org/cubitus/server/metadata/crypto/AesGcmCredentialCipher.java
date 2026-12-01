package org.cubitus.server.metadata.crypto;

import java.nio.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** AES-256-GCM with a new 96-bit nonce and a 128-bit tag for every encryption. */
public final class AesGcmCredentialCipher implements CredentialCipher {
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private final MasterKeyProvider keys;
    private final SecureRandom random = new SecureRandom();

    public AesGcmCredentialCipher(MasterKeyProvider keys) { this.keys = Objects.requireNonNull(keys); }

    @Override public EncryptedCredential encrypt(char[] plaintext, CredentialIdentity identity) {
        byte[] key = null, clear = null, result = null;
        ByteBuffer encoded = null;
        try {
            validate(identity);
            if (plaintext == null || plaintext.length > 16384) throw invalid();
            encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(plaintext));
            clear = new byte[encoded.remaining()];
            encoded.get(clear);
            int version = keys.currentVersion();
            key = keys.key(version);
            if (key.length != 32) throw invalid();
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(identity));
            result = cipher.doFinal(clear);
            return new EncryptedCredential(ALGORITHM, 1, version,
                Arrays.copyOf(result, result.length - 16), nonce, Arrays.copyOfRange(result, result.length - 16, result.length));
        } catch (GeneralSecurityException | CharacterCodingException | RuntimeException failure) {
            throw invalid();
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, '\0');
            erase(key); erase(clear); erase(result);
            if (encoded != null && encoded.hasArray()) erase(encoded.array());
        }
    }

    @Override public char[] decrypt(EncryptedCredential encrypted, CredentialIdentity identity) {
        byte[] key = null, sealed = null, clear = null;
        CharBuffer decoded = null;
        try {
            validate(identity);
            if (encrypted == null || !ALGORITHM.equals(encrypted.algorithm())
                || encrypted.formatVersion() != 1 || encrypted.formatVersion() != identity.formatVersion()) throw invalid();
            key = keys.key(encrypted.keyVersion());
            if (key.length != 32) throw invalid();
            byte[] ciphertext = encrypted.ciphertext();
            sealed = Arrays.copyOf(ciphertext, ciphertext.length + 16);
            System.arraycopy(encrypted.tag(), 0, sealed, ciphertext.length, 16);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, encrypted.nonce()));
            cipher.updateAAD(aad(identity));
            clear = cipher.doFinal(sealed);
            decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(clear));
            char[] result = new char[decoded.remaining()];
            decoded.get(result);
            return result;
        } catch (GeneralSecurityException | CharacterCodingException | RuntimeException failure) {
            throw invalid();
        } finally {
            erase(key); erase(sealed); erase(clear);
            if (decoded != null && decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
        }
    }

    private static void validate(CredentialIdentity identity) {
        if (identity == null || identity.formatVersion() != 1 || !"PASSWORD".equals(identity.credentialType())) throw invalid();
    }

    /** Fixed-width UUIDs and length-prefixed type prevent ambiguous identity concatenation. */
    private static byte[] aad(CredentialIdentity identity) {
        byte[] type = identity.credentialType().getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(44 + type.length).putInt(0x43554231)
            .putLong(identity.databaseId().getMostSignificantBits()).putLong(identity.databaseId().getLeastSignificantBits())
            .putLong(identity.dataSourceId().getMostSignificantBits()).putLong(identity.dataSourceId().getLeastSignificantBits())
            .putInt(type.length).put(type).putInt(identity.formatVersion()).array();
    }
    private static void erase(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Credential protection failed"); }
}
