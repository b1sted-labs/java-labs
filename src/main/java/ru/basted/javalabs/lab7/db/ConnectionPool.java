package ru.basted.javalabs.lab7.db;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Простой пул соединений, построенный только на API JDBC.
 *
 * <p>Пул хранит свободные физические соединения в очереди. При выдаче соединения
 * вызывающему коду возвращается динамический прокси: его метод {@link Connection#close()}
 * не закрывает физическое соединение, а возвращает его обратно в пул.</p>
 */
public final class ConnectionPool implements AutoCloseable {
    private static final int VALIDATION_TIMEOUT_SECONDS = 2;

    private final String url;
    private final String username;
    private final String password;
    private final int maxPoolSize;
    private final long connectionTimeoutMs;

    private final BlockingQueue<Connection> availableConnections = new LinkedBlockingQueue<>();
    private final Set<Connection> allConnections = ConcurrentHashMap.newKeySet();
    private final AtomicInteger totalConnections = new AtomicInteger();
    private final Object lifecycleLock = new Object();

    private volatile boolean closed;

    public ConnectionPool(String driverClassName, String url, String username, String password,
                          int maxPoolSize, int minIdle, long connectionTimeoutMs) throws SQLException {
        if (maxPoolSize < 1) {
            throw new IllegalArgumentException("Максимальный размер пула должен быть больше нуля");
        }
        if (minIdle < 0 || minIdle > maxPoolSize) {
            throw new IllegalArgumentException("Минимальное число свободных соединений должно быть от 0 до " + maxPoolSize);
        }
        if (connectionTimeoutMs < 1) {
            throw new IllegalArgumentException("Тайм-аут получения соединения должен быть больше нуля");
        }

        this.url = url;
        this.username = username;
        this.password = password;
        this.maxPoolSize = maxPoolSize;
        this.connectionTimeoutMs = connectionTimeoutMs;

        try {
            Class.forName(driverClassName);
        } catch (ClassNotFoundException ex) {
            throw new SQLException("JDBC-драйвер не найден: " + driverClassName, ex);
        }

        try {
            for (int i = 0; i < minIdle; i++) {
                reserveSlot();
                try {
                    availableConnections.offer(openPhysicalConnection());
                } catch (SQLException ex) {
                    totalConnections.decrementAndGet();
                    throw ex;
                }
            }
        } catch (SQLException ex) {
            close();
            throw ex;
        }
    }

    /**
     * Выдаёт соединение из пула. Если свободных соединений нет, но лимит ещё не достигнут,
     * создаётся новое. Иначе вызов ждёт освобождения соединения не дольше заданного тайм-аута.
     */
    public Connection getConnection() throws SQLException {
        if (closed) {
            throw new SQLException("Пул соединений уже закрыт");
        }

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectionTimeoutMs);

        while (true) {
            Connection connection = availableConnections.poll();
            if (connection != null) {
                if (isValid(connection)) {
                    return wrap(connection);
                }
                discard(connection);
                continue;
            }

            if (reserveSlot()) {
                try {
                    return wrap(openPhysicalConnection());
                } catch (SQLException ex) {
                    totalConnections.decrementAndGet();
                    throw ex;
                }
            }

            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new SQLException(
                        "Не удалось получить соединение из пула за " + connectionTimeoutMs + " мс"
                );
            }

            try {
                connection = availableConnections.poll(remainingNanos, TimeUnit.NANOSECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new SQLException("Ожидание свободного соединения было прервано", ex);
            }

            if (connection != null) {
                if (isValid(connection)) {
                    return wrap(connection);
                }
                discard(connection);
            }
        }
    }

    /**
     * Возвращает физическое соединение в пул. Перед возвратом сбрасываются
     * незавершённая транзакция и режим «только для чтения».
     */
    private void release(Connection physicalConnection) {
        if (closed) {
            closePhysical(physicalConnection);
            return;
        }

        try {
            if (physicalConnection.isClosed()) {
                forget(physicalConnection);
                return;
            }

            if (!physicalConnection.getAutoCommit()) {
                physicalConnection.rollback();
                physicalConnection.setAutoCommit(true);
            }
            if (physicalConnection.isReadOnly()) {
                physicalConnection.setReadOnly(false);
            }
            physicalConnection.clearWarnings();

            if (!isValid(physicalConnection) || !availableConnections.offer(physicalConnection)) {
                discard(physicalConnection);
            }
        } catch (SQLException ex) {
            discard(physicalConnection);
        }
    }

    private Connection openPhysicalConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(url, username, password);
        allConnections.add(connection);
        return connection;
    }

    private boolean reserveSlot() {
        while (true) {
            int current = totalConnections.get();
            if (current >= maxPoolSize) {
                return false;
            }
            if (totalConnections.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private boolean isValid(Connection connection) {
        try {
            return !connection.isClosed() && connection.isValid(VALIDATION_TIMEOUT_SECONDS);
        } catch (SQLException ex) {
            return false;
        }
    }

    private void discard(Connection physicalConnection) {
        forget(physicalConnection);
        closePhysical(physicalConnection);
    }

    private void forget(Connection physicalConnection) {
        if (allConnections.remove(physicalConnection)) {
            totalConnections.decrementAndGet();
        }
    }

    private void closePhysical(Connection physicalConnection) {
        try {
            physicalConnection.close();
        } catch (SQLException ignored) {
            // Соединение уже недоступно — закрывать больше нечего.
        }
    }

    private Connection wrap(Connection physicalConnection) {
        InvocationHandler handler = new PooledConnectionHandler(physicalConnection);
        return (Connection) Proxy.newProxyInstance(
                ConnectionPool.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                handler
        );
    }

    @Override
    public void close() {
        List<Connection> connectionsToClose;
        synchronized (lifecycleLock) {
            if (closed) {
                return;
            }
            closed = true;
            connectionsToClose = new ArrayList<>(allConnections);
            allConnections.clear();
            availableConnections.clear();
            totalConnections.set(0);
        }

        connectionsToClose.forEach(this::closePhysical);
    }

    private final class PooledConnectionHandler implements InvocationHandler {
        private final Connection physicalConnection;
        private final AtomicBoolean released = new AtomicBoolean();

        private PooledConnectionHandler(Connection physicalConnection) {
            this.physicalConnection = physicalConnection;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "close":
                    if (released.compareAndSet(false, true)) {
                        release(physicalConnection);
                    }
                    return null;
                case "isClosed":
                    return released.get() || physicalConnection.isClosed();
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "PooledConnection[" + physicalConnection + "]";
                case "unwrap":
                    if (args != null && args.length == 1 && ((Class<?>) args[0]).isInstance(proxy)) {
                        return proxy;
                    }
                    break;
                case "isWrapperFor":
                    if (args != null && args.length == 1 && ((Class<?>) args[0]).isInstance(proxy)) {
                        return true;
                    }
                    break;
                default:
                    break;
            }

            try {
                return method.invoke(physicalConnection, args);
            } catch (InvocationTargetException ex) {
                throw ex.getCause();
            }
        }
    }
}
