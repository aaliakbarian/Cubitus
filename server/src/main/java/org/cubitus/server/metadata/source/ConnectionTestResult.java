package org.cubitus.server.metadata.source;

/** Results never carry a JDBC exception, URL, user, or password. */
public record ConnectionTestResult(boolean success) {
    @Override public String toString() { return success ? "ConnectionTestResult[success]" : "ConnectionTestResult[failed]"; }
}
