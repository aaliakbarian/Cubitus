package org.cubitus.server.metadata;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.namespace.QName;
import org.cubitus.server.authorization.OperationalAuthorizationService;
import org.cubitus.server.ddl.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.source.*;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class ManagedAsslMutationPreparerTest {
    private static final String NS = AsslCommandParser.ENGINE_NAMESPACE;
    private static final SecurityContext ACTOR = new SecurityContext("issuer", "administrator");
    private static final UUID DB = ModelValidatorTest.DB;
    private final CredentialCipher cipher = mock(CredentialCipher.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final AtomicLong ids = new AtomicLong(9900);

    @Test public void nestedCreateUsesDatabaseAlterSemanticsAndPersistsInsideExistingAggregate() {
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            ModelValidatorTest.model(7, 2, 3, "Sales"), List.of(), Map.of());
        EncryptedCredential encrypted = new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
            new byte[] {1}, new byte[12], new byte[16]);
        when(cipher.encrypt(any(char[].class), any())).thenReturn(encrypted);
        AsslObjectPath target = database().child(AsslObjectType.DATA_SOURCE, "Warehouse");
        AsslCommand command = new AsslCommand.Create(NS, target, Optional.of(database()), false,
            object("DataSource", field("ID", "Warehouse"), field("Name", "Warehouse"),
                field("ConnectionString", "JdbcUrl=jdbc:postgresql://warehouse/db;JdbcDriver=org.postgresql.Driver;User ID=reader;Password=secret")));
        AtomicReference<MutationRequest> request = new AtomicReference<>();
        AtomicReference<MutationRequest.Candidate> candidate = new AtomicReference<>();

        AsslCommandDispatcher.AsslExecutionResult result = dispatcher(current, request, candidate).execute(command, ACTOR);

        assertEquals(AsslCommandDispatcher.Action.CREATED, result.action());
        assertEquals(MutationRequest.Semantics.ALTER, request.get().semantics());
        assertEquals(DB, request.get().databaseId());
        assertEquals(7, request.get().expectedModelVersion());
        assertEquals(3, request.get().expectedSecurityVersion());
        MutationRequest.Aggregate changed = candidate.get().aggregate().orElseThrow();
        assertEquals(DB, changed.model().database().id());
        assertEquals(1, changed.model().sources().size());
        assertSame(encrypted, changed.credentials().values().iterator().next().encrypted());
    }

    @Test public void nestedDeleteUsesDatabaseAlterSemanticsAndRetainsTheDatabaseAggregate() {
        ManagedDataSource source = new ManagedDataSource(new UUID(0, 9910), DB, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/db", "org.postgresql.Driver", Map.of("user", "reader"), 2, true);
        DataSourceCredential credential = new DataSourceCredential(DB, source.id(), "PASSWORD",
            new EncryptedCredential("AES/GCM/NoPadding", 1, 1, new byte[] {1}, new byte[12], new byte[16]));
        var base = ModelValidatorTest.model(7, 2, 3, "Sales");
        MutationRequest.Aggregate current = new MutationRequest.Aggregate(
            new org.cubitus.server.model.ManagedModel(base.database(), List.of(source), List.of(), List.of(), List.of()),
            List.of(), Map.of(source.id(), credential));
        AsslCommand command = new AsslCommand.Delete(NS,
            database().child(AsslObjectType.DATA_SOURCE, "Warehouse"));
        AtomicReference<MutationRequest> request = new AtomicReference<>();
        AtomicReference<MutationRequest.Candidate> candidate = new AtomicReference<>();

        AsslCommandDispatcher.AsslExecutionResult result = dispatcher(current, request, candidate).execute(command, ACTOR);

        assertEquals(AsslCommandDispatcher.Action.DELETED, result.action());
        assertEquals(MutationRequest.Semantics.ALTER, request.get().semantics());
        MutationRequest.Aggregate changed = candidate.get().aggregate().orElseThrow();
        assertEquals(DB, changed.model().database().id());
        assertTrue(changed.model().sources().isEmpty());
        assertTrue(changed.credentials().isEmpty());
    }

    private AsslCommandDispatcher dispatcher(MutationRequest.Aggregate current,
        AtomicReference<MutationRequest> request, AtomicReference<MutationRequest.Candidate> candidate) {
        MetadataMutationExecutor executor = value -> {
            request.set(value);
            candidate.set(value.editor().edit(Optional.of(current), value.objectExpansion()));
            return null;
        };
        ManagedAsslMutationPreparer.DatabaseLookup lookup = asslId ->
            asslId.equals(current.model().database().asslId())
                ? Optional.of(current.model().database()) : Optional.empty();
        var preparer = new ManagedAsslMutationPreparer(lookup, cipher,
            () -> new UUID(0, ids.incrementAndGet()), () -> new UUID(0, ids.incrementAndGet()));
        OperationalAuthorizationService authorization = mock(OperationalAuthorizationService.class);
        return new AsslCommandDispatcher(authorization,
            new AsslMetadataMutationAdapter(executor, preparer));
    }
    private static AsslObjectPath database() {
        return new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "Database")));
    }
    private static AsslElement object(String name, AsslElement... children) {
        return new AsslElement(new QName(NS, name), Map.of(), "", List.of(children));
    }
    private static AsslElement field(String name, String value) {
        return new AsslElement(new QName(NS, name), Map.of(), value, List.of());
    }
}
