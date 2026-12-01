package org.cubitus.server.metadata.crypto;

import java.util.Objects;

/** An immutable envelope. Unknown algorithms/versions are representable but never decryptable. */
public record EncryptedCredential(String algorithm, int formatVersion, int keyVersion,
    byte[] ciphertext, byte[] nonce, byte[] tag) {
    public EncryptedCredential {
        Objects.requireNonNull(algorithm);
        Objects.requireNonNull(ciphertext);
        Objects.requireNonNull(nonce);
        Objects.requireNonNull(tag);
        if (formatVersion < 1 || keyVersion < 1 || nonce.length != 12 || tag.length != 16
            || ciphertext.length > 65536) throw new IllegalArgumentException("Invalid encrypted credential");
        ciphertext = ciphertext.clone();
        nonce = nonce.clone();
        tag = tag.clone();
    }
    @Override public byte[] ciphertext() { return ciphertext.clone(); }
    @Override public byte[] nonce() { return nonce.clone(); }
    @Override public byte[] tag() { return tag.clone(); }
    @Override public String toString() { return "EncryptedCredential[redacted]"; }
}
