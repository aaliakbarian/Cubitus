package mondrian.olap4j;

import java.util.List;
import java.util.Map;

import mondrian.olap.Level;
import mondrian.olap.SchemaReader;
import mondrian.rolap.RolapConnection;
import mondrian.rolap.RolapCubeLevel;
import mondrian.rolap.RolapCubeMember;
import mondrian.rolap.RolapHierarchy;
import mondrian.rolap.RolapLevel;
import mondrian.rolap.RolapMemberBase;
import mondrian.rolap.RolapSchema;
import org.junit.Test;
import org.mockito.MockMakers;

import static org.mockito.Mockito.*;

public class MondrianOlap4jExtraOrdinalTest {
    @Test public void ordinalInitializationUsesTheSharedHierarchysRootReader() throws Exception {
        RolapSchema rolapSchema = mock(RolapSchema.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapHierarchy sharedHierarchy = mock(RolapHierarchy.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapLevel level = mock(RolapLevel.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapMemberBase sharedMember = mock(RolapMemberBase.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        SchemaReader rootReader = mock(SchemaReader.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        SchemaReader restrictedReader = mock(SchemaReader.class, withSettings().mockMaker(MockMakers.SUBCLASS));

        when(sharedMember.getPropertyValue("MEMBER_ORDINAL", true)).thenReturn(-1);
        when(sharedMember.getHierarchy()).thenReturn(sharedHierarchy);
        when(sharedMember.getParentMember()).thenReturn(null);
        when(sharedHierarchy.getRolapSchema()).thenReturn(rolapSchema);
        when(sharedHierarchy.getLevels()).thenReturn(new Level[] {level});
        when(sharedHierarchy.hasAll()).thenReturn(false);
        when(rolapSchema.getSchemaReader()).thenReturn(rootReader);
        when(rootReader.withLocus()).thenReturn(rootReader);
        when(rootReader.getLevelMembers(level, true)).thenReturn(List.of(sharedMember));
        when(restrictedReader.withLocus()).thenReturn(restrictedReader);
        when(restrictedReader.getLevelMembers(level, true))
            .thenThrow(new IllegalStateException("restricted shared hierarchy"));
        RolapCubeLevel cubeLevel = mock(RolapCubeLevel.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        RolapCubeMember cubeMember = new RolapCubeMember(null, sharedMember, cubeLevel);

        RolapConnection rolapConnection = mock(RolapConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        when(rolapConnection.getSchemaReader()).thenReturn(restrictedReader);
        MondrianOlap4jConnection connection = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        when(connection.getMondrianConnection()).thenReturn(rolapConnection);
        MondrianOlap4jDatabaseMetaData metadata = mock(
            MondrianOlap4jDatabaseMetaData.class,
            withSettings()
                .mockMaker(MockMakers.SUBCLASS)
                .useConstructor(connection, rolapConnection)
                .defaultAnswer(CALLS_REAL_METHODS));
        MondrianOlap4jDatabase database = mock(MondrianOlap4jDatabase.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        MondrianOlap4jCatalog catalog = new MondrianOlap4jCatalog(metadata, "Catalog", database, Map.of());
        MondrianOlap4jSchema schema = new MondrianOlap4jSchema(catalog, "Schema", rolapSchema);

        MondrianOlap4jExtra.INSTANCE.checkMemberOrdinal(new MondrianOlap4jMember(schema, cubeMember));

        verify(rootReader).getLevelMembers(level, true);
        verify(restrictedReader, never()).getLevelMembers(any(), anyBoolean());
    }
}
