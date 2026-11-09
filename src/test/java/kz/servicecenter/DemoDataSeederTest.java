package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class DemoDataSeederTest {
    @TempDir Path directory;

    private Database database(String filename) {
        var database = new Database(directory.resolve(filename));
        database.initialize();
        return database;
    }

    @Test
    void loadsCompleteLinkedDemoIntoEmptyDatabase() throws SQLException {
        var database = database("empty.db");
        var before = snapshot(database);
        var result = new DemoDataSeeder(database).load();
        assertTrue(result.inserted());
        assertEquals(12, result.clients());
        assertEquals(6, result.technicians());
        assertEquals(12, result.parts());
        assertEquals(18, result.orders());
        assertEquals(30, result.items());
        assertInsertedCounts(before, snapshot(database), result);
        assertEquals(18, scalar(database, "SELECT COUNT(*) FROM devices"));
        assertEquals(1, scalar(database, "SELECT COUNT(*) FROM demo_data_batches "
                + "WHERE batch_key='repair-center-demo-v1' AND length(applied_at)>0"));
        assertEquals(1, scalar(database, "SELECT COUNT(*) FROM demo_data_batches"));

        var orders = new SqliteRepairOrderRepository(database).findAll();
        assertEquals(Arrays.stream(RepairStatus.values()).collect(Collectors.toSet()),
                orders.stream().map(RepairOrder::getStatus).collect(Collectors.toSet()));
        assertTrue(orders.stream().filter(order -> order.getTechnician().isEmpty()).count() >= 2,
                "Demo should include several orders without an assigned technician");
        assertTrue(scalar(database, "SELECT COUNT(*) FROM clients c WHERE NOT EXISTS "
                + "(SELECT 1 FROM repair_orders r WHERE r.client_id=c.id)") >= 1);
        assertTrue(scalar(database, "SELECT COUNT(*) FROM (SELECT client_id FROM repair_orders "
                + "GROUP BY client_id HAVING COUNT(*)>1)") >= 1);
        assertRelationsAndCosts(database);
    }

    @Test
    void preservesExistingRowsAndReusesMatchingClientAndSkuWithoutUpdatingThem() throws SQLException {
        // Read sample identities from a separate temporary demo DB: display names are not an API.
        var reference = database("reference.db");
        new DemoDataSeeder(reference).load();
        var sampleClient = new SqliteClientRepository(reference).findAll().getFirst();
        var samplePart = new SqlitePartRepository(reference).findAll().getFirst();
        var database = database("populated.db");
        insertExistingOrder(database);
        // Use distant IDs to expose seeders that assume a blank DB or hard-code identifiers.
        try (var connection = database.connect();
             var clientQuery = connection.prepareStatement("INSERT INTO clients(id,name,phone) VALUES (900,?,?)");
             var partQuery = connection.prepareStatement("INSERT INTO parts(id,sku,name,unit_price_minor) VALUES (901,?,?,?)")) {
            clientQuery.setString(1, sampleClient.name());
            clientQuery.setString(2, sampleClient.phone());
            clientQuery.executeUpdate();
            partQuery.setString(1, samplePart.sku());
            partQuery.setString(2, "Пользовательское название, сохранить");
            partQuery.setLong(3, 12345);
            partQuery.executeUpdate();
        }
        var before = snapshot(database);
        var result = new DemoDataSeeder(database).load();
        var after = snapshot(database);
        assertTrue(result.inserted());
        assertEquals(11, result.clients());
        assertEquals(11, result.parts());
        assertEquals(6, result.technicians());
        assertEquals(18, result.orders());
        assertTrue(result.items() >= 30);
        assertInsertedCounts(before, after, result);
        before.forEach((table, rows) -> assertTrue(after.get(table).containsAll(rows),
                "Seeder must preserve existing rows of " + table));
        assertEquals(new Client(900, sampleClient.name(), sampleClient.phone()),
                new SqliteClientRepository(database).findById(900).orElseThrow());
        assertEquals(new Part(901, samplePart.sku(), "Пользовательское название, сохранить", new BigDecimal("123.45")),
                new SqlitePartRepository(database).findById(901).orElseThrow());
        assertRelationsAndCosts(database);
    }

    @Test
    void maximumPriceForExistingDemoSkuSplitsQuantityWithoutChangingCatalog() throws SQLException {
        var database = database("maximum-price.db");
        var maximumPrice = new BigDecimal("92233720368547758.07");
        var original = new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(database)).addPart(
                "DEMO-RAM-DDR4-8", "Пользовательская память по предельной цене", maximumPrice);
        var before = snapshot(database);

        var result = new DemoDataSeeder(database).load();
        assertTrue(result.inserted());
        assertEquals(11, result.parts(), "The existing SKU must be reused");
        assertEquals(31, result.items(), "Splitting the two-unit position adds exactly one row to the 30-row demo");
        var reopened = new Database(directory.resolve("maximum-price.db"));
        assertEquals(original, new SqlitePartRepository(reopened).findById(original.id()).orElseThrow());
        assertInsertedCounts(before, snapshot(reopened), result);

        var matchingOrders = new SqliteRepairOrderRepository(reopened).findAll().stream()
                .filter(order -> order.getItems().stream().anyMatch(item ->
                        item.type() == ItemType.PART && item.name().equals(original.name())))
                .toList();
        assertEquals(1, matchingOrders.size(), "Both units must remain in the same demo order");
        var positions = matchingOrders.getFirst().getItems().stream()
                .filter(item -> item.type() == ItemType.PART && item.name().equals(original.name())).toList();
        assertEquals(2, positions.size());
        assertEquals(2, positions.stream().mapToInt(OrderItem::quantity).sum());
        for (var position : positions) {
            assertEquals(1, position.quantity());
            assertEquals(maximumPrice, position.unitPrice());
            assertEquals(Long.MAX_VALUE, Money.toMinorUnits(position.calculateTotal()),
                    "Each individual position must fit exactly in SQLite INTEGER");
        }
        assertEquals(new BigDecimal("184467440737095516.14"),
                matchingOrders.getFirst().calculatePartsTotal());
        assertRelationsAndCosts(reopened);
    }

    @Test
    void markerMakesReloadANoOpAfterReopeningAndEditingDemoData() throws SQLException {
        var database = database("repeat.db");
        new DemoDataSeeder(database).load();
        var clients = new SqliteClientRepository(database);
        var orders = new SqliteRepairOrderRepository(database);
        var client = clients.findAll().getFirst();
        new ClientService(kz.servicecenter.security.TestSessions.admin(), clients, orders).updateClient(client, "Переименованный демоклиент", "NEW-PHONE");
        var parts = new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(database));
        var part = parts.getParts().getFirst();
        parts.updatePart(part, "USER-EDITED-SKU", "Изменённая деталь", new BigDecimal("765.43"));
        var open = orders.findAll().stream().filter(order -> order.getStatus() == RepairStatus.ACCEPTED).findFirst().orElseThrow();
        var orderService = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, new SqliteTechnicianRepository(database));
        orderService.addItem(open.getId(), ItemType.SERVICE, "Работа после загрузки", 1, new BigDecimal("3.21"));
        orderService.changeStatus(open.getId(), RepairStatus.CANCELLED);
        var edited = snapshot(database);

        var reopened = new Database(directory.resolve("repeat.db"));
        reopened.initialize();
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = new DemoDataSeeder(reopened).load();
            assertEquals(new DemoDataSeeder.SeedResult(false, 0, 0, 0, 0, 0), result);
            assertEquals(edited, snapshot(reopened), "A repeated load must not restore renamed or edited demo records");
        }
        assertRelationsAndCosts(reopened);
    }

    @ParameterizedTest(name = "rollback with pre-existing rows = {0}")
    @ValueSource(booleans = {false, true})
    void sqlFailureRollsBackWholeBatchAndMarkerAndAllowsRetry(boolean populated) throws SQLException {
        var database = database("rollback.db");
        if (populated) insertExistingOrder(database);
        var before = snapshot(database);
        int previousItems = before.get("order_items").size();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            // Fail after at least one newly inserted item, not before the batch has done work.
            statement.execute("CREATE TRIGGER qa_fail_demo BEFORE INSERT ON order_items "
                    + "WHEN (SELECT COUNT(*) FROM order_items)>" + previousItems
                    + " BEGIN SELECT RAISE(ABORT,'qa_demo_failure'); END");
        }
        var error = assertThrows(StorageException.class, () -> new DemoDataSeeder(database).load());
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().contains("qa_demo_failure"), cause.getMessage());
        var reopened = new Database(directory.resolve("rollback.db"));
        assertEquals(before, snapshot(reopened), "Failed batch must roll back data and its marker together");
        assertEquals(0, scalar(reopened, "SELECT COUNT(*) FROM demo_data_batches"));
        try (var connection = reopened.connect(); var statement = connection.createStatement()) {
            statement.execute("DROP TRIGGER qa_fail_demo");
        }
        var result = new DemoDataSeeder(reopened).load();
        assertTrue(result.inserted(), "A failed load must remain retryable");
        assertEquals(12, result.clients());
        assertEquals(6, result.technicians());
        assertEquals(12, result.parts());
        assertEquals(18, result.orders());
        assertTrue(result.items() >= 30);
        var after = snapshot(reopened);
        assertInsertedCounts(before, after, result);
        before.forEach((table, rows) -> assertTrue(after.get(table).containsAll(rows), table));
        assertRelationsAndCosts(reopened);
    }

    private static void insertExistingOrder(Database database) {
        var technicians = new SqliteTechnicianRepository(database);
        var master = technicians.insert(new Technician(0, "QA existing master", "qa-phone", "QA"));
        var service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), new SqliteRepairOrderRepository(database), technicians);
        var order = service.createOrder(new Client("QA existing client", "qa-phone"),
                new Device(DeviceType.DESKTOP, "QA", "Custom", "QA-existing-serial"), "Existing problem");
        service.assignTechnician(order.getId(), master.id());
        service.addItem(order.getId(), ItemType.SERVICE, "Existing service", 2, new BigDecimal("17.35"));
        service.changeStatus(order.getId(), RepairStatus.CANCELLED);
        new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(database)).addPart("QA-EXISTING-UNIQUE", "Existing part", new BigDecimal("7.89"));
    }

    private static void assertInsertedCounts(Map<String, List<List<Object>>> before,
                                            Map<String, List<List<Object>>> after, DemoDataSeeder.SeedResult result) {
        assertEquals(after.get("clients").size() - before.get("clients").size(), result.clients());
        assertEquals(after.get("technicians").size() - before.get("technicians").size(), result.technicians());
        assertEquals(after.get("parts").size() - before.get("parts").size(), result.parts());
        assertEquals(after.get("repair_orders").size() - before.get("repair_orders").size(), result.orders());
        assertEquals(after.get("order_items").size() - before.get("order_items").size(), result.items());
    }

    private static void assertRelationsAndCosts(Database database) throws SQLException {
        try (var connection = database.connect(); var statement = connection.createStatement();
             var violations = statement.executeQuery("PRAGMA foreign_key_check")) {
            assertFalse(violations.next(), "All references must point to existing rows");
        }
        var orders = new SqliteRepairOrderRepository(database).findAll();
        assertEquals(scalar(database, "SELECT COUNT(*) FROM repair_orders"), orders.size());
        assertEquals(scalar(database, "SELECT COUNT(*) FROM order_items"),
                orders.stream().mapToLong(order -> order.getItems().size()).sum());
        try (var connection = database.connect(); var query = connection.prepareStatement(
                "SELECT quantity,unit_price_minor FROM order_items WHERE order_id=?")) {
            for (var order : orders) {
                query.setLong(1, order.getId());
                try (var rows = query.executeQuery()) {
                    // The order total may exceed SQLite INTEGER even when every position fits.
                    BigDecimal expectedMinor = BigDecimal.ZERO;
                    while (rows.next()) {
                        expectedMinor = expectedMinor.add(BigDecimal.valueOf(rows.getLong(1))
                                .multiply(BigDecimal.valueOf(rows.getLong(2))));
                    }
                    assertEquals(expectedMinor.movePointLeft(2), order.calculateTotal(), "Order " + order.getId());
                }
            }
        }
    }

    private static long scalar(Database database, String sql) throws SQLException {
        try (var connection = database.connect(); var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static Map<String, List<List<Object>>> snapshot(Database database) throws SQLException {
        Map<String, List<List<Object>>> result = new LinkedHashMap<>();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items", "parts", "demo_data_batches")) {
                List<List<Object>> contents = new ArrayList<>();
                try (var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY 1")) {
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
}
