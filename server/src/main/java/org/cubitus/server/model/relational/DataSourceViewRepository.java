package org.cubitus.server.model.relational;

import java.sql.*;
import java.util.*;

/** Uses the caller's metadata connection and transaction; never opens a warehouse connection. */
public interface DataSourceViewRepository {
    void create(Connection connection, ManagedDataSourceView view) throws SQLException;
    Optional<ManagedDataSourceView> findById(Connection connection, UUID databaseId, UUID id) throws SQLException;
    List<ManagedDataSourceView> list(Connection connection, UUID databaseId) throws SQLException;
    void update(Connection connection, ManagedDataSourceView previous, ManagedDataSourceView next) throws SQLException;
    void delete(Connection connection, UUID databaseId, UUID id) throws SQLException;
}
