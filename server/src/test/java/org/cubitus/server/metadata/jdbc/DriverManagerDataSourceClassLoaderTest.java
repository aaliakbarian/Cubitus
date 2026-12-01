package org.cubitus.server.metadata.jdbc;

import java.net.ServerSocket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class DriverManagerDataSourceClassLoaderTest {
    @Test public void opensWithWebappDriverAfterDriverManagerWasInitializedByContainer() throws Exception {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Path password = Files.createTempFile("cubitus-metadata-test", ".txt");
        Files.writeString(password, "test-password");
        URL classes = DriverManagerDataSource.class.getProtectionDomain().getCodeSource().getLocation();
        URL driverJar = ((java.net.JarURLConnection) getClass().getClassLoader()
            .getResource("org/postgresql/Driver.class").openConnection()).getJarFileURL();
        try (ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
             URLClassLoader webapp = new URLClassLoader(new URL[] { classes, driverJar },
                 ClassLoader.getPlatformClassLoader())) {
            server.setSoTimeout(3000);
            Thread.currentThread().setContextClassLoader(ClassLoader.getPlatformClassLoader());
            DriverManager.getDrivers(); // Tomcat initialized DriverManager before loading the webapp.
            Thread.currentThread().setContextClassLoader(webapp);
            var mode = webapp.loadClass("org.cubitus.server.metadata.MetadataMode");
            var config = webapp.loadClass("org.cubitus.server.metadata.MetadataConfiguration");
            Object managed = mode.getField("MANAGED").get(null);
            Object metadata = config.getConstructor(mode, String.class, String.class, Path.class)
                .newInstance(managed, "jdbc:postgresql://127.0.0.1:" + server.getLocalPort() + "/cubitus",
                    "cubitus", password);
            DataSource source = (DataSource) webapp.loadClass(DriverManagerDataSource.class.getName())
                .getConstructor(config).newInstance(metadata);
            var acceptor = Executors.newSingleThreadExecutor();
            try {
                var accepted = acceptor.submit(() -> { try (var socket = server.accept()) { return true; } });
                SQLException failure = assertThrows(SQLException.class, source::getConnection);
                assertEquals("org.postgresql.util.PSQLException", failure.getClass().getName());
                assertTrue("PostgreSQL driver must attempt the connection", accepted.get(4, TimeUnit.SECONDS));
            } finally {
                acceptor.shutdownNow();
                // DriverManager holds a static reference to registered webapp drivers.
                Class<?> driver = Class.forName("org.postgresql.Driver", true, webapp);
                if ((boolean) driver.getMethod("isRegistered").invoke(null)) driver.getMethod("deregister").invoke(null);
            }
        } finally {
            Thread.currentThread().setContextClassLoader(original);
            Files.deleteIfExists(password);
        }
    }
}
