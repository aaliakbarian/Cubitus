package org.cubitus.server.runtime;

import java.sql.*;
import java.util.*;
import mondrian.olap4j.MondrianOlap4jConnection;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.CompiledModel;
import org.junit.Test;
import org.mockito.MockMakers;
import org.olap4j.OlapConnection;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class MondrianManagedConnectionOpenerTest {
    @Test public void opensWithVersionedCatalogContentAndClearsCredentialPropertiesAfterConnect() throws Exception {
        MondrianOlap4jConnection olap = mock(MondrianOlap4jConnection.class,
            withSettings().mockMaker(MockMakers.SUBCLASS));
        Connection jdbc = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(jdbc.unwrap(MondrianOlap4jConnection.class)).thenReturn(olap);
        CapturingDriver driver = new CapturingDriver(jdbc);
        MondrianManagedConnectionOpener opener = new MondrianManagedConnectionOpener(driver);
        UUID db = new UUID(0, 9581), sourceId = new UUID(0, 9582);
        ManagedDataSource source = new ManagedDataSource(sourceId, db, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/sales", "org.postgresql.Driver",
            Map.of("user", "cubitus", "ApplicationName", "Cubitus"), 0, true);
        CompiledModel compiled = new CompiledModel(db, "Sales", 9,
            Optional.of("<!-- model_version=9 --><Schema name='Sales'/>") , Set.of("Sales"), Set.of(), Optional.of(source));
        char[] password = "short-lived".toCharArray();

        assertSame(olap, opener.open(compiled, source, password, new Properties()));
        assertEquals("jdbc:postgresql://warehouse/sales", driver.seen.getProperty("Jdbc"));
        assertEquals("org.postgresql.Driver", driver.seen.getProperty("JdbcDrivers"));
        assertEquals("cubitus", driver.seen.getProperty("JdbcUser"));
        assertEquals("short-lived", driver.seen.getProperty("JdbcPassword"));
        assertEquals(compiled.catalogContent().orElseThrow(), driver.seen.getProperty("CatalogContent"));
        assertEquals("9", driver.seen.getProperty("CubitusModelVersion"));
    }

    @Test public void staticGrantsForceFreshNativeSchemaDespiteCallerOrSourcePoolingSettings() throws Exception {
        var olap = mock(MondrianOlap4jConnection.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        var jdbc = mock(Connection.class, withSettings().mockMaker(MockMakers.PROXY));
        when(jdbc.unwrap(MondrianOlap4jConnection.class)).thenReturn(olap);
        var driver = new CapturingDriver(jdbc); var opener = new MondrianManagedConnectionOpener(driver);
        UUID db = new UUID(0, 9581), sourceId = new UUID(0, 9582);
        var source = new ManagedDataSource(sourceId, db, "Warehouse", "Warehouse", "jdbc:postgresql://warehouse/sales", "org.postgresql.Driver",
            Map.of("ApplicationName", "Cubitus"), 0, true);
        assertThrows(IllegalArgumentException.class, () -> new ManagedDataSource(sourceId, db, "Warehouse", "Warehouse",
            "jdbc:postgresql://warehouse/sales", "org.postgresql.Driver", Map.of("UseSchemaPool", "true"), 0, true));
        var hierarchy = new mondrian.olap.MondrianDef.HierarchyGrant(); hierarchy.hierarchy = "[Product]"; hierarchy.access = "custom";
        var cube = new mondrian.olap.MondrianDef.CubeGrant(); cube.cube = "Sales"; cube.access = "all"; cube.hierarchyGrants = new mondrian.olap.MondrianDef.HierarchyGrant[]{hierarchy};
        var grant = new mondrian.olap.MondrianDef.SchemaGrant(); grant.access = "custom"; grant.cubeGrants = new mondrian.olap.MondrianDef.CubeGrant[]{cube};
        var role = new mondrian.olap.MondrianDef.Role(); role.name = "Readers"; role.schemaGrants = new mondrian.olap.MondrianDef.SchemaGrant[]{grant};
        org.cubitus.server.security.DeferredMemberGrants.defer(role);
        var schema = new mondrian.olap.MondrianDef.Schema(); schema.name = "Sales"; schema.roles = new mondrian.olap.MondrianDef.Role[]{role};
        var compiled = new CompiledModel(db, "Sales", 9, Optional.of(org.cubitus.server.model.MondrianModelCompiler.xml(schema)), Set.of("Sales"), Set.of(), Optional.of(source));
        var incoming = new Properties(); incoming.setProperty("UseSchemaPool", "true"); incoming.setProperty("useschemapool", "true");
        opener.open(compiled, source, new char[0], incoming);
        assertEquals("false", driver.seen.getProperty("UseSchemaPool"));
        for (String property : driver.seen.stringPropertyNames()) if (property.equalsIgnoreCase("UseSchemaPool"))
            assertEquals("false", driver.seen.getProperty(property));
        assertEquals("true", incoming.getProperty("UseSchemaPool"));
    }
    private static final class CapturingDriver implements Driver {
        private final Connection connection; final Properties seen = new Properties();
        CapturingDriver(Connection connection) { this.connection = connection; }
        public Connection connect(String url, Properties info) { assertEquals("jdbc:mondrian:", url); seen.putAll(info); return connection; }
        public boolean acceptsURL(String url) { return true; }
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) { return new DriverPropertyInfo[0]; }
        public int getMajorVersion() { return 1; } public int getMinorVersion() { return 0; }
        public boolean jdbcCompliant() { return false; }
        public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getGlobal(); }
    }
}
