package ru.basted.javalabs.lab7.db;

import java.sql.Connection;
import java.sql.SQLException;
import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

public final class DBConnector {
    private static final String JNDI_LOOKUP_NAME = "java:/comp/env/jdbc/MyDB";

    private static volatile DataSource dataSource;

    private DBConnector() {
        throw new UnsupportedOperationException("ConnectorDB — утилитный класс, создавать его экземпляры нельзя");
    }

    public static synchronized void initializeDataSource() throws NamingException {
        if (dataSource != null) {
            return;
        }

        Context initContext = new InitialContext();
        dataSource = (DataSource) initContext.lookup(JNDI_LOOKUP_NAME);
    }

    public static Connection getConnection() throws SQLException {
        if (dataSource == null) {
            throw new IllegalStateException("Пул соединений не инициализирован! Проверьте AppContextListener.");
        }

        return dataSource.getConnection();
    }
}
