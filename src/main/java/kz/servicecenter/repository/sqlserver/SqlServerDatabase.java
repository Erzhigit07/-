package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.repository.StorageException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * SQL Server 2016+; initializes only an explicitly selected, existing application database.
 * Timeout overrides belong in Properties (the JDBC driver gives these precedence over URL
 * properties): loginTimeout=15 seconds, socketTimeout=60000 milliseconds, queryTimeout=30
 * seconds and cancelQueryTimeout=5 seconds by default. Lock waits are bounded at 15000 ms.
 * Initial schema creation requires an owner; an already provisioned repair_app user may
 * validate version 3 on later starts. Upgrading older schemas requires the schema owner.
 */
public final class SqlServerDatabase {
    private static final int VERSION = 3;
    private static final String APPLICATION = "kz.servicecenter";
    private static final Set<String> SYSTEM_DATABASES = Set.of("master", "tempdb", "model", "msdb");
    private final String jdbcUrl;
    private final Properties properties = new Properties();

    public SqlServerDatabase(String jdbcUrl, Properties properties) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:sqlserver://")) {
            throw new IllegalArgumentException("Укажите JDBC URL SQL Server.");
        }
        this.jdbcUrl = jdbcUrl;
        Objects.requireNonNull(properties, "properties");
        // Copy inherited defaults as well; do not retain mutable caller credentials.
        for (String key : properties.stringPropertyNames()) this.properties.setProperty(key, properties.getProperty(key));
        defaultProperty("loginTimeout", "15");
        defaultProperty("socketTimeout", "60000");
        defaultProperty("queryTimeout", "30");
        defaultProperty("cancelQueryTimeout", "5");
        defaultProperty("applicationName", "ServiceCenter");
    }

    private void defaultProperty(String key, String value) {
        if (properties.stringPropertyNames().stream().noneMatch(name -> name.equalsIgnoreCase(key))) properties.setProperty(key, value);
    }

    public Connection connect() throws SQLException {
        // Delegate brace escaping, aliases and precedence to the JDBC driver's URL parser.
        // Property inspection does not open a server connection. Never log URL/properties.
        String selectedDatabase = null;
        var driver = DriverManager.getDriver(jdbcUrl);
        for (var property : driver.getPropertyInfo(jdbcUrl, properties)) {
            if ("databaseName".equalsIgnoreCase(property.name)) selectedDatabase = property.value;
        }
        if (selectedDatabase == null || selectedDatabase.isBlank()
                || SYSTEM_DATABASES.contains(selectedDatabase.toLowerCase(Locale.ROOT))) {
            throw new SQLException("Явно укажите существующую проектную БД в databaseName; системные БД недопустимы.");
        }
        Connection connection = DriverManager.getConnection(jdbcUrl, properties);
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(30);
            try (var rows = statement.executeQuery("SELECT DB_NAME(), DB_ID()")) {
                if (!rows.next() || rows.getInt(2) <= 4 || !selectedDatabase.equalsIgnoreCase(rows.getString(1))) {
                    throw new SQLException("Соединение открыто не с выбранной проектной БД.");
                }
            }
            statement.execute("SET XACT_ABORT ON; SET LOCK_TIMEOUT 15000; SET ANSI_NULLS ON; SET QUOTED_IDENTIFIER ON;");
            return connection;
        } catch (SQLException | RuntimeException e) {
            try { connection.close(); } catch (SQLException closeError) { e.addSuppressed(closeError); }
            throw e;
        }
    }

    public void initialize() {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                // The JDBC driver enables IMPLICIT_TRANSACTIONS. A manual BEGIN can
                // nest transactions and leave schema changes uncommitted after commit().
                connection.setSavepoint();
                execute(connection, """
                        DECLARE @result int;
                        EXEC @result = sys.sp_getapplock
                            @Resource = N'kz.servicecenter.schema', @LockMode = 'Exclusive',
                            @LockOwner = 'Transaction', @LockTimeout = 15000, @DbPrincipal = 'public';
                        IF @result < 0 THROW 51000, N'Не удалось заблокировать обновление схемы. Повторите запуск.', 1;
                        """);
                if (!hasVersionTable(connection)) {
                    rejectUnversionedSchema(connection);
                    executeScript(connection, "/db/sqlserver/001-schema.sql");
                    executeScript(connection, "/db/sqlserver/002-views.sql");
                    executeScript(connection, "/db/sqlserver/003-procedures.sql");
                    executeScript(connection, "/db/sqlserver/004-user-accounts.sql");
                    executeScript(connection, "/db/sqlserver/005-part-categories.sql");
                    try (var query = connection.prepareStatement("INSERT INTO dbo.schema_version(singleton_id, application, version) VALUES (1, ?, ?)")) {
                        query.setString(1, APPLICATION);
                        query.setInt(2, VERSION);
                        query.executeUpdate();
                    }
                } else {
                    int version;
                    try (var statement = connection.createStatement();
                         var rows = statement.executeQuery("SELECT singleton_id, application, version FROM dbo.schema_version")) {
                        if (!rows.next() || rows.getInt(1) != 1 || !APPLICATION.equals(rows.getString(2))
                                || rows.getInt(3) < 1 || rows.getInt(3) > VERSION) {
                            throw new SQLException("Неподдерживаемая версия или чужой маркер схемы SQL Server.");
                        }
                        version = rows.getInt(3);
                        if (rows.next()) throw new SQLException("Некорректный маркер версии схемы SQL Server.");
                    }
                    if (version < 2) {
                        executeScript(connection, "/db/sqlserver/004-user-accounts.sql");
                        execute(connection, "UPDATE dbo.schema_version SET version=2 WHERE singleton_id=1");
                    }
                    if (version < 3) {
                        executeScript(connection, "/db/sqlserver/005-part-categories.sql");
                        execute(connection, "UPDATE dbo.schema_version SET version=3 WHERE singleton_id=1");
                    }
                }
                verifyObjects(connection);
                connection.commit();
            } catch (IOException | SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rollbackError) { e.addSuppressed(rollbackError); }
                throw e;
            }
        } catch (IOException | SQLException e) {
            throw new StorageException("Не удалось подготовить проектную БД SQL Server. Для обновления старой схемы "
                    + "запустите tools/Initialize-LocalSqlServer.ps1 от владельца проектной БД.", e);
        }
    }

    private boolean hasVersionTable(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT OBJECT_ID(N'dbo.schema_version', N'U')")) {
            return rows.next() && rows.getObject(1) != null;
        }
    }

    private void rejectUnversionedSchema(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT TOP (1) name FROM sys.objects
                WHERE is_ms_shipped = 0 AND name IN
                    (N'schema_version', N'user_accounts', N'clients', N'technicians', N'devices', N'repair_orders',
                     N'order_items', N'parts', N'demo_data_batches', N'v_order_totals', N'v_technician_workload',
                     N'usp_create_order', N'usp_assign_technician', N'usp_add_item')
                """)) {
            if (rows.next()) throw new SQLException("Обнаружены существующие объекты без маркера версии. Чужая схема не будет изменена.");
        }
    }

    private void verifyObjects(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT required.name FROM (VALUES
                    (N'user_accounts', N'U'), (N'clients', N'U'), (N'technicians', N'U'), (N'devices', N'U'),
                    (N'repair_orders', N'U'), (N'order_items', N'U'), (N'parts', N'U'),
                    (N'demo_data_batches', N'U'), (N'v_order_totals', N'V'), (N'v_technician_workload', N'V'),
                    (N'usp_create_order', N'P'), (N'usp_assign_technician', N'P'), (N'usp_add_item', N'P')
                ) required(name, type)
                WHERE OBJECT_ID(N'dbo.' + required.name, required.type) IS NULL
                """)) {
            if (rows.next()) throw new SQLException("Схема SQL Server неполна: отсутствует обязательный объект " + rows.getString(1) + ".");
        }
        try (var statement = connection.createStatement();
             var ignored = statement.executeQuery("SELECT TOP (0) category FROM dbo.parts")) {
            // Validate the current catalog column even when no migration is needed.
        }
    }

    private void executeScript(Connection connection, String resource) throws IOException, SQLException {
        try (var input = SqlServerDatabase.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Не найден ресурс " + resource);
            String script = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            // GO is a client-side batch delimiter. Procedure bodies must not be split at semicolons.
            for (String batch : script.split("(?im)^[\\t ]*GO[\\t ]*(?:--[^\\r\\n]*)?\\r?$")) {
                if (!batch.isBlank()) execute(connection, batch);
            }
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(30);
            statement.execute(sql);
            // SQL Server can report an error after an earlier statement's update count.
            // Consume the complete batch before committing the schema version.
            while (statement.getMoreResults(java.sql.Statement.CLOSE_CURRENT_RESULT)
                    || statement.getUpdateCount() != -1) { }
        }
    }
}
