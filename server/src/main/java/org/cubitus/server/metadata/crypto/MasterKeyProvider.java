package org.cubitus.server.metadata.crypto;

/** Each key() call transfers a fresh 32-byte buffer to the caller, who must erase it. */
public interface MasterKeyProvider {
    int currentVersion();
    byte[] key(int version);
}
