package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.DemoDataSeeder.SeedResult;
import kz.servicecenter.repository.sqlserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerDemoDataIntegrationTest extends SqlServerIntegrationSupport {
    @Test
    void emptyDatabaseReceivesCompleteLinkedDemoAndOneMarker() throws Exception {
        var before = snapshot();
        var result = new SqlServerDemoDataSeeder(database).load();
        assertEquals(new SeedResult(true, 12, 6, 12, 18, 30), result);
        assertCounts(before, snapshot(), result);
        assertEquals(18, scalar("SELECT COUNT_BIG(*) FROM dbo.devices"));
        assertMarker();
        var loaded = orders.findAll();
        assertEquals(Arrays.stream(RepairStatus.values()).collect(Collectors.toSet()),
                loaded.stream().map(RepairOrder::getStatus).collect(Collectors.toSet()));
        assertTrue(loaded.stream().filter(order -> order.getTechnician().isEmpty()).count() >= 2);
        assertTrue(clients.findAll().stream().anyMatch(client -> orders.findByClientId(client.id()).isEmpty()));
        assertTrue(clients.findAll().stream().anyMatch(client -> orders.findByClientId(client.id()).size() > 1));
        assertRelationsAndCosts();
    }

    @Test
    void repeatAfterEditingContactsSkuAndOrdersIsNoOpAcrossConnections() throws Exception {
        new SqlServerDemoDataSeeder(database).load();
        var client = clients.findAll().getFirst();
        clients.update(client, new Client(client.id(), "Edited demo client", "qa-edited-phone"));
        var part = parts.findAll().getFirst();
        parts.update(part, new Part(part.id(), "QA-RENAMED / #1", "Edited demo part", new BigDecimal("7.25")));
        var order = orders.findAll().stream().filter(value -> value.getStatus() == RepairStatus.ACCEPTED).findFirst().orElseThrow();
        service.addItem(order.getId(), ItemType.SERVICE, "After initial seed", 1, new BigDecimal("3.21"));
        closeOrder(order.getId(), RepairStatus.CANCELLED);
        var before = snapshot();
        initializeChecked();
        for (int attempt = 0; attempt < 2; attempt++) {
            assertEquals(new SeedResult(false, 0, 0, 0, 0, 0), new SqlServerDemoDataSeeder(database).load());
            assertEquals(before, snapshot());
        }
        assertMarker();
        assertRelationsAndCosts();
    }

    @Test
    void reusesExactClientAndSkuWithoutRewritingExistingRows() throws Exception {
        var client = clients.insert(new Client("Айдар Нурланов (демо)", "+7 (000) 000-00-01"));
        var part = parts.insert(new Part(0, "DEMO-RAM-DDR4-8", "Keep user RAM name", new BigDecimal("123.45")));
        var existing = populatedOrder(client, "QA-EXISTING");
        var technician = technicians.insert(new Technician(0, "Existing technician", "123", "PC"));
        service.assignTechnician(existing.getId(), technician.id());
        closeOrder(existing.getId(), RepairStatus.ISSUED);
        var preservedOrder = orders.findById(existing.getId()).orElseThrow();
        var before = snapshot();

        var result = new SqlServerDemoDataSeeder(database).load();
        assertEquals(new SeedResult(true, 11, 6, 11, 18, 30), result);
        var after = snapshot();
        assertCounts(before, after, result);
        before.forEach((table, rows) -> assertTrue(after.get(table).containsAll(rows), "Preserve " + table));
        assertEquals(client, new SqlServerClientRepository(database).findById(client.id()).orElseThrow());
        assertEquals(part, new SqlServerPartRepository(database).findById(part.id()).orElseThrow());
        assertOrder(preservedOrder, orders.findById(existing.getId()).orElseThrow(), client);
        assertTrue(orders.findByClientId(client.id()).size() > 1, "Seed orders must use the existing client id");
        var reusedItems = orders.findAll().stream().flatMap(order -> order.getItems().stream())
                .filter(item -> item.type() == ItemType.PART && item.name().equals(part.name())).toList();
        assertEquals(2, reusedItems.stream().mapToInt(OrderItem::quantity).sum());
        assertTrue(reusedItems.stream().allMatch(item -> item.unitPrice().equals(part.unitPrice())));
        assertRelationsAndCosts();
    }

    @Test
    void maximumExistingPriceIsPreservedAndQuantitySplitsIntoValidPositions() throws Exception {
        var maximum = new BigDecimal("92233720368547758.07");
        var original = parts.insert(new Part(0, "DEMO-RAM-DDR4-8", "User maximum-price RAM", maximum));
        assertEquals(new SeedResult(true, 12, 6, 11, 18, 31), new SqlServerDemoDataSeeder(database).load());
        assertEquals(original, new SqlServerPartRepository(database).findById(original.id()).orElseThrow());
        var matchingOrders = orders.findAll().stream().filter(order -> order.getItems().stream()
                .anyMatch(item -> item.type() == ItemType.PART && item.name().equals(original.name()))).toList();
        assertEquals(1, matchingOrders.size());
        var positions = matchingOrders.getFirst().getItems().stream()
                .filter(item -> item.type() == ItemType.PART && item.name().equals(original.name())).toList();
        assertEquals(2, positions.size());
        assertEquals(2, positions.stream().mapToInt(OrderItem::quantity).sum());
        for (var position : positions) {
            assertEquals(1, position.quantity());
            assertEquals(maximum, position.unitPrice());
            assertEquals(Long.MAX_VALUE, Money.toMinorUnits(position.calculateTotal()));
        }
        assertEquals(new BigDecimal("184467440737095516.14"), matchingOrders.getFirst().calculatePartsTotal());
        assertRelationsAndCosts();
    }

    @ParameterizedTest(name = "rollback with previous orders = {0}")
    @ValueSource(booleans = {false, true})
    void itemTriggerFailureRollsBackEntireBatchAndMarkerAndAllowsRetry(boolean populated) throws Exception {
        if (populated) populatedOrder(new Client("QA existing", "qa-phone"), "QA-KEEP");
        var before = snapshot();
        int previousItems = before.get("order_items").size();
        executeChecked("CREATE TRIGGER dbo.qa_reject_demo_items ON dbo.order_items AFTER INSERT AS BEGIN "
                + "SET NOCOUNT ON; IF (SELECT COUNT_BIG(*) FROM dbo.order_items)>" + (previousItems + 1)
                + " BEGIN ;THROW 51002, 'qa_demo_item_failure', 1; END; END");
        try {
            var failure = assertThrows(StorageException.class, () -> new SqlServerDemoDataSeeder(database).load());
            assertTriggerMessage(failure, "qa_demo_item_failure");
            assertEquals(before, snapshot(), "Partial rows and the marker must be rolled back together");
            assertEquals(0, scalar("SELECT COUNT_BIG(*) FROM dbo.demo_data_batches WHERE batch_key=N'repair-center-demo-v1'"));
        } finally {
            executeChecked("DROP TRIGGER dbo.qa_reject_demo_items");
        }
        var result = new SqlServerDemoDataSeeder(database).load();
        assertEquals(new SeedResult(true, 12, 6, 12, 18, 30), result);
        var after = snapshot();
        assertCounts(before, after, result);
        before.forEach((table, rows) -> assertTrue(after.get(table).containsAll(rows), "Preserve " + table));
        assertMarker();
        assertRelationsAndCosts();
    }

    private void assertMarker() throws SQLException {
        assertEquals(1, scalar("SELECT COUNT_BIG(*) FROM dbo.demo_data_batches"));
        assertEquals(1, scalar("SELECT COUNT_BIG(*) FROM dbo.demo_data_batches WHERE "
                + "batch_key=N'repair-center-demo-v1' AND LEN(applied_at)>0"));
    }

    private long scalar(String sql) throws SQLException {
        try (var connection = checkedConnection(); var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private void assertRelationsAndCosts() throws SQLException {
        var loaded = orders.findAll();
        assertEquals(scalar("SELECT COUNT_BIG(*) FROM dbo.repair_orders"), loaded.size());
        assertEquals(scalar("SELECT COUNT_BIG(*) FROM dbo.order_items"), loaded.stream().mapToLong(order -> order.getItems().size()).sum());
        assertEquals(0, scalar("SELECT COUNT_BIG(*) FROM dbo.repair_orders r "
                + "LEFT JOIN dbo.clients c ON c.id=r.client_id LEFT JOIN dbo.devices d ON d.id=r.device_id "
                + "LEFT JOIN dbo.technicians t ON t.id=r.technician_id "
                + "WHERE c.id IS NULL OR d.id IS NULL OR (r.technician_id IS NOT NULL AND t.id IS NULL)"));
        try (var connection = checkedConnection(); var query = connection.prepareStatement("""
                SELECT COALESCE(SUM(CONVERT(decimal(38,0),quantity)*unit_price_minor),0)
                FROM dbo.order_items WHERE order_id=?
                """)) {
            for (var order : loaded) {
                query.setLong(1, order.getId());
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(order.calculateTotal().movePointRight(2).toBigIntegerExact(), rows.getBigDecimal(1).toBigIntegerExact());
                }
            }
        }
    }

    private static void assertCounts(Map<String, List<List<Object>>> before,
                                     Map<String, List<List<Object>>> after, SeedResult result) {
        assertEquals(after.get("clients").size() - before.get("clients").size(), result.clients());
        assertEquals(after.get("technicians").size() - before.get("technicians").size(), result.technicians());
        assertEquals(after.get("parts").size() - before.get("parts").size(), result.parts());
        assertEquals(after.get("repair_orders").size() - before.get("repair_orders").size(), result.orders());
        assertEquals(after.get("order_items").size() - before.get("order_items").size(), result.items());
    }

    private static void assertTriggerMessage(Throwable error, String marker) {
        var messages = new StringBuilder();
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
            if (cause instanceof SQLException sql) {
                for (var next = sql.getNextException(); next != null; next = next.getNextException()) messages.append(next.getMessage()).append('\n');
            }
        }
        assertTrue(messages.toString().contains(marker), "Expected the injected trigger failure, got: " + messages);
    }
}
