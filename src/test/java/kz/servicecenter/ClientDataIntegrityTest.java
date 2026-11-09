package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClientDataIntegrityTest {
    @TempDir Path directory;
    private Database database;
    private SqliteRepairOrderRepository orders;
    private ClientService clients;
    private RepairOrderService service;
    private Technician technician;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("integrity.db"));
        database.initialize();
        orders = new SqliteRepairOrderRepository(database);
        clients = new ClientService(kz.servicecenter.security.TestSessions.admin(), new SqliteClientRepository(database), orders);
        var technicians = new SqliteTechnicianRepository(database);
        service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, technicians);
        technician = technicians.insert(new Technician(0, "Мастер", "789", "ПК"));
    }

    // Existing rollback tests start with an empty database and a new client.
    // Here both client-resolution paths must preserve an already populated history.
    @ParameterizedTest(name = "failure at {0}, saved client id = {1}")
    @CsvSource({"ORDER, true", "ORDER, false", "SECOND_ITEM, true", "SECOND_ITEM, false"})
    void failedInsertPreservesExistingClientHistoryAndNeighbours(String failurePoint, boolean useSavedId)
            throws SQLException {
        var client = clients.addClient("О'Коннор", "123");
        var previous = populatedOrder(client, "SN-1", RepairStatus.ISSUED);
        var active = populatedOrder(client, "SN-2", RepairStatus.ACCEPTED);
        var neighbourClient = clients.addClient("Другой клиент", "456");
        var neighbour = populatedOrder(neighbourClient, "SN-3", RepairStatus.CANCELLED);
        var before = snapshot(database, "clients", "devices", "repair_orders", "technicians", "order_items");
        var historyIds = clients.getHistory(client.id()).stream().map(RepairOrder::getId).toList();

        var inputClient = useSavedId ? client : new Client(client.name(), client.phone());
        var attempted = RepairOrder.create(inputClient,
                new Device(DeviceType.DESKTOP, "Dell", "OptiPlex", "NEW-SN"), "Новый ремонт");
        attempted.addItem(new ServiceItem(0, "Первая позиция", 1, BigDecimal.TEN));
        attempted.addItem(new PartUsage(0, "Вторая позиция", 2, new BigDecimal("100.25")));
        String trigger = failurePoint.equals("ORDER")
                ? "CREATE TRIGGER qa_reject BEFORE INSERT ON repair_orders "
                  + "BEGIN SELECT RAISE(ABORT, 'qa_order_failure'); END"
                : "CREATE TRIGGER qa_reject BEFORE INSERT ON order_items WHEN NEW.type = 'PART' "
                  + "BEGIN SELECT RAISE(ABORT, 'qa_item_failure'); END";
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute(trigger);
        }

        var failure = assertThrows(StorageException.class, () -> orders.insert(attempted));
        var cause = assertInstanceOf(SQLException.class, failure.getCause());
        assertTrue(cause.getMessage().contains(failurePoint.equals("ORDER")
                ? "qa_order_failure" : "qa_item_failure"), cause.getMessage());

        // Read through a new Database instance, not the objects used by the failed transaction.
        var reopened = new Database(directory.resolve("integrity.db"));
        var reopenedOrders = new SqliteRepairOrderRepository(reopened);
        var reopenedClients = new ClientService(kz.servicecenter.security.TestSessions.admin(), new SqliteClientRepository(reopened), reopenedOrders);
        assertEquals(before, snapshot(reopened, "clients", "devices", "repair_orders", "technicians", "order_items"),
                "Rollback must preserve all existing rows and leave no orphan device or partial order/items");
        assertEquals(historyIds, reopenedClients.getHistory(client.id()).stream().map(RepairOrder::getId).toList());
        assertOrderData(previous, reopenedOrders.findById(previous.getId()).orElseThrow(), client);
        assertOrderData(active, reopenedOrders.findById(active.getId()).orElseThrow(), client);
        assertOrderData(neighbour, reopenedOrders.findById(neighbour.getId()).orElseThrow(), neighbourClient);
    }

    @Test
    void successiveContactEditsPreserveEveryOrderAcrossReopening() throws SQLException {
        var original = clients.addClient("Айдар", "123");
        var active = populatedOrder(original, "ACTIVE-SN", RepairStatus.ACCEPTED);
        var issued = populatedOrder(original, "ISSUED-SN", RepairStatus.ISSUED);
        var cancelled = populatedOrder(original, "CANCELLED-SN", RepairStatus.CANCELLED);
        var neighbourClient = clients.addClient("Айдар", "456");
        var neighbour = populatedOrder(neighbourClient, "OTHER-SN", RepairStatus.ACCEPTED);
        var history = List.of(cancelled, issued, active);
        var protectedRows = snapshot(database, "devices", "repair_orders", "technicians", "order_items");
        Client current = original;

        // Name only, then phone only, then both: each edit starts from persisted contacts.
        for (var contacts : List.of(List.of("О'Коннор", "123"),
                List.of("О'Коннор", "+7 700 000 00 01"), List.of("Әлібек", "999"))) {
            var writerDatabase = new Database(directory.resolve("integrity.db"));
            var writer = new ClientService(kz.servicecenter.security.TestSessions.admin(), new SqliteClientRepository(writerDatabase),
                    new SqliteRepairOrderRepository(writerDatabase));
            var updated = writer.updateClient(current, contacts.get(0), contacts.get(1));
            assertEquals(new Client(original.id(), contacts.get(0), contacts.get(1)), updated);

            var reopened = new Database(directory.resolve("integrity.db"));
            reopened.initialize();
            var reopenedOrders = new SqliteRepairOrderRepository(reopened);
            var reopenedClients = new SqliteClientRepository(reopened);
            var reopenedService = new ClientService(kz.servicecenter.security.TestSessions.admin(), reopenedClients, reopenedOrders);
            assertEquals(protectedRows, snapshot(reopened, "devices", "repair_orders", "technicians", "order_items"),
                    "Contact edits must not rewrite orders, device links, assignments or positions");
            assertEquals(2, reopenedClients.findAll().size());
            current = reopenedClients.findById(original.id()).orElseThrow();
            assertEquals(updated, current);
            assertEquals(neighbourClient, reopenedClients.findById(neighbourClient.id()).orElseThrow());
            var loadedHistory = reopenedService.getHistory(original.id());
            assertEquals(history.stream().map(RepairOrder::getId).toList(),
                    loadedHistory.stream().map(RepairOrder::getId).toList());
            for (int index = 0; index < history.size(); index++) {
                assertOrderData(history.get(index), loadedHistory.get(index), current);
            }
            var otherHistory = reopenedService.getHistory(neighbourClient.id());
            assertEquals(1, otherHistory.size());
            assertOrderData(neighbour, otherHistory.getFirst(), neighbourClient);
        }
    }

    private RepairOrder populatedOrder(Client client, String serial, RepairStatus status) {
        var order = service.createOrder(client,
                new Device(DeviceType.LAPTOP, "Lenovo", "T14", serial), "Ремонт " + serial);
        service.assignTechnician(order.getId(), technician.id());
        service.addItem(order.getId(), ItemType.SERVICE, "Диагностика " + serial, 1, new BigDecimal("1500.50"));
        service.addItem(order.getId(), ItemType.PART, "Память " + serial, 2, new BigDecimal("2500.10"));
        if (status == RepairStatus.ISSUED) {
            for (var next : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY, status)) {
                service.changeStatus(order.getId(), next);
            }
        } else if (status == RepairStatus.CANCELLED) {
            service.changeStatus(order.getId(), status);
        }
        var saved = service.getOrder(order.getId());
        assertEquals(new BigDecimal("6500.70"), saved.calculateTotal());
        return saved;
    }

    private static void assertOrderData(RepairOrder expected, RepairOrder actual, Client currentClient) {
        assertAll("Order " + expected.getId(),
                () -> assertEquals(expected.getId(), actual.getId()),
                () -> assertEquals(currentClient, actual.getClient()),
                () -> assertEquals(expected.getDevice(), actual.getDevice()),
                () -> assertEquals(expected.getProblem(), actual.getProblem()),
                () -> assertEquals(expected.getCreatedAt(), actual.getCreatedAt()),
                () -> assertEquals(expected.getStatus(), actual.getStatus()),
                () -> assertEquals(expected.getTechnician(), actual.getTechnician()),
                () -> assertEquals(expected.getItems(), actual.getItems()),
                () -> assertEquals(expected.calculateServicesTotal(), actual.calculateServicesTotal()),
                () -> assertEquals(expected.calculatePartsTotal(), actual.calculatePartsTotal()),
                () -> assertEquals(expected.calculateTotal(), actual.calculateTotal()));
    }

    private static Map<String, List<List<Object>>> snapshot(Database database, String... tables) throws SQLException {
        Map<String, List<List<Object>>> result = new LinkedHashMap<>();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : tables) { // Only fixed test-owned table names are passed here.
                List<List<Object>> contents = new ArrayList<>();
                try (var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY id")) {
                    int columns = rows.getMetaData().getColumnCount();
                    while (rows.next()) {
                        List<Object> values = new ArrayList<>();
                        for (int column = 1; column <= columns; column++) values.add(rows.getObject(column));
                        contents.add(values);
                    }
                }
                result.put(table, contents);
            }
        }
        return result;
    }
}
