package org.cubitus.server.metadata.source;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import java.lang.reflect.Proxy;
import org.junit.Test;
import static org.junit.Assert.*;

public class DataSourceConnectionTesterTest {
    public static class TestDriver implements Driver {
        static volatile boolean closed, validated, networkTimeout;
        static volatile int loginTimeout;
        static volatile String behavior = "success";
        static { try { DriverManager.registerDriver(new TestDriver()); } catch (SQLException e) { throw new ExceptionInInitializerError(e); } }
        public boolean acceptsURL(String url) { return url.startsWith("jdbc:task5:"); }
        public Connection connect(String url, Properties properties) throws SQLException {
            if (!acceptsURL(url)) return null;
            loginTimeout = DriverManager.getLoginTimeout();
            if (behavior.equals("failure")) throw new SQLException("password=" + properties.getProperty("password") + " " + url);
            if (behavior.equals("slow")) {
                try { Thread.sleep(5000); } catch (InterruptedException ignored) { throw new SQLException("cancelled"); }
            }
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                    case "isValid": validated = ((Integer) args[0]) > 0; return true;
                    case "setNetworkTimeout": networkTimeout = ((Integer) args[1]) > 0; return null;
                    case "close": closed = true; return null;
                    case "isClosed": return closed;
                    default: throw new SQLFeatureNotSupportedException();
                    }
                });
        }
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties properties) { return new DriverPropertyInfo[0]; }
        public int getMajorVersion() { return 1; }
        public int getMinorVersion() { return 0; }
        public boolean jdbcCompliant() { return false; }
        public Logger getParentLogger() { return Logger.getGlobal(); }
    }
    private ManagedDataSource source() {
        return new ManagedDataSource(UUID.randomUUID(), UUID.randomUUID(), "S", "Source",
            "jdbc:task5://offline.invalid/db", TestDriver.class.getName(), Map.of("user", "reader"), 0, true);
    }
    @Test public void explicitTestValidatesClosesClearsAndRestoresGlobalLoginTimeout() {
        TestDriver.behavior = "success"; TestDriver.closed = false; TestDriver.validated = false; TestDriver.networkTimeout = false;
        int previous = DriverManager.getLoginTimeout();
        char[] password = "never-output-me".toCharArray();
        var result = new DataSourceConnectionTester(1).test(source(), password);
        assertTrue(result.success());
        assertTrue(TestDriver.validated);
        assertTrue(TestDriver.closed);
        assertTrue(TestDriver.networkTimeout);
        assertEquals(1, TestDriver.loginTimeout);
        assertEquals(previous, DriverManager.getLoginTimeout());
        assertArrayEquals(new char[password.length], password);
        assertFalse(result.toString().contains("never-output-me"));
    }
    @Test public void errorsAreRedactedAndUncooperativeDriverIsBounded() {
        TestDriver.behavior = "failure";
        var result = new DataSourceConnectionTester(1).test(source(), "never-output-me".toCharArray());
        assertFalse(result.success());
        assertFalse(result.toString().contains("never-output-me"));
        assertFalse(result.toString().contains("offline.invalid"));
        TestDriver.behavior = "slow";
        long start = System.nanoTime();
        char[] password = "erase-on-timeout".toCharArray();
        assertFalse(new DataSourceConnectionTester(1).test(source(), password).success());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2500);
        assertArrayEquals(new char[password.length], password);
        assertThrows(IllegalArgumentException.class, () -> new DataSourceConnectionTester(0));
        TestDriver.behavior = "success";
    }
}
