package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlserver.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in only. Never creates a database, login, or server service. */
@ResourceLock("servicecenter-sqlserver-integration-database")
abstract class SqlServerIntegrationSupport {
    private static final Pattern DATABASE_NAME = Pattern.compile(
            "(?i)(?:^|;)databaseName\\s*=\\s*(RepairServiceCenter_Test_[A-Za-z0-9_]+)\\s*(?:;|$)");
    private String url;
    private String expectedDatabase;
    private Properties properties;
    private boolean ready;
    protected SqlServerDatabase database;
    protected SqlServerClientRepository clients;
    protected SqlServerTechnicianRepository technicians;
    protected SqlServerPartRepository parts;
    protected SqlServerRepairOrderRepository orders;
    protected RepairOrderService service;

    @BeforeEach
    void connectOnlyToExplicitTestDatabase() throws SQLException {
        url = System.getProperty("servicecenter.sqlserver.test.url");
        if (url == null || url.isBlank()) url = System.getenv("SERVICECENTER_SQLSERVER_TEST_URL");
        assumeTrue(url != null && !url.isBlank(),
                "Real SQL Server integration is disabled: set servicecenter.sqlserver.test.url or SERVICECENTER_SQLSERVER_TEST_URL");
        assertTrue(url.startsWith("jdbc:sqlserver:"), "Only a SQL Server JDBC test URL is accepted");
        var match = DATABASE_NAME.matcher(url);
        assertTrue(match.find(), "Explicit databaseName=RepairServiceCenter_Test_<suffix> is required; no writes attempted");
        expectedDatabase = match.group(1);
        assertFalse(match.find(), "Duplicate databaseName properties are not accepted");
        properties = new Properties();
        setCredential("SERVICECENTER_SQLSERVER_TEST_USER", "user");
        setCredential("SERVICECENTER_SQLSERVER_TEST_PASSWORD", "password");
        // Read-only check before even constructing/initializing the application database.
        try (var connection = DriverManager.getConnection(url, properties)) { assertSafeDatabase(connection); }
        database = new SqlServerDatabase(url, properties);
        initializeChecked();
        clearRows();
        clients = new SqlServerClientRepository(database);
        technicians = new SqlServerTechnicianRepository(database);
        parts = new SqlServerPartRepository(database);
        orders = new SqlServerRepairOrderRepository(database);
        service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, technicians);
        ready = true;
    }

    private void setCredential(String variable, String key) {
        String value = System.getenv(variable);
        if (value != null && !value.isBlank()) properties.setProperty(key, value);
    }

    private void assertSafeDatabase(Connection connection) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT DB_NAME()")) {
            assertTrue(rows.next());
            String actual = rows.getString(1);
            assertTrue(actual != null && actual.startsWith("RepairServiceCenter_Test_"),
                    "Refusing to mutate a database outside the dedicated test namespace");
            assertEquals(expectedDatabase, actual, "Connected database does not match the explicit test database");
        }
    }

    protected Connection checkedConnection() throws SQLException {
        Connection connection = database.connect();
        try {
            assertSafeDatabase(connection);
            return connection;
        } catch (SQLException | RuntimeException | AssertionError error) {
            connection.close();
            throw error;
        }
    }

    protected void initializeChecked() throws SQLException {
        try (var ignored = checkedConnection()) { database.initialize(); }
    }

    @AfterEach
    void cleanTestRows() throws SQLException {
        if (ready) clearRows();
    }

    private void clearRows() throws SQLException {
        try (var connection = checkedConnection(); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try {
                for (String table : List.of("user_accounts", "order_items", "repair_orders", "devices", "clients", "technicians", "parts", "demo_data_batches")) {
                    statement.executeUpdate("DELETE FROM dbo." + table);
                }
                connection.commit();
            } catch (SQLException error) {
                connection.rollback();
                throw error;
            }
        }
    }

    protected void executeChecked(String sql) throws SQLException {
        try (var connection = checkedConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
            while (statement.getMoreResults(java.sql.Statement.CLOSE_CURRENT_RESULT)
                    || statement.getUpdateCount() != -1) { }
        }
    }

    protected Map<String, List<List<Object>>> snapshot() throws SQLException {
        var result = new LinkedHashMap<String, List<List<Object>>>();
        try (var connection = checkedConnection(); var statement = connection.createStatement()) {
            for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items", "parts", "demo_data_batches")) {
                List<List<Object>> contents = new ArrayList<>();
                try (var rows = statement.executeQuery("SELECT * FROM dbo." + table + " ORDER BY 1")) {
                    while (rows.next()) {
                        List<Object> values = new ArrayList<>();
                        for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++) values.add(rows.getObject(column));
                        contents.add(values);
                    }
                }
                result.put(table, contents);
            }
        }
        return result;
    }

    protected RepairOrder populatedOrder(Client client, String serial) {
        var order = service.createOrder(client, new Device(DeviceType.LAPTOP, "Lenovo", "T14", serial), "Не включается: " + serial);
        service.addItem(order.getId(), ItemType.SERVICE, "Диагностика 'ПК'", 1, new BigDecimal("1500.50"));
        service.addItem(order.getId(), ItemType.PART, "Память", 2, new BigDecimal("2500.10"));
        return service.getOrder(order.getId());
    }

    protected void closeOrder(long id, RepairStatus terminal) {
        if (terminal == RepairStatus.ISSUED) {
            for (var status : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY)) service.changeStatus(id, status);
        }
        service.changeStatus(id, terminal);
    }

    protected static void assertOrder(RepairOrder expected, RepairOrder actual, Client currentClient) {
        assertAll("order " + expected.getId(),
                () -> assertEquals(expected.getId(), actual.getId()),
                () -> assertEquals(currentClient, actual.getClient()),
                () -> assertEquals(expected.getDevice(), actual.getDevice()),
                () -> assertEquals(expected.getProblem(), actual.getProblem()),
                () -> assertEquals(expected.getCreatedAt(), actual.getCreatedAt()),
                () -> assertEquals(expected.getStatus(), actual.getStatus()),
                () -> assertEquals(expected.getTechnician(), actual.getTechnician()),
                () -> assertEquals(expected.getItems(), actual.getItems()),
                () -> assertEquals(expected.calculateTotal(), actual.calculateTotal()));
    }
}
