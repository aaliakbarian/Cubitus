package org.cubitus.server.metadata;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.cubitus.server.authorization.*;
import org.cubitus.server.ddl.*;
import org.cubitus.server.model.security.AsslSecurityMapper;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class ManagedAsslMutationRouterTest {
    private static final String ISSUER = "https://issuer.example/realms/cubitus";
    private static final SecurityContext ACTOR = new SecurityContext(ISSUER, "bootstrap-subject");

    @Test public void serverAdministratorsAlterUsesTheExistingMembershipServiceAndNeverTheDatabasePath() {
        ServerAdministratorRepository administrators = mock(ServerAdministratorRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        OperationalPermissionRepository permissions = mock(OperationalPermissionRepository.class,
            withSettings().mockMaker(MockMakers.PROXY));
        when(administrators.isAdministrator(new PrincipalIdentity(ISSUER, "bootstrap-subject")))
            .thenReturn(true);
        OperationalAuthorizationService authorization =
            new OperationalAuthorizationService(administrators, permissions);
        AtomicBoolean databaseCalled = new AtomicBoolean();
        AsslCommandDispatcher.MutationService database = (command, actor, work) -> {
            databaseCalled.set(true); throw new AssertionError("Server Role reached database mutation path");
        };
        ManagedAsslMutationRouter router = new ManagedAsslMutationRouter(database,
            new ServerAdministrationService(authorization, permissions));
        AsslCommandDispatcher dispatcher = new AsslCommandDispatcher(authorization, router,
            new AsslSecurityMapper(ISSUER).mappers());

        AsslCommandDispatcher.AsslExecutionResult result = dispatcher.execute(parse("""
            <Alter xmlns='%s' ObjectExpansion='ExpandFull'>
              <Object><RoleID>Administrators</RoleID></Object>
              <ObjectDefinition><Role><ID>Administrators</ID><Name>Administrators</Name><Members>
                <Member><Name>bootstrap-subject</Name></Member><Member><Name>second-subject</Name></Member>
              </Members></Role></ObjectDefinition>
            </Alter>
            """.formatted(AsslCommandParser.ENGINE_NAMESPACE)), ACTOR);

        assertEquals(AsslCommandDispatcher.Action.ALTERED, result.action());
        assertFalse(databaseCalled.get());
        verify(permissions).replaceAdministratorMembers(
            new PrincipalIdentity(ISSUER, "bootstrap-subject"),
            List.of(new PrincipalIdentity(ISSUER, "bootstrap-subject"),
                new PrincipalIdentity(ISSUER, "second-subject")));
    }

    @Test public void databaseScopedCommandsRemainOnTheAuthoritativeMetadataMutationPath() {
        AtomicBoolean databaseCalled = new AtomicBoolean();
        AsslCommandDispatcher.MutationService database = (command, actor, work) -> {
            databaseCalled.set(true);
            return new AsslCommandDispatcher.AsslExecutionResult(
                AsslCommandDispatcher.Action.CREATED, command.target());
        };
        ServerAdministrationService administration = mock(ServerAdministrationService.class);
        ManagedAsslMutationRouter router = new ManagedAsslMutationRouter(database, administration);
        AsslCommand command = parse("""
            <Create xmlns='%s'><ObjectDefinition><Database><ID>Sales</ID><Name>Sales</Name></Database>
            </ObjectDefinition></Create>
            """.formatted(AsslCommandParser.ENGINE_NAMESPACE));

        AsslCommandDispatcher.AsslExecutionResult result = router.transact(command, ACTOR,
            transaction -> { throw new AssertionError("Delegate owns the database transaction"); });

        assertTrue(databaseCalled.get());
        assertEquals(command.target(), result.target());
    }

    private static AsslCommand parse(String command) {
        String xml = "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'><Command>" + command
            + "</Command><Properties><PropertyList/></Properties></Execute>";
        return new AsslCommandParser().parse(xml.getBytes(StandardCharsets.UTF_8));
    }
}
