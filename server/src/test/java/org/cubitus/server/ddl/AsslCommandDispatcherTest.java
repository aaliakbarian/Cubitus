package org.cubitus.server.ddl;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.cubitus.server.authorization.*;
import org.cubitus.server.security.AccessDeniedException;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

public class AsslCommandDispatcherTest {
    private static final SecurityContext ACTOR = new SecurityContext("issuer", "subject");
    private static final UUID DB = UUID.fromString("b4e33c34-9252-437b-b1de-423d010dc4d1");
    private final ServerAdministratorRepository admins = mock(ServerAdministratorRepository.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final OperationalPermissionRepository permissions = mock(OperationalPermissionRepository.class,
        withSettings().mockMaker(MockMakers.PROXY));
    private final FakeMutationService service = new FakeMutationService();
    private AsslCommandDispatcher dispatcher(boolean admin) {
        when(admins.isAdministrator(any())).thenReturn(admin);
        when(permissions.permissionsFor(any(), eq(DB))).thenReturn(Set.of(OperationalPermission.ADMINISTER));
        return new AsslCommandDispatcher(new OperationalAuthorizationService(admins, permissions), service);
    }
    private static AsslCommand create(boolean overwrite) {
        return AsslCommandParserTest.parse(AsslCommandParserTest.create("AllowOverwrite='" + overwrite + "'",
            "<Database><ID>D</ID></Database>"));
    }
    private static AsslCommand alter(boolean allowCreate) {
        return AsslCommandParserTest.parse("<Alter xmlns='" + AsslCommandParserTest.NS + "' AllowCreate='"
            + allowCreate + "'><Object><DatabaseID>D</DatabaseID></Object>"
            + "<ObjectDefinition><Database><ID>D</ID><Name>Changed</Name></Database></ObjectDefinition></Alter>");
    }
    @Test public void createAndOverwriteSelectOneAtomicAction() {
        AsslCommandDispatcher dispatcher = dispatcher(true);
        assertEquals(AsslCommandDispatcher.Action.CREATED, dispatcher.execute(create(false), ACTOR).action());
        assertEquals(1, service.transactions);
        assertEquals(1, service.mutations);
        service.exists = true;
        assertEquals(AsslParseException.Category.ALREADY_EXISTS,
            assertThrows(AsslParseException.class, () -> dispatcher.execute(create(false), ACTOR)).category());
        assertEquals(1, service.mutations);
        assertEquals(AsslCommandDispatcher.Action.REPLACED, dispatcher.execute(create(true), ACTOR).action());
        service.exists = false;
        assertEquals(AsslCommandDispatcher.Action.CREATED, dispatcher.execute(create(true), ACTOR).action());
        assertEquals(3, service.mutations);
    }
    @Test public void alterMissingRequiresAllowCreateAndExistingRemainsAlter() {
        AsslCommandDispatcher dispatcher = dispatcher(true);
        assertEquals(AsslParseException.Category.NOT_FOUND,
            assertThrows(AsslParseException.class, () -> dispatcher.execute(alter(false), ACTOR)).category());
        assertEquals(0, service.mutations);
        assertEquals(AsslCommandDispatcher.Action.CREATED, dispatcher.execute(alter(true), ACTOR).action());
        service.exists = true;
        assertEquals(AsslCommandDispatcher.Action.ALTERED, dispatcher.execute(alter(false), ACTOR).action());
        assertEquals(AsslCommandDispatcher.Action.ALTERED, dispatcher.execute(alter(true), ACTOR).action());
    }
    @Test public void databaseCreateRequiresAdministratorBeforeExistenceDisclosure() {
        AsslCommandDispatcher dispatcher = dispatcher(false);
        assertThrows(AccessDeniedException.class, () -> dispatcher.execute(create(false), ACTOR));
        assertEquals(0, service.existenceReads);
        assertEquals(0, service.mutations);
    }
    @Test public void administerAllowsExistingDatabaseAlterButNotMissingCreation() {
        AsslCommandDispatcher dispatcher = dispatcher(false);
        service.exists = true;
        assertEquals(AsslCommandDispatcher.Action.ALTERED, dispatcher.execute(alter(false), ACTOR).action());
        service.exists = false;
        assertThrows(AccessDeniedException.class, () -> dispatcher.execute(alter(true), ACTOR));
        assertEquals(1, service.mutations);
    }
    @Test public void deleteDependencyFailureDoesNotReturnSuccess() {
        service.exists = true;
        service.dependency = true;
        AsslCommand command = AsslCommandParserTest.parse("<Delete xmlns='" + AsslCommandParserTest.NS
            + "'><Object><DatabaseID>D</DatabaseID></Object></Delete>");
        assertEquals(AsslParseException.Category.DEPENDENCY,
            assertThrows(AsslParseException.class, () -> dispatcher(true).execute(command, ACTOR)).category());
        assertEquals(1, service.transactions);
        assertEquals(0, service.mutations);
        service.dependency = false;
        assertEquals(AsslCommandDispatcher.Action.DELETED, dispatcher(true).execute(command, ACTOR).action());
        assertEquals(1, service.mutations);
    }
    @Test public void transactionalAuthorizationRecheckDenialRemainsAccessDenied() {
        service.permissionFailure = true;
        AsslCommandDispatcher dispatcher = dispatcher(true);
        assertThrows(AccessDeniedException.class, () -> dispatcher.execute(create(false), ACTOR));
        assertEquals(0, service.mutations);
    }
    private static final class FakeMutationService implements AsslCommandDispatcher.MutationService,
        AsslCommandDispatcher.Transaction {
        boolean exists;
        boolean dependency;
        boolean permissionFailure;
        int transactions;
        int existenceReads;
        int mutations;
        public AsslCommandDispatcher.AsslExecutionResult transact(AsslCommand command, SecurityContext actor,
            AsslCommandDispatcher.TransactionWork work) {
            transactions++;
            assertSame(ACTOR, actor);
            return work.apply(this);
        }
        public Optional<UUID> databaseIdentity(AsslObjectPath path) { return Optional.of(DB); }
        public boolean exists(AsslObjectPath path) { existenceReads++; return exists; }
        public void mutate(AsslCommand command, AsslCommandDispatcher.Action action) {
            if (permissionFailure) throw new SecurityException("Transactional authority revoked");
            if (dependency) throw new AsslParseException(AsslParseException.Category.DEPENDENCY, "Referenced object");
            mutations++;
        }
    }
}
