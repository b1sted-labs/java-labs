package ru.basted.javalabs.lab7.controller;

import java.sql.SQLException;
import javax.naming.NamingException;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;

import ru.basted.javalabs.lab7.db.DBConnector;
import ru.basted.javalabs.lab7.db.DBInitializer;

@WebListener
public class AppContextListener implements ServletContextListener {
    @Override
    public void contextInitialized(ServletContextEvent sce) {
        System.out.println("Веб-приложение запускается...");

        try {
            DBConnector.initializeDataSource();
            DBInitializer.initialize(DBConnector.getConnection());
        } catch (NamingException ex) {
            sce.getServletContext().log("Не удалось найти DataSource по JNDI-имени", ex);
            throw new RuntimeException("Критический сбой: JNDI ресурс не найден", ex);
        } catch (SQLException ex) {
            sce.getServletContext().log("Критическая ошибка при старте контекста", ex);
            throw new RuntimeException("Запуск невозможен: нет связи с БД", ex);
        }
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        System.out.println("Веб-приложение остановлено.");
    }
}
