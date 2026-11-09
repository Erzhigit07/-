package kz.servicecenter;

import kz.servicecenter.model.RepairStatus;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseMigrationTest {
    @TempDir Path directory;

    private Database legacyDatabase() throws Exception {
        var database = new Database(directory.resolve("legacy.db"));
        try (var input = getClass().getResourceAsStream("/db/schema.sql");
             var connection = database.connect(); var statement = connection.createStatement()) {
            assertNotNull(input);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
            statement.execute("INSERT INTO clients VALUES (7, 'Клиент', '123')");
            statement.execute("INSERT INTO devices VALUES (8, 'LAPTOP', 'Lenovo', 'ThinkPad', 'SN-1')");
            statement.execute("INSERT INTO repair_orders VALUES (9, 7, 8, 'Не включается', '2026-10-14T10:30:00', 'DIAGNOSTICS')");
        }
        return database;
    }

    @Test
    void upgradesLegacyDatabaseWithoutLosingOrdersAndCanRunAgain() throws Exception {
        var database = legacyDatabase();
        database.initialize();
        database.initialize();
        var orders = new SqliteRepairOrderRepository(database);
        assertEquals(1, orders.findAll().size());
        var order = orders.findById(9).orElseThrow();
        assertEquals("Клиент", order.getClient().name());
        assertEquals(7, order.getClient().id());
        var clientService = new kz.servicecenter.service.ClientService(kz.servicecenter.security.TestSessions.admin(), new SqliteClientRepository(database), orders);
        assertEquals(order.getClient(), clientService.getClients().getFirst());
        clientService.updateClient(order.getClient(), "Клиент обновлён", "456");
        assertEquals(9, clientService.getHistory(7).getFirst().getId());
        assertEquals("Клиент обновлён", clientService.getHistory(7).getFirst().getClient().name());
        assertEquals("SN-1", order.getDevice().serialNumber());
        assertEquals("Не включается", order.getProblem());
        assertEquals(RepairStatus.DIAGNOSTICS, order.getStatus());
        assertTrue(order.getTechnician().isEmpty());
        assertTrue(new SqliteTechnicianRepository(database).findAll().isEmpty());
        try (var connection = database.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(5, rows.getInt(1));
        }
    }

    @Test
    void upgradesVersionOnePreservingTechniciansAndAssignments() throws Exception {
        var database = versionOneDatabase();
        database.initialize();
        database.initialize();
        var order = new SqliteRepairOrderRepository(database).findById(9).orElseThrow();
        assertEquals("Айдар", order.getTechnician().orElseThrow().name());
        assertTrue(order.getItems().isEmpty());
        assertEquals(new java.math.BigDecimal("0.00"), order.calculateTotal());
        assertEquals(RepairStatus.DIAGNOSTICS, order.getStatus());
    }

    private Database versionOneDatabase() throws Exception {
        var database = legacyDatabase();
        try (var input = getClass().getResourceAsStream("/db/migrations/001-technicians.sql");
             var connection = database.connect(); var statement = connection.createStatement()) {
            assertNotNull(input);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
            statement.execute("INSERT INTO technicians VALUES (10, 'Айдар', '123', 'Ноутбуки')");
            statement.execute("UPDATE repair_orders SET technician_id = 10 WHERE id = 9");
            statement.execute("PRAGMA user_version = 1");
        }
        return database;
    }

    @Test
    void rollsBackSecondMigrationOnIndexConflict() throws Exception {
        var database = versionOneDatabase();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE INDEX idx_order_items_order_id ON clients(name)");
        }
        assertThrows(StorageException.class, database::initialize);
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            try (var rows = statement.executeQuery("SELECT technician_id FROM repair_orders WHERE id = 9")) {
                assertTrue(rows.next());
                assertEquals(10, rows.getLong(1));
            }
            try (var rows = statement.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name = 'order_items'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
    }

    private Database versionTwoDatabase() throws Exception {
        var database = versionOneDatabase();
        try (var input = getClass().getResourceAsStream("/db/migrations/002-order-items.sql");
             var connection = database.connect(); var statement = connection.createStatement()) {
            assertNotNull(input);
            for (String sql : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
            statement.execute("INSERT INTO order_items VALUES (11,9,'SERVICE','Диагностика',1,150050)");
            statement.execute("INSERT INTO order_items VALUES (12,9,'PART','Память',2,250010)");
            statement.execute("PRAGMA user_version = 2");
        }
        return database;
    }

    @Test
    void upgradesVersionTwoWithoutChangingExistingRowsOrCosts() throws Exception {
        var database = versionTwoDatabase();
        var before = legacyRows(database);
        var oldOrder = new SqliteRepairOrderRepository(database).findById(9).orElseThrow();
        database.initialize();
        var reopened = new Database(directory.resolve("legacy.db"));
        reopened.initialize();
        assertEquals(5, scalar(reopened, "PRAGMA user_version"));
        assertEquals(before, legacyRows(reopened));
        var loaded = new SqliteRepairOrderRepository(reopened).findById(9).orElseThrow();
        assertEquals(oldOrder.getClient(), loaded.getClient());
        assertEquals(oldOrder.getDevice(), loaded.getDevice());
        assertEquals(oldOrder.getStatus(), loaded.getStatus());
        assertEquals(oldOrder.getTechnician(), loaded.getTechnician());
        assertEquals(oldOrder.getItems(), loaded.getItems());
        assertEquals(new java.math.BigDecimal("6500.70"), loaded.calculateTotal());
        assertEquals(0, scalar(reopened, "SELECT COUNT(*) FROM parts"));
        assertEquals(0, scalar(reopened, "SELECT COUNT(*) FROM demo_data_batches"));
        try (var connection = reopened.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
            assertFalse(rows.next());
        }
    }

    @Test
    void thirdMigrationConflictRollsBackSchemaAndVersionAndCanBeRetried() throws Exception {
        var database = versionTwoDatabase();
        var before = legacyRows(database);
        // This name conflicts with migration 003 after it has created the parts table.
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE demo_data_batches (sentinel TEXT NOT NULL)");
            statement.execute("INSERT INTO demo_data_batches VALUES ('preserve me')");
        }
        assertThrows(StorageException.class, database::initialize);
        assertEquals(2, scalar(database, "PRAGMA user_version"));
        assertEquals(before, legacyRows(database));
        assertEquals(0, scalar(database, "SELECT COUNT(*) FROM sqlite_master WHERE name='parts'"));
        assertEquals(1, scalar(database, "SELECT COUNT(*) FROM demo_data_batches WHERE sentinel='preserve me'"));
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE demo_data_batches");
        }
        database.initialize();
        assertEquals(5, scalar(database, "PRAGMA user_version"));
        assertEquals(before, legacyRows(database));
        assertEquals(0, scalar(database, "SELECT COUNT(*) FROM parts"));
    }

    @Test
    void futureVersionIsRejectedWithoutDowngradingOrChangingData() throws Exception {
        var database = versionTwoDatabase();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE future_feature (value TEXT)");
            statement.execute("INSERT INTO future_feature VALUES ('future data')");
            statement.execute("PRAGMA user_version = 6");
        }
        var before = legacyRows(database);
        assertThrows(StorageException.class, database::initialize);
        assertEquals(6, scalar(database, "PRAGMA user_version"));
        assertEquals(before, legacyRows(database));
        assertEquals(1, scalar(database, "SELECT COUNT(*) FROM future_feature WHERE value='future data'"));
        assertEquals(0, scalar(database, "SELECT COUNT(*) FROM sqlite_master WHERE name IN ('parts','demo_data_batches')"));
    }

    private static long scalar(Database database, String sql) throws Exception {
        try (var connection = database.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static java.util.Map<String, java.util.List<java.util.List<Object>>> legacyRows(Database database) throws Exception {
        var result = new java.util.LinkedHashMap<String, java.util.List<java.util.List<Object>>>();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : java.util.List.of("clients", "devices", "repair_orders", "technicians", "order_items")) {
                var contents = new java.util.ArrayList<java.util.List<Object>>();
                try (var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY id")) {
                    while (rows.next()) {
                        var values = new java.util.ArrayList<Object>();
                        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) values.add(rows.getObject(i));
                        contents.add(values);
                    }
                }
                result.put(table, contents);
            }
        }
        return result;
    }

    @Test
    void failedMigrationDoesNotAdvanceVersionOrLoseData() throws Exception {
        var database = legacyDatabase();
        // Конфликт на ALTER TABLE после CREATE TABLE проверяет откат всей миграции.
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE repair_orders ADD COLUMN technician_id INTEGER");
        }
        assertThrows(StorageException.class, database::initialize);
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
            try (var rows = statement.executeQuery("SELECT COUNT(*) FROM repair_orders WHERE id = 9")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
            try (var rows = statement.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name = 'technicians'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
    }
}
