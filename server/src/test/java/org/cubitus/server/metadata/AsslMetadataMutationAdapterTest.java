package org.cubitus.server.metadata;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.namespace.QName;
import org.cubitus.server.ddl.*;
import org.cubitus.server.security.SecurityContext;
import org.junit.Test;
import static org.junit.Assert.*;

public class AsslMetadataMutationAdapterTest {
    @Test public void dispatcherWorkRunsInsideMetadataExecutionAndReturnsOnlyAfterCommit() {
        List<String> events = new ArrayList<>(); AtomicReference<AsslCommandDispatcher.AsslExecutionResult> result = new AtomicReference<>();
        SecurityContext actor = new SecurityContext("issuer", "subject");
        AsslCommand command = command();
        MetadataMutationExecutor executor = request -> {
            events.add("execute-begin");
            request.editor().edit(Optional.empty(), request.objectExpansion());
            events.add("commit");
            return null;
        };
        AsslMetadataMutationAdapter adapter = new AsslMetadataMutationAdapter(executor,
            (value, identity, work) -> {
                MutationRequest request = request(actor, (current, expansion) -> {
                    events.add("dispatcher-work");
                    result.set(work.apply(new FakeTransaction()));
                    return candidate();
                });
                return new AsslMetadataMutationAdapter.Prepared(request, result::get);
            });

        AsslCommandDispatcher.AsslExecutionResult returned = adapter.transact(command, actor,
            transaction -> new AsslCommandDispatcher.AsslExecutionResult(AsslCommandDispatcher.Action.CREATED,
                command.target()));
        assertSame(result.get(), returned);
        assertEquals(List.of("execute-begin", "dispatcher-work", "commit"), events);
    }

    @Test public void metadataFailureCannotReturnDispatcherSuccess() {
        IllegalStateException failure = new IllegalStateException("rollback");
        MetadataMutationExecutor executor = request -> { throw failure; };
        AsslMetadataMutationAdapter adapter = new AsslMetadataMutationAdapter(executor,
            (command, actor, work) -> new AsslMetadataMutationAdapter.Prepared(request(actor,
                (current, expansion) -> candidate()), () -> { throw new AssertionError("success leaked"); }));
        AsslCommand command = command();
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> adapter.transact(command, new SecurityContext("issuer", "subject"), ignored -> null)));
    }

    @Test public void everySupportedAsslObjectMapsCommandSemanticsWithoutLosingAlterExpansion() {
        AsslElement definition = new AsslElement(
            new QName(AsslCommandParser.ENGINE_NAMESPACE, "Definition"), Map.of(), "", List.of());
        for (AsslObjectType type : AsslObjectType.values()) {
            AsslObjectPath target = path(type);
            assertEquals(MutationRequest.Semantics.CREATE,
                AsslMetadataMutationAdapter.semantics(new AsslCommand.Create(
                    AsslCommandParser.ENGINE_NAMESPACE, target, Optional.empty(), false, definition)));
            assertEquals(MutationRequest.Semantics.CREATE_OR_REPLACE,
                AsslMetadataMutationAdapter.semantics(new AsslCommand.Create(
                    AsslCommandParser.ENGINE_NAMESPACE, target, Optional.empty(), true, definition)));
            for (AsslCommand.ObjectExpansion expansion : AsslCommand.ObjectExpansion.values()) {
                AsslCommand alter = new AsslCommand.Alter(AsslCommandParser.ENGINE_NAMESPACE,
                    target, false, expansion, definition);
                assertEquals(MutationRequest.Semantics.ALTER,
                    AsslMetadataMutationAdapter.semantics(alter));
                assertEquals(Optional.of(expansion),
                    AsslMetadataMutationAdapter.expansion(alter));
                assertEquals(MutationRequest.Semantics.ALTER_OR_CREATE,
                    AsslMetadataMutationAdapter.semantics(new AsslCommand.Alter(
                        AsslCommandParser.ENGINE_NAMESPACE, target, true, expansion, definition)));
            }
            AsslCommand delete = new AsslCommand.Delete(AsslCommandParser.ENGINE_NAMESPACE, target);
            assertEquals(MutationRequest.Semantics.DELETE,
                AsslMetadataMutationAdapter.semantics(delete));
            assertEquals(Optional.empty(), AsslMetadataMutationAdapter.expansion(delete));
        }
    }

    private static MutationRequest request(SecurityContext actor, MutationRequest.CandidateEditor editor) {
        return new MutationRequest(ModelValidatorTest.DB, 0, 0, actor, new UUID(0, 9501),
            MutationRequest.Semantics.CREATE, Optional.empty(), editor);
    }
    private static AsslCommand command() {
        return new AsslCommand.Delete("urn:schemas-microsoft-com:xml-analysis:engine",
            new AsslObjectPath(List.of(new AsslObjectPath.Segment(AsslObjectType.DATABASE, "D"))));
    }
    private static MutationRequest.Candidate candidate() {
        return new MutationRequest.Candidate(Optional.of(new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of())),
            new MutationRequest.ObjectChange(new UUID(0, 9502), "Database", 0, 1,
                Set.of(MetadataChangeKind.STRUCTURAL), List.of()));
    }
    private static AsslObjectPath path(AsslObjectType type) {
        AsslObjectPath database = new AsslObjectPath(List.of(
            new AsslObjectPath.Segment(AsslObjectType.DATABASE, "Database")));
        AsslObjectPath cube = database.child(AsslObjectType.CUBE, "Cube");
        AsslObjectPath group = cube.child(AsslObjectType.MEASURE_GROUP, "Group");
        AsslObjectPath dimension = database.child(AsslObjectType.DIMENSION, "Dimension");
        AsslObjectPath hierarchy = dimension.child(AsslObjectType.HIERARCHY, "Hierarchy");
        AsslObjectPath cubePermission = cube.child(AsslObjectType.CUBE_PERMISSION, "CubePermission");
        AsslObjectPath dimensionPermission = dimension.child(
            AsslObjectType.DIMENSION_PERMISSION, "DimensionPermission");
        AsslObjectPath cubeDimension = cube.child(AsslObjectType.CUBE_DIMENSION, "CubeDimension");
        AsslObjectPath cubeDimensionPermission = cubeDimension.child(
            AsslObjectType.CUBE_DIMENSION_PERMISSION, "CubeDimensionPermission");
        return switch (type) {
        case DATABASE -> database;
        case DATA_SOURCE, DATA_SOURCE_VIEW, CUBE, DIMENSION, DATABASE_PERMISSION ->
            database.child(type, type.name());
        case MEASURE_GROUP, CUBE_DIMENSION, CUBE_PERMISSION -> cube.child(type, type.name());
        case MEASURE -> group.child(type, type.name());
        case DIMENSION_ATTRIBUTE, HIERARCHY -> dimension.child(type, type.name());
        case LEVEL -> hierarchy.child(type, type.name());
        case ROLE -> database.child(type, type.name());
        case DIMENSION_PERMISSION -> dimensionPermission;
        case CUBE_DIMENSION_PERMISSION -> cubeDimensionPermission;
        case ATTRIBUTE_PERMISSION -> dimensionPermission.child(type, type.name());
        };
    }
    private static final class FakeTransaction implements AsslCommandDispatcher.Transaction {
        public Optional<UUID> databaseIdentity(AsslObjectPath path) { return Optional.of(ModelValidatorTest.DB); }
        public boolean exists(AsslObjectPath path) { return false; }
        public void mutate(AsslCommand command, AsslCommandDispatcher.Action action) { }
    }
}
