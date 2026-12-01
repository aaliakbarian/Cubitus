package org.cubitus.server.metadata.jdbc;

import java.sql.Connection;
import java.util.*;
import org.cubitus.server.metadata.*;
import org.cubitus.server.metadata.crypto.EncryptedCredential;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.model.*;
import org.cubitus.server.model.relational.*;
import org.cubitus.server.model.security.*;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class JdbcMetadataMutationRepositoryTest {
    private static final UUID DB = new UUID(0, 9571), SOURCE = new UUID(0, 9572), GENERATION = new UUID(0, 9573);
    private final Connection connection = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
    private final JdbcManagedDatabaseRepository databases = mock(JdbcManagedDatabaseRepository.class);
    private final DataSourceRepository sources = mock(
        DataSourceRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final DataSourceViewRepository views = mock(
        DataSourceViewRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ManagedModelRepository models = mock(
        ManagedModelRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final ManagedSecurityRepository security = mock(
        ManagedSecurityRepository.class, withSettings().mockMaker(MockMakers.PROXY));
    private final JdbcMetadataMutationRepository repository =
        new JdbcMetadataMutationRepository(databases, sources, views, models, security);

    @Test public void lockCurrentLoadsModelRolesAndEncryptedCredentialsAsOneAggregate() throws Exception {
        ManagedModel model = model(4, 2, "Sales", source(0));
        DataSourceCredential credential = credential();
        when(models.load(connection, DB)).thenReturn(Optional.of(model));
        when(security.load(connection, DB)).thenReturn(List.of());
        when(sources.findCredential(connection, DB, SOURCE)).thenReturn(Optional.of(credential));
        when(databases.lockById(connection, DB)).thenReturn(Optional.of(model.database()));

        MutationRequest.Aggregate aggregate = repository.lockCurrent(connection, DB).orElseThrow();

        assertSame(model, aggregate.model());
        assertEquals(Map.of(SOURCE, credential), aggregate.credentials());
        verify(databases).lockById(connection, DB);
        verify(connection, never()).commit(); verify(connection, never()).rollback();
    }

    @Test public void persistenceUsesCallerTransactionAdvancesTask8SecurityOnceAndPublishesDatabasePointerLast() throws Exception {
        ManagedModel previousModel = model(4, 2, "Sales", source(0));
        DataSourceCredential credential = credential();
        MutationRequest.Aggregate previous = new MutationRequest.Aggregate(previousModel, List.of(),
            Map.of(SOURCE, credential));
        ManagedDataSource changed = source(1);
        ManagedModel candidateModel = model(5, 2, "Renamed", changed);
        MutationRequest.Aggregate candidate = new MutationRequest.Aggregate(candidateModel, List.of(),
            Map.of(SOURCE, credential));
        ModelValidator.ValidationResult validation = new ModelValidator.ValidationResult(candidateModel, false, Optional.empty());
        when(security.replace(connection, DB, 2, List.of())).thenReturn(3L);
        when(databases.findById(connection, DB)).thenReturn(Optional.of(previousModel.database()),
            Optional.of(new ManagedDatabase(DB, "Database", "Sales", 4, 1, 3, false, null)));

        MutationRequest.Aggregate persisted = repository.persist(connection, Optional.of(previous), candidate,
            5, true, GENERATION, validation);

        verify(sources).update(connection, previousModel.sources().get(0), changed, credential);
        verify(models).replace(connection, Optional.of(previousModel), candidateModel);
        verify(security).replace(connection, DB, 2, List.of());
        verify(databases).updateVersions(eq(connection), argThat(db -> db.securityVersion() == 3),
            argThat(db -> db.modelVersion() == 5 && db.securityVersion() == 3 && !db.queryable()));
        assertEquals(3, persisted.model().database().securityVersion());
        verify(connection, never()).commit(); verify(connection, never()).rollback();
    }

    @Test public void removalClearsModelReferencesBeforeDsvThenDatasourceParents() throws Exception {
        ManagedDataSource source = source(0);
        ManagedDataSourceView view = new ManagedDataSourceView(new UUID(0, 9574), DB,
            "SalesDsv", "Sales DSV", SOURCE, 0, List.of(), List.of(), List.of(), List.of());
        ManagedModel previousModel = new ManagedModel(
            model(4, 2, "Sales", source).database(), List.of(source), List.of(view), List.of(), List.of());
        MutationRequest.Aggregate previous = new MutationRequest.Aggregate(previousModel, List.of(),
            Map.of(SOURCE, credential()));
        ManagedDatabase requested = new ManagedDatabase(DB, "Database", "Sales", 5, 1, 2, false, null);
        ManagedModel candidateModel = new ManagedModel(requested, List.of(), List.of(), List.of(), List.of());
        MutationRequest.Aggregate candidate = new MutationRequest.Aggregate(candidateModel, List.of());
        ModelValidator.ValidationResult validation = new ModelValidator.ValidationResult(
            candidateModel, false, Optional.empty());
        when(databases.findById(connection, DB)).thenReturn(Optional.of(previousModel.database()));

        repository.persist(connection, Optional.of(previous), candidate, 5, false, GENERATION, validation);

        InOrder deletionOrder = inOrder(models, views, sources);
        deletionOrder.verify(models).replace(connection, Optional.of(previousModel), candidateModel);
        deletionOrder.verify(views).delete(connection, DB, view.id());
        deletionOrder.verify(sources).delete(connection, DB, SOURCE);
    }

    private static ManagedModel model(long modelVersion, long securityVersion, String name, ManagedDataSource source) {
        ManagedDatabase database = new ManagedDatabase(DB, "Database", name, modelVersion, 1,
            securityVersion, false, null);
        return new ManagedModel(database, List.of(source), List.of(), List.of(), List.of());
    }
    private static ManagedDataSource source(long version) {
        return new ManagedDataSource(SOURCE, DB, "Warehouse", "Warehouse", "jdbc:postgresql://warehouse/sales",
            "org.postgresql.Driver", Map.of("user", "cubitus"), version, true);
    }
    private static DataSourceCredential credential() {
        return new DataSourceCredential(DB, SOURCE, "PASSWORD", new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[] {1}, new byte[12], new byte[16]));
    }
}
