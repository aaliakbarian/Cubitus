package org.cubitus.server.model.security;

import java.util.*;
import org.cubitus.server.authorization.*;
import org.cubitus.server.ddl.*;
import org.cubitus.server.security.*;
import org.junit.Test;
import org.mockito.MockMakers;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AsslSecurityDispatchTest {
    @Test public void registeredSecurityCreateAlterAndDeleteProduceImmutableTypedMutations() {
        var service = new Transaction(true);
        var dispatcher = dispatcher(service);
        var path = rolePath();
        var definition = AsslSecurityMapperTest.definition("<Role><ID>r</ID><Name>Readers</Name>"
            + "<Members><Member><Name>Exact</Name></Member></Members></Role>");
        var actor = new SecurityContext("issuer", "actor");
        service.exists = false;
        dispatcher.execute(new AsslCommand.Create(AsslSecurityMapperTest.NS, path,
            Optional.of(new AsslObjectPath(List.of(path.segments().get(0)))), false, definition), actor);
        assertEquals(AsslCommandDispatcher.Action.CREATED, service.mapped.action());
        var mapped = (AsslSecurityMapper.RoleDefinition) service.mapped.definition().orElseThrow();
        assertEquals(List.of(new ManagedRoleMember("issuer", "Exact")), mapped.members());
        service.exists = true;
        dispatcher.execute(new AsslCommand.Alter(AsslSecurityMapperTest.NS, path, false, AsslCommand.ObjectExpansion.ExpandFull, definition), actor);
        assertEquals(AsslCommandDispatcher.Action.ALTERED, service.mapped.action());
        dispatcher.execute(new AsslCommand.Delete(AsslSecurityMapperTest.NS, path), actor);
        assertEquals(AsslCommandDispatcher.Action.DELETED, service.mapped.action()); assertTrue(service.mapped.definition().isEmpty());
        assertEquals(0, service.rawMutations);
    }
    @Test public void registeredSecurityDoesNotFallBackToUntypedMutationWhenNotImplemented() {
        var service = new Transaction(false); service.exists = true;
        assertEquals(AsslParseException.Category.UNSUPPORTED_FEATURE,
            assertThrows(AsslParseException.class, () -> dispatcher(service).execute(
                new AsslCommand.Delete(AsslSecurityMapperTest.NS, rolePath()), new SecurityContext("issuer", "actor"))).category());
        assertEquals(0, service.rawMutations);
    }
    private static AsslCommandDispatcher dispatcher(Transaction service) {
        var admins = mock(ServerAdministratorRepository.class, withSettings().mockMaker(MockMakers.PROXY));
        var permissions = mock(OperationalPermissionRepository.class, withSettings().mockMaker(MockMakers.PROXY));
        when(admins.isAdministrator(any())).thenReturn(true);
        return new AsslCommandDispatcher(new OperationalAuthorizationService(admins, permissions), service,
            new AsslSecurityMapper("issuer").mappers());
    }
    private static AsslObjectPath rolePath() {
        return new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "D"),
            new AsslObjectPath.Segment(AsslObjectType.ROLE, "r")));
    }
    static final class Transaction implements AsslCommandDispatcher.Transaction, AsslCommandDispatcher.MutationService {
        boolean exists; final boolean handlesTyped; int rawMutations; AsslCommandDispatcher.MappedMutation mapped;
        Transaction(boolean handlesTyped) { this.handlesTyped = handlesTyped; }
        public Optional<UUID> databaseIdentity(AsslObjectPath path) { return Optional.of(SecurityFixtures.DB); }
        public boolean exists(AsslObjectPath path) { return exists; }
        public void mutate(AsslCommand command, AsslCommandDispatcher.Action action) { rawMutations++; }
        public void mutate(AsslCommandDispatcher.MappedMutation mutation) {
            if (!handlesTyped) AsslCommandDispatcher.Transaction.super.mutate(mutation);
            mapped = mutation;
        }
        public AsslCommandDispatcher.AsslExecutionResult transact(AsslCommand command, SecurityContext actor,
            AsslCommandDispatcher.TransactionWork work) { return work.apply(this); }
    }
}
