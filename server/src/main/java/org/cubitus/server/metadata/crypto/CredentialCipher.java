package org.cubitus.server.metadata.crypto;

import java.util.Objects;
import java.util.UUID;

public interface CredentialCipher {
    /** The caller transfers ownership of plaintext; encrypt clears it on success and failure. */
    EncryptedCredential encrypt(char[] plaintext, CredentialIdentity identity);
    /** The caller owns the returned plaintext and must clear it after use. */
    char[] decrypt(EncryptedCredential encrypted, CredentialIdentity identity);

    record CredentialIdentity(UUID databaseId, UUID dataSourceId, String credentialType, int formatVersion) {
        public CredentialIdentity {
            Objects.requireNonNull(databaseId);
            Objects.requireNonNull(dataSourceId);
            if (credentialType == null || !credentialType.matches("[A-Z_]{1,32}") || formatVersion < 1) {
                throw new IllegalArgumentException("Invalid credential identity");
            }
        }
    }
}
