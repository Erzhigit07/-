package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlserver.*;
import kz.servicecenter.service.ClientService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerOrderIntegrationTest extends SqlServerIntegrationSupport {
    @Test
    void creatingOrdersReusesClientAndPersistsAllFieldsAcrossConnections() throws Exception {
        var first = populatedOrder(new Client("О'Коннор Әлібек", "123"), "SN-1");
        var second = populatedOrder(new Client("О'Коннор Әлібек", "123"), "SN-2");
        assertEquals(first.getClient(), second.getClient());
        assertEquals(1, clients.findAll().size());
        var updated = clients.update(first.getClient(), new Client(first.getClient().id(), "Новое имя", "456"));
        var third = populatedOrder(first.getClient(), "SN-3");
        assertEquals(updated, third.getClient(), "Saved client id must resolve current contacts, not stale form values");
        initializeChecked();
        var reopened = new SqlServerRepairOrderRepository(database);
        assertOrder(first, reopened.findById(first.getId()).orElseThrow(), updated);
        assertOrder(second, reopened.findById(second.getId()).orElseThrow(), updated);
        assertOrder(third, reopened.findById(third.getId()).orElseThrow(), updated);
        assertEquals(List.of(third.getId(), second.getId(), first.getId()),
                reopened.findByClientId(updated.id()).stream().map(RepairOrder::getId).toList());
        assertEquals(3, reopened.findAll().size());
        assertTrue(reopened.findById(Long.MAX_VALUE).isEmpty());
    }

    @Test
    void repeatedClientEditsPreserveClosedHistoryAssignmentsAndPositionSnapshots() throws Exception {
        var client = clients.insert(new Client("Клиент", "123"));
        var neighbour = clients.insert(new Client("Клиент", "456"));
        var technician = technicians.insert(new Technician(0, "Мастер", "789", "ПК"));
        var accepted = populatedOrder(client, "ACTIVE");
        var issued = populatedOrder(client, "ISSUED");
        service.assignTechnician(issued.getId(), technician.id());
        closeOrder(issued.getId(), RepairStatus.ISSUED);
        var cancelled = populatedOrder(client, "CANCELLED");
        closeOrder(cancelled.getId(), RepairStatus.CANCELLED);
        var other = populatedOrder(neighbour, "OTHER");
        var historyBefore = orders.findByClientId(client.id());
        var before = snapshot();
        var clientService = new ClientService(kz.servicecenter.security.TestSessions.admin(), clients, orders);
        for (var contacts : List.of(List.of("О'Коннор", "111"), List.of("Әлібек", "222"), List.of("Клиент", "333"))) {
            client = clientService.updateClient(client, contacts.get(0), contacts.get(1));
            var loaded = new SqlServerRepairOrderRepository(database).findByClientId(client.id());
            assertEquals(historyBefore.size(), loaded.size());
            for (int i = 0; i < loaded.size(); i++) assertOrder(historyBefore.get(i), loaded.get(i), client);
            var after = snapshot();
            for (String table : List.of("devices", "repair_orders", "order_items", "technicians", "parts")) {
                assertEquals(before.get(table), after.get(table), table);
            }
            assertOrder(other, orders.findById(other.getId()).orElseThrow(), neighbour);
            assertEquals(List.of(other.getId()), orders.findByClientId(neighbour.id()).stream().map(RepairOrder::getId).toList());
        }
        assertEquals(new BigDecimal("6500.70"), orders.findById(accepted.getId()).orElseThrow().calculateTotal());
    }

    @Test
    void assignmentReplacementAndStatusChangesRejectStaleSnapshots() throws Exception {
        var first = technicians.insert(new Technician(0, "Первый", "123", "ПК"));
        var second = technicians.insert(new Technician(0, "Второй", "456", "ПК"));
        var order = populatedOrder(new Client("Клиент", "123"), "SN");
        service.assignTechnician(order.getId(), first.id());
        var before = snapshot();
        assertThrows(IllegalStateException.class,
                () -> orders.updateTechnician(order.getId(), RepairStatus.ACCEPTED, null, second.id()));
        assertEquals(before, snapshot());
        service.assignTechnician(order.getId(), second.id());
        assertEquals(second, new SqlServerRepairOrderRepository(database).findById(order.getId()).orElseThrow().getTechnician().orElseThrow());
        service.changeStatus(order.getId(), RepairStatus.DIAGNOSTICS);
        var changed = snapshot();
        assertThrows(IllegalStateException.class,
                () -> orders.updateStatus(order.getId(), RepairStatus.ACCEPTED, RepairStatus.CANCELLED));
        assertThrows(IllegalStateException.class,
                () -> orders.updateTechnician(order.getId(), RepairStatus.ACCEPTED, second.id(), first.id()));
        assertEquals(changed, snapshot());
    }

    @ParameterizedTest
    @EnumSource(value = RepairStatus.class, names = {"ISSUED", "CANCELLED"})
    void closedOrdersRejectItemsAndTechnicianChangesIncludingStaleState(RepairStatus terminal) throws Exception {
        var client = clients.insert(new Client("Клиент", "123"));
        var first = technicians.insert(new Technician(0, "Первый", "123", "ПК"));
        var replacement = technicians.insert(new Technician(0, "Второй", "456", "ПК"));
        var target = populatedOrder(client, "TARGET");
        populatedOrder(client, "NEIGHBOUR");
        populatedOrder(new Client("Другой клиент", "789"), "UNRELATED");
        service.assignTechnician(target.getId(), first.id());
        service.changeStatus(target.getId(), RepairStatus.DIAGNOSTICS);
        service.changeStatus(target.getId(), RepairStatus.IN_REPAIR);
        if (terminal == RepairStatus.ISSUED) service.changeStatus(target.getId(), RepairStatus.READY);
        var stale = orders.findById(target.getId()).orElseThrow();
        service.changeStatus(target.getId(), terminal);
        var before = snapshot();
        long itemId = stale.getItems().getFirst().id();
        assertThrows(IllegalStateException.class, () -> service.addItem(target.getId(), ItemType.PART, "Late", 1, BigDecimal.ONE));
        assertEquals(before, snapshot());
        assertThrows(IllegalStateException.class, () -> service.removeItem(target.getId(), itemId));
        assertEquals(before, snapshot());
        assertThrows(IllegalStateException.class, () -> service.assignTechnician(target.getId(), replacement.id()));
        assertEquals(before, snapshot());
        for (var expected : List.of(stale.getStatus(), terminal)) {
            assertThrows(IllegalStateException.class,
                    () -> orders.addItem(target.getId(), expected, new PartUsage(0, "Late", 1, BigDecimal.ONE)));
            assertEquals(before, snapshot());
            assertThrows(IllegalStateException.class, () -> orders.removeItem(target.getId(), expected, itemId));
            assertEquals(before, snapshot());
            assertThrows(IllegalStateException.class,
                    () -> orders.updateTechnician(target.getId(), expected, first.id(), replacement.id()));
            assertEquals(before, snapshot());
        }
        var loaded = new SqlServerRepairOrderRepository(database).findById(target.getId()).orElseThrow();
        assertEquals(terminal, loaded.getStatus());
        assertEquals(stale.getItems(), loaded.getItems());
        assertEquals(new BigDecimal("6500.70"), loaded.calculateTotal());
    }

    @Test
    void itemOwnershipAndMissingForeignKeysDoNotAffectNeighbourOrders() throws Exception {
        var first = populatedOrder(new Client("Клиент", "123"), "FIRST");
        var second = populatedOrder(first.getClient(), "SECOND");
        long itemId = first.getItems().getFirst().id();
        var before = snapshot();
        assertThrows(IllegalArgumentException.class, () -> service.removeItem(second.getId(), itemId));
        assertThrows(IllegalStateException.class, () -> orders.removeItem(second.getId(), second.getStatus(), itemId));
        assertThrows(StorageException.class, () -> orders.updateTechnician(first.getId(), first.getStatus(), null, Long.MAX_VALUE));
        assertEquals(before, snapshot());
        service.removeItem(first.getId(), itemId);
        assertEquals(new BigDecimal("5000.20"), service.getOrder(first.getId()).calculateTotal());
        assertOrder(second, service.getOrder(second.getId()), second.getClient());
        var after = snapshot();
        assertThrows(IllegalStateException.class, () -> orders.removeItem(first.getId(), first.getStatus(), itemId));
        assertEquals(after, snapshot());
    }

    @Test
    void catalogEditsDoNotChangePositionNamesPricesOrLargeTotals() throws Exception {
        var maximum = new BigDecimal("92233720368547758.07");
        var part = parts.insert(new Part(0, "RAM / #1", "Original RAM", maximum));
        var order = service.createOrder(new Client("Клиент", "123"), new Device(DeviceType.DESKTOP, "Brand", "Model", ""), "Ремонт");
        service.addItem(order.getId(), ItemType.PART, part.name(), 1, part.unitPrice());
        service.addItem(order.getId(), ItemType.PART, part.name(), 1, part.unitPrice());
        var before = service.getOrder(order.getId());
        parts.update(part, new Part(part.id(), "NEW SKU", "New RAM", BigDecimal.ONE));
        initializeChecked();
        var loaded = new SqlServerRepairOrderRepository(database).findById(order.getId()).orElseThrow();
        assertOrder(before, loaded, before.getClient());
        assertEquals(new BigDecimal("184467440737095516.14"), loaded.calculateTotal());
    }

    @ParameterizedTest(name = "trigger on {0}, existing client = {1}")
    @CsvSource({"repair_orders,true", "repair_orders,false", "order_items,true", "order_items,false"})
    void realTriggerFailureRollsBackEntireInsertAndPreservesPreviousData(String table, boolean existingClient) throws Exception {
        var previous = populatedOrder(new Client("Existing", "123"), "PREVIOUS");
        populatedOrder(new Client("Neighbour", "456"), "NEIGHBOUR");
        var before = snapshot();
        var client = existingClient ? previous.getClient() : new Client("New", "999");
        var attempted = RepairOrder.create(client, new Device(DeviceType.LAPTOP, "Brand", "Model", "FAILED"), "New order");
        attempted.addItem(new ServiceItem(0, "First item", 1, BigDecimal.TEN));
        attempted.addItem(new PartUsage(0, "Second item", 2, new BigDecimal("100.25")));
        String condition = table.equals("order_items") ? "IF EXISTS (SELECT 1 FROM inserted WHERE type='PART') " : "";
        executeChecked("CREATE TRIGGER dbo.qa_reject_order_insert ON dbo." + table
                + " AFTER INSERT AS BEGIN SET NOCOUNT ON; " + condition
                + "BEGIN ;THROW 51001, 'qa_sqlserver_insert_failure', 1; END; END");
        try {
            var error = assertThrows(StorageException.class, () -> orders.insert(attempted));
            StringBuilder messages = new StringBuilder();
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                messages.append(cause.getMessage()).append('\n');
                if (cause instanceof java.sql.SQLException sql) {
                    for (var next = sql.getNextException(); next != null; next = next.getNextException()) {
                        messages.append(next.getMessage()).append('\n');
                    }
                }
            }
            assertTrue(messages.toString().contains("qa_sqlserver_insert_failure"),
                    "Failure must come from the trigger, not an unrelated SQL error: " + messages);
            assertEquals(before, snapshot(), "All data must be restored, including a partially inserted device and items");
        } finally {
            executeChecked("DROP TRIGGER dbo.qa_reject_order_insert");
        }
        var saved = orders.insert(attempted);
        assertTrue(saved.getId() > 0);
        assertEquals(new BigDecimal("210.50"), saved.calculateTotal());
        assertEquals(2, saved.getItems().size());
        assertOrder(previous, orders.findById(previous.getId()).orElseThrow(), previous.getClient());
    }
}
