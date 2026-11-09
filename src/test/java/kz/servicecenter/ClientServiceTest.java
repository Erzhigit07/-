package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ClientServiceTest {
    @TempDir Path directory;
    private Database database;
    private SqliteClientRepository clients;
    private SqliteRepairOrderRepository orders;
    private ClientService service;
    private RepairOrderService orderService;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("test.db"));
        database.initialize();
        clients = new SqliteClientRepository(database);
        orders = new SqliteRepairOrderRepository(database);
        service = new ClientService(kz.servicecenter.security.TestSessions.admin(), clients, orders);
        orderService = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, new SqliteTechnicianRepository(database));
    }

    private RepairOrder order(Client client) {
        return orderService.createOrder(client, new Device(DeviceType.LAPTOP, "Lenovo", "T14", "SN-1"), "Не включается");
    }

    @Test
    void addsClientWithoutOrderAndPersistsEdits() {
        var client = service.addClient("  О'Коннор  ", " 123 ");
        assertTrue(client.id() > 0);
        assertEquals("О'Коннор", client.name());
        assertEquals("123", client.phone());
        assertTrue(service.getHistory(client.id()).isEmpty());
        var updated = service.updateClient(client, "О'Коннор Новый", "456");
        assertEquals(client.id(), updated.id());
        var reopened = new SqliteClientRepository(new Database(directory.resolve("test.db")));
        assertEquals(updated, reopened.findById(client.id()).orElseThrow());
        assertEquals(List.of(updated), reopened.findAll());
        assertTrue(orders.findAll().isEmpty());
    }

    @Test
    void editsKeepCompleteHistoryIncludingClosedOrdersAndItemTotals() {
        var client = service.addClient("Айдар", "123");
        var issued = order(client);
        var cancelled = order(client);
        var active = order(client);
        var master = new SqliteTechnicianRepository(database).insert(new Technician(0, "Алия", "789", "Ноутбуки"));
        orderService.assignTechnician(issued.getId(), master.id());
        orderService.addItem(issued.getId(), ItemType.SERVICE, "Диагностика", 1, new BigDecimal("1500.50"));
        orderService.addItem(issued.getId(), ItemType.PART, "Память", 2, new BigDecimal("2500.10"));
        for (RepairStatus status : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY, RepairStatus.ISSUED)) {
            orderService.changeStatus(issued.getId(), status);
        }
        orderService.changeStatus(cancelled.getId(), RepairStatus.CANCELLED);
        var updated = service.updateClient(client, "Айдар Нурлан", "456");
        var history = service.getHistory(client.id());
        assertEquals(List.of(active.getId(), cancelled.getId(), issued.getId()), history.stream().map(RepairOrder::getId).toList());
        assertTrue(history.stream().allMatch(order -> order.getClient().equals(updated)));
        assertEquals(RepairStatus.CANCELLED, history.get(1).getStatus());
        var loadedIssued = history.get(2);
        assertEquals(RepairStatus.ISSUED, loadedIssued.getStatus());
        assertEquals(issued.getDevice(), loadedIssued.getDevice());
        assertEquals(issued.getProblem(), loadedIssued.getProblem());
        assertEquals(issued.getCreatedAt(), loadedIssued.getCreatedAt());
        assertEquals(master, loadedIssued.getTechnician().orElseThrow());
        assertEquals(new BigDecimal("6500.70"), loadedIssued.calculateTotal());
        assertEquals(2, loadedIssued.getItems().size());
        assertEquals(1, service.getClients().size());
    }

    @Test
    void historyUsesClientIdRatherThanSharedNameOrPhone() {
        var first = service.addClient("Айдар", "123");
        var sameName = service.addClient("Айдар", "456");
        var samePhone = service.addClient("Алия", "123");
        var one = order(first);
        var two = order(sameName);
        var three = order(samePhone);
        assertEquals(List.of(one.getId()), service.getHistory(first.id()).stream().map(RepairOrder::getId).toList());
        assertEquals(List.of(two.getId()), service.getHistory(sameName.id()).stream().map(RepairOrder::getId).toList());
        assertEquals(List.of(three.getId()), service.getHistory(samePhone.id()).stream().map(RepairOrder::getId).toList());
    }

    @Test
    void selectingSavedClientUsesIdAndCurrentContactData() {
        var original = service.addClient("Айдар", "123");
        var updated = service.updateClient(original, "Айдар Новый", "456");
        var order = order(original); // Форма заказа могла быть открыта до правки данных.
        assertEquals(updated, order.getClient());
        assertEquals(updated, orders.findById(order.getId()).orElseThrow().getClient());
        assertEquals(1, service.getClients().size());
        assertEquals(1, service.getHistory(original.id()).size());
    }

    @Test
    void newOrderReusesExactExistingClientAndExposesClientsFromOrders() {
        var first = order(new Client("Айдар", "123"));
        var client = service.getClients().getFirst();
        assertEquals(client, first.getClient());
        var second = order(new Client("  Айдар  ", " 123 "));
        assertEquals(client, second.getClient());
        assertEquals(1, service.getClients().size());
        assertEquals(2, service.getHistory(client.id()).size());
    }

    @Test
    void duplicateAddAndConflictingEditDoNotMergeClientsOrHistories() {
        var first = service.addClient("Айдар", "123");
        var second = service.addClient("Алия", "456");
        var firstOrder = order(first);
        var secondOrder = order(second);
        var duplicate = assertThrows(IllegalArgumentException.class, () -> service.addClient(" Айдар ", "123"));
        assertTrue(duplicate.getMessage().contains("уже существует"));
        assertThrows(IllegalArgumentException.class, () -> service.updateClient(second, first.name(), first.phone()));
        assertEquals(second, clients.findById(second.id()).orElseThrow());
        assertEquals(2, service.getClients().size());
        assertEquals(firstOrder.getId(), service.getHistory(first.id()).getFirst().getId());
        assertEquals(secondOrder.getId(), service.getHistory(second.id()).getFirst().getId());
    }

    @Test
    void staleEditDoesNotOverwriteNewerChangesAndUnchangedSaveIsAllowed() {
        var original = service.addClient("Айдар", "123");
        assertEquals(original, service.updateClient(original, original.name(), original.phone()));
        var updated = service.updateClient(original, "Айдар Новый", "456");
        assertThrows(IllegalStateException.class, () -> service.updateClient(original, "Старая правка", "789"));
        assertEquals(updated, clients.findById(original.id()).orElseThrow());
    }

    @Test
    void rejectsEmptyDataAndMissingClientsWithoutCreatingOrders() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> service.addClient(" ", "123"));
        assertThrows(IllegalArgumentException.class, () -> service.addClient("Айдар", " "));
        var client = service.addClient("Айдар", "123");
        assertThrows(IllegalArgumentException.class, () -> service.updateClient(client, "", "456"));
        assertThrows(IllegalArgumentException.class, () -> service.getHistory(999));
        assertThrows(IllegalStateException.class, () -> service.updateClient(new Client(999, "Имя", "123"), "Новое", "456"));
        assertThrows(IllegalArgumentException.class, () -> order(new Client(999, "Имя", "123")));
        assertEquals(client, clients.findById(client.id()).orElseThrow());
        assertTrue(orders.findAll().isEmpty());
        try (var connection = database.connect(); var query = connection.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM devices")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }
}
