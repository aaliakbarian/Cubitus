package org.cubitus.server.model;

import java.sql.*;
import java.util.*;

/** Caller owns the metadata transaction. Source/DSV definitions remain in their existing repositories. */
public interface ManagedModelRepository {
    Optional<ManagedModel> load(Connection connection, UUID databaseId) throws SQLException;
    void replace(Connection connection, ManagedModel model) throws SQLException;
    default void replace(Connection connection, Optional<ManagedModel> previous, ManagedModel model)
        throws SQLException {
        replace(connection, model);
    }
}
