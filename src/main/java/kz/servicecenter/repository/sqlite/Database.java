package kz.servicecenter.repository.sqlite;

import kz.servicecenter.repository.StorageException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class Database {
    private final String url;

    public Database(Path file) {
        Path absolute = file.toAbsolutePath();
        try {
            Files.createDirectories(absolute.getParent());
        } catch (IOException e) {
            throw new StorageException("Не удалось создать папку базы данных.", e);
        }
        url = "jdbc:sqlite:" + absolute;
    }

    public Connection connect() throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 3000");
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    public void initialize() {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                int version;
                try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
                    if (!rows.next()) throw new SQLException("Не удалось определить версию базы данных.");
                    version = rows.getInt(1);
                }
                if (version > 5) throw new SQLException("Версия базы данных новее версии приложения.");
                executeScript(connection, "/db/schema.sql");
                if (version == 0) {
                    executeScript(connection, "/db/migrations/001-technicians.sql");
                }
                if (version < 2) executeScript(connection, "/db/migrations/002-order-items.sql");
                if (version < 3) executeScript(connection, "/db/migrations/003-parts.sql");
                if (version < 4) executeScript(connection, "/db/migrations/004-user-accounts.sql");
                if (version < 5) executeScript(connection, "/db/migrations/005-part-categories.sql");
                try (var statement = connection.createStatement()) {
                    statement.execute("PRAGMA user_version = 5");
                }
                connection.commit();
            } catch (IOException | SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (IOException | SQLException e) {
            throw new StorageException("Не удалось подготовить базу данных.", e);
        }
    }

    private void executeScript(Connection connection, String resource) throws IOException, SQLException {
        try (var input = Database.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Не найден " + resource);
            String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            try (var statement = connection.createStatement()) {
                for (String sql : script.split(";")) {
                    if (!sql.isBlank()) statement.execute(sql);
                }
            }
        }
    }
}
