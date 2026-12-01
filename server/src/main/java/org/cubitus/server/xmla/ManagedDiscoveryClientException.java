package org.cubitus.server.xmla;

/** A malformed, unsupported, or nonexistent public metadata target. */
public final class ManagedDiscoveryClientException extends IllegalArgumentException {
    public ManagedDiscoveryClientException() { super("Invalid or unsupported managed discovery request"); }
}
