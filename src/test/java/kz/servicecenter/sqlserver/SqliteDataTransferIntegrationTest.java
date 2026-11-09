package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlserver.SqliteDataTransfer;
import kz.servicecenter.repository.sqlserver.SqlServerPartRepository;
import kz.servicecenter.repository.sqlite.Database;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SqliteDataTransferIntegrationTest extends SqlServerIntegrationSupport {
    @TempDir Path directory;
    private static final long CLIENT_ID = 3_000_000_007L;
    private static final long ORDER_ID = 3_000_000_009L;
    private static final long PART_ID = 3_000_000_013L;
    private static final long DELETED_ITEM_ID = 3_999_999_999L;

    @Test
    void transfersUserAccountsWithHashesAndProfileLinks() throws Exception {
        Path source = sourceDatabase();
        try (var connection = new Database(source).connect(); var query = connection.createStatement()) {
            query.execute("UPDATE parts SET category='MEMORY'");
        }
        var accountRepository = new kz.servicecenter.repository.JdbcAccountRepository(new Database(source));
        var sourceAuth = new kz.servicecenter.security.AuthService(accountRepository);
        char[] password = "Account transfer passphrase!".toCharArray();
        sourceAuth.register("transfer_user", password, "Account owner", "12345");
        new kz.servicecenter.security.AdminBootstrapService(accountRepository).create("transfer_admin", password);
        var expected = sourceAuth.login("transfer_user", password).account();
        sourceAuth.logout();
        var transfer = new SqliteDataTransfer(database);
        var prepared = SqliteDataTransfer.prepare(source);
        assertEquals(2, prepared.rowCounts().get("user_accounts"));
        assertTrue(transfer.transfer(prepared).transferred());
        assertEquals(PartCategory.MEMORY, parts.findById(PART_ID).orElseThrow().category());
        var destinationAuth = new kz.servicecenter.security.AuthService(new kz.servicecenter.repository.JdbcAccountRepository(database));
        assertEquals(expected, destinationAuth.login("transfer_user", password).account());
        assertEquals("Account owner", clients.findById(expected.clientId()).orElseThrow().name());
        assertEquals(kz.servicecenter.security.Role.ADMIN, destinationAuth.login("transfer_admin", password).account().role());
        assertFalse(transfer.transfer(prepared).transferred());
    }

    @Test
    void acceptsOldVersionThreeAndKeepsItsFingerprintStableAfterEmptyAccountsMigration() throws Exception {
        Path source = sourceDatabase();
        var sqlite = new Database(source);
        var current = SqliteDataTransfer.prepare(source);
        try (var connection = sqlite.connect(); var query = connection.createStatement()) {
            query.execute("DROP TABLE user_accounts");
            query.execute("PRAGMA user_version=3");
            query.execute("DROP INDEX idx_parts_category");
            query.execute("ALTER TABLE parts DROP COLUMN category");
        }
        var old = SqliteDataTransfer.prepare(source);
        assertEquals(current.contentSha256(), old.contentSha256());
        assertEquals(0, old.rowCounts().get("user_accounts"));
        assertTrue(new SqliteDataTransfer(database).transfer(old).transferred());
    }

    @Test
    void transfersExactRowsBigintIdsAndDeletedItemHighWaterMarkWithoutChangingSource() throws Exception {
        Path source = sourceDatabase();
        byte[] originalFile = Files.readAllBytes(source);
        var expected = sourceRows(source);
        var prepared = SqliteDataTransfer.prepare(source);
        assertTrue(Files.isRegularFile(prepared.backupFile()));
        assertNotEquals(source.toRealPath(), prepared.backupFile().toRealPath());
        assertEquals(source.toRealPath(), prepared.sourceFile());
        assertEquals(DELETED_ITEM_ID, prepared.identityHighWaterMarks().get("order_items").longValue());
        expected.forEach((table, rows) -> assertEquals(rows.size(), prepared.rowCounts().get(table).intValue(), table));

        var result = new SqliteDataTransfer(database).transfer(prepared);
        assertTrue(result.transferred());
        assertTrue(result.sourceMatchesCompletedTransfer());
        assertEquals(prepared.completionMarker(), result.completionMarker());
        assertEquals(prepared.contentSha256(), result.contentSha256());
        assertEquals(prepared.rowCounts(), result.sourceRowCounts());
        var actual = canonical(snapshot());
        for (String table : expected.keySet()) {
            if (table.equals("demo_data_batches")) {
                assertTrue(actual.get(table).containsAll(expected.get(table)));
                assertEquals(expected.get(table).size() + 1, actual.get(table).size());
            } else assertEquals(expected.get(table), actual.get(table), table);
        }
        assertEquals(new BigDecimal("6500.70"), orders.findById(ORDER_ID).orElseThrow().calculateTotal());
        assertEquals(CLIENT_ID, orders.findById(ORDER_ID).orElseThrow().getClient().id());
        assertEquals(RepairStatus.ISSUED, orders.findById(ORDER_ID).orElseThrow().getStatus());
        assertArrayEquals(originalFile, Files.readAllBytes(source), "Transfer must not write to the SQLite source");
        assertEquals(expected, sourceRows(prepared.backupFile()));

        var newOrder = service.createOrder(clients.findById(CLIENT_ID).orElseThrow(),
                new Device(DeviceType.DESKTOP, "Brand", "Model", "NEW"), "After transfer");
        assertTrue(newOrder.getId() > ORDER_ID + 20);
        service.addItem(newOrder.getId(), ItemType.SERVICE, "New item", 1, BigDecimal.ONE);
        assertTrue(orders.findById(newOrder.getId()).orElseThrow().getItems().getFirst().id() > DELETED_ITEM_ID,
                "Deleted SQLite AUTOINCREMENT identifiers must not be reused");
        assertTrue(parts.insert(new Part(0, "NEW / #2", "New part", BigDecimal.ONE)).id() > PART_ID);
    }

    @Test
    void populatedDestinationIsRejectedWithoutMergingOrOverwriting() throws Exception {
        var existing = populatedOrder(new Client("Destination client", "999"), "DESTINATION");
        var before = snapshot();
        var prepared = SqliteDataTransfer.prepare(sourceDatabase());
        assertThrows(SqliteDataTransfer.TransferValidationException.class,
                () -> new SqliteDataTransfer(database).transfer(prepared));
        assertEquals(before, snapshot());
        assertOrder(existing, orders.findById(existing.getId()).orElseThrow(), existing.getClient());
    }

    @Test
    void repeatedTransferAfterDestinationEditsIsNoOpAndChangedSourceIsReported() throws Exception {
        Path source = sourceDatabase();
        var prepared = SqliteDataTransfer.prepare(source);
        var transfer = new SqliteDataTransfer(database);
        var first = transfer.transfer(prepared);
        var part = parts.findById(PART_ID).orElseThrow();
        parts.update(part, new Part(part.id(), "EDITED / #1", "Destination edit", new BigDecimal("7.25")));
        var before = snapshot();
        initializeChecked();
        var same = new SqliteDataTransfer(database).transfer(SqliteDataTransfer.prepare(source));
        assertFalse(same.transferred());
        assertTrue(same.sourceMatchesCompletedTransfer());
        assertEquals(first.completionMarker(), same.completionMarker());
        assertEquals(before, snapshot());

        // Only the generated @TempDir fixture is edited, never the user's SQLite database.
        try (var connection = new Database(source).connect(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE parts SET name='Source changed' WHERE id=" + PART_ID);
        }
        var changed = new SqliteDataTransfer(database).transfer(SqliteDataTransfer.prepare(source));
        assertFalse(changed.transferred());
        assertFalse(changed.sourceMatchesCompletedTransfer());
        assertEquals(first.completionMarker(), changed.completionMarker());
        assertEquals(before, snapshot(), "A changed source must not be merged into a completed transfer");
    }

    @Test
    void triggerFailureRollsBackAllCopiedTablesAndCompletionMarkerThenRetrySucceeds() throws Exception {
        var prepared = SqliteDataTransfer.prepare(sourceDatabase());
        var before = snapshot();
        executeChecked("CREATE TRIGGER dbo.qa_fail_sqlite_transfer ON dbo.order_items AFTER INSERT AS BEGIN "
                + "SET NOCOUNT ON; IF EXISTS(SELECT 1 FROM inserted WHERE type=N'PART') "
                + "BEGIN ;THROW 51004, 'qa_sqlite_transfer_failure', 1; END; END");
        try {
            var failure = assertThrows(SQLException.class, () -> new SqliteDataTransfer(database).transfer(prepared));
            var messages = new StringBuilder();
            for (var error = failure; error != null; error = error.getNextException()) messages.append(error.getMessage()).append('\n');
            assertTrue(messages.toString().contains("qa_sqlite_transfer_failure"), messages.toString());
            assertEquals(before, snapshot(), "Partial table copies and all source/completion markers must roll back");
        } finally {
            executeChecked("DROP TRIGGER dbo.qa_fail_sqlite_transfer");
        }
        assertTrue(new SqliteDataTransfer(database).transfer(prepared).transferred());
        assertEquals(new BigDecimal("6500.70"), orders.findById(ORDER_ID).orElseThrow().calculateTotal());
        assertEquals(2, orders.findAll().size());
        // IDENTITY_INSERT must have been disabled after the failed transfer as well.
        assertTrue(new SqlServerPartRepository(database).insert(new Part(0, "AFTER-RETRY", "Part", BigDecimal.ONE)).id() > PART_ID);
    }

    @Test
    void missingSourceIsRejectedWithoutCreatingFileOrChangingDestination() throws Exception {
        Path missing = directory.resolve("does-not-exist.db");
        var before = snapshot();
        assertThrows(SqliteDataTransfer.TransferValidationException.class, () -> SqliteDataTransfer.prepare(missing));
        assertFalse(Files.exists(missing));
        assertEquals(before, snapshot());
    }

    private Path sourceDatabase() throws SQLException {
        Path source = directory.resolve("source with spaces.db");
        var sqlite = new Database(source);
        sqlite.initialize();
        try (var connection = sqlite.connect(); var statement = connection.createStatement()) {
            statement.execute("INSERT INTO clients VALUES (3000000007,'Әлібек','123'),(3000000027,'әлібек','123')");
            statement.execute("INSERT INTO technicians VALUES (3000000010,'Мастер','456','ПК')");
            statement.execute("INSERT INTO devices VALUES (3000000008,'LAPTOP','Lenovo','T14','SN-1'),(3000000028,'DESKTOP','Dell','PC','SN-2')");
            statement.execute("INSERT INTO repair_orders VALUES "
                    + "(3000000009,3000000007,3000000008,'Problem','2026-10-15T12:34:56.123456789','ISSUED',3000000010),"
                    + "(3000000029,3000000007,3000000028,'Other problem','2026-10-15T12:40:00','ACCEPTED',NULL)");
            statement.execute("INSERT INTO order_items VALUES (3000000011,3000000009,'SERVICE','Диагностика',1,150050),"
                    + "(3000000012,3000000009,'PART','Память',2,250010),"
                    + "(3999999999,3000000029,'SERVICE','Deleted item',1,1)");
            statement.execute("DELETE FROM order_items WHERE id=3999999999");
            statement.execute("INSERT INTO parts(id,sku,name,unit_price_minor) VALUES (3000000013,'RAM / #1','Память',250010)");
            statement.execute("INSERT INTO demo_data_batches VALUES ('repair-center-demo-v1','2026-10-15T12:00:00')");
        }
        return source;
    }

    private static Map<String, List<List<Object>>> sourceRows(Path source) throws SQLException {
        var result = new LinkedHashMap<String, List<List<Object>>>();
        try (var connection = new Database(source).connect(); var statement = connection.createStatement()) {
            for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items", "parts", "demo_data_batches")) {
                var contents = new ArrayList<List<Object>>();
                try (var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY 1")) {
                    while (rows.next()) {
                        var values = new ArrayList<Object>();
                        for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++) values.add(rows.getObject(column));
                        contents.add(values);
                    }
                }
                result.put(table, contents);
            }
        }
        return canonical(result);
    }

    private static Map<String, List<List<Object>>> canonical(Map<String, List<List<Object>>> values) {
        var result = new LinkedHashMap<String, List<List<Object>>>();
        values.forEach((table, rows) -> result.put(table, rows.stream().map(row -> row.stream()
                .map(value -> value instanceof Number number ? (Object) number.longValue() : value).toList()).toList()));
        return result;
    }
}
