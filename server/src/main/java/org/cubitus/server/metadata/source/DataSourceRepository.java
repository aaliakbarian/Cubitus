package org.cubitus.server.metadata.source;

import java.sql.*;
import java.util.*;

/** All operations participate in the caller's metadata transaction. */
public interface DataSourceRepository {
    void create(Connection connection, ManagedDataSource source, DataSourceCredential credential) throws SQLException;
    Optional<ManagedDataSource> findById(Connection connection, UUID databaseId, UUID id) throws SQLException;
    List<ManagedDataSource> list(Connection connection, UUID databaseId) throws SQLException;
    Optional<DataSourceCredential> findCredential(Connection connection, UUID databaseId, UUID id) throws SQLException;
    void update(Connection connection, ManagedDataSource previous, ManagedDataSource next,
        DataSourceCredential credential) throws SQLException;
    void delete(Connection connection, UUID databaseId, UUID id) throws SQLException;
}
