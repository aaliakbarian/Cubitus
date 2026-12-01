package org.cubitus.server.metadata.source;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/** Explicit opt-in validation. A fixed daemon pool bounds even drivers that ignore interruption.
 * JDBC's password API requires a temporary immutable String; references are released promptly.
 */
public final class DataSourceConnectionTester {
    private static final ReentrantLock LOGIN_TIMEOUT = new ReentrantLock();
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>(), work -> {
            Thread thread = new Thread(work, "cubitus-source-validation");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    private final int timeoutSeconds;

    public DataSourceConnectionTester(int timeoutSeconds) {
        if (timeoutSeconds < 1 || timeoutSeconds > 30) throw new IllegalArgumentException("Connection test timeout must be 1 to 30 seconds");
        this.timeoutSeconds = timeoutSeconds;
    }

    public ConnectionTestResult test(ManagedDataSource source, char[] password) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        Future<ConnectionTestResult> pending = null;
        boolean locked = false;
        int previous = 0;
        AtomicReference<char[]> transfer = new AtomicReference<>();
        try {
            Objects.requireNonNull(source);
            Objects.requireNonNull(password);
            locked = LOGIN_TIMEOUT.tryLock(timeoutSeconds, TimeUnit.SECONDS);
            if (!locked) return new ConnectionTestResult(false);
            previous = DriverManager.getLoginTimeout();
            DriverManager.setLoginTimeout(timeoutSeconds);
            transfer.set(password.clone());
            pending = WORKERS.submit(() -> {
                char[] workerPassword = transfer.getAndSet(null);
                return workerPassword == null ? new ConnectionTestResult(false) : validate(source, workerPassword);
            });
            return pending.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new ConnectionTestResult(false);
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            return new ConnectionTestResult(false);
        } finally {
            if (pending != null && !pending.isDone()) pending.cancel(true);
            if (password != null) Arrays.fill(password, '\0');
            // Atomically erase an unclaimed copy if cancellation won the race with worker startup.
            char[] unclaimed = transfer.getAndSet(null);
            if (unclaimed != null) Arrays.fill(unclaimed, '\0');
            if (locked) {
                DriverManager.setLoginTimeout(previous);
                LOGIN_TIMEOUT.unlock();
            }
        }
    }

    private ConnectionTestResult validate(ManagedDataSource source, char[] password) {
        Properties properties = new Properties();
        try {
            Class<?> driver = Class.forName(source.driverClass());
            if (!Driver.class.isAssignableFrom(driver)) return new ConnectionTestResult(false);
            properties.putAll(source.properties());
            properties.setProperty("password", new String(password));
            Arrays.fill(password, '\0');
            try (Connection connection = DriverManager.getConnection(source.jdbcUrl(), properties)) {
                try { connection.setNetworkTimeout(Runnable::run, timeoutSeconds * 1000); }
                catch (SQLFeatureNotSupportedException unsupported) { /* The wall-clock deadline still applies. */ }
                return new ConnectionTestResult(connection.isValid(timeoutSeconds));
            }
        } catch (ReflectiveOperationException | SQLException | RuntimeException failure) {
            return new ConnectionTestResult(false);
        } finally {
            Arrays.fill(password, '\0');
            properties.clear();
        }
    }
}
