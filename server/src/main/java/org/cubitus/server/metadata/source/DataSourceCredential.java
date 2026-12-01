package org.cubitus.server.metadata.source;

import java.util.Objects;
import java.util.UUID;
import org.cubitus.server.metadata.crypto.EncryptedCredential;

public record DataSourceCredential(UUID databaseId, UUID dataSourceId, String credentialType,
    EncryptedCredential encrypted) {
    public DataSourceCredential {
        Objects.requireNonNull(databaseId);
        Objects.requireNonNull(dataSourceId);
        Objects.requireNonNull(encrypted);
        if (!"PASSWORD".equals(credentialType)) throw new IllegalArgumentException("Unsupported credential type");
    }
    @Override public String toString() { return "DataSourceCredential[redacted]"; }
}
