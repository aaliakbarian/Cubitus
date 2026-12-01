package org.cubitus.server.model.security;

import java.sql.*;
import java.util.*;

/** Caller-owned metadata transactions. Publication and Database model versions belong to Task 9. */
public interface ManagedSecurityRepository {
    List<ManagedRole> load(Connection connection, UUID databaseId) throws SQLException;
    /** Locks the Database and advances security_version exactly once if the aggregate changed; returns that version. */
    long replace(Connection connection, UUID databaseId, long expectedSecurityVersion, List<ManagedRole> roles) throws SQLException;
}
