package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.RepairOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class OrderMutationSafetyTest {
    @TempDir Path directory;
    private Database database;
    private SqliteRepairOrderRepository orders;
    private RepairOrderService service;
    private Technician first;
    private Technician replacement;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("mutations.db"));
        database.initialize();
        orders = new SqliteRepairOrderRepository(database);
        var technicians = new SqliteTechnicianRepository(database);
        service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, technicians);
        first = technicians.insert(new Technician(0, "Первый мастер", "123", "Ноутбуки"));
        replacement = technicians.insert(new Technician(0, "Другой мастер", "456", "ПК"));
    }

    private enum Mutation { ADD_ITEM, REMOVE_ITEM, ASSIGN_TECHNICIAN }

    static Stream<Arguments> staleMutations() {
        return Stream.of(RepairStatus.ISSUED, RepairStatus.CANCELLED).flatMap(terminal ->
                Stream.of(false, true).flatMap(assigned ->
                        Stream.of(Mutation.values()).map(mutation -> Arguments.of(terminal, assigned, mutation))));
    }

    // Existing tests check a stale ACCEPTED status and selected fields of one order.
    // Exercise the last editable state, nullable assignments and every persisted row,
    // with neighbours sharing the client/master and an unrelated closed order.
    @ParameterizedTest(name = "{0}, previously assigned = {1}, {2}")
    @MethodSource("staleMutations")
    void staleMutationAfterClosingPreservesTargetAndAllNeighbours(
            RepairStatus terminal, boolean assigned, Mutation mutation) throws SQLException {
        var client = new SqliteClientRepository(database).insert(new Client("Клиент", "777"));
        var target = populatedOrder(client, "TARGET", assigned ? first : null, new BigDecimal("10.25"));
        var sameClient = populatedOrder(client, "SAME-CLIENT", first, new BigDecimal("27.15"));
        var otherClient = new SqliteClientRepository(database).insert(new Client("Сосед", "888"));
        var neighbour = populatedOrder(otherClient, "OTHER-CLIENT", replacement, new BigDecimal("83.40"));
        service.changeStatus(neighbour.getId(), RepairStatus.CANCELLED);
        service.changeStatus(target.getId(), RepairStatus.DIAGNOSTICS);
        service.changeStatus(target.getId(), RepairStatus.IN_REPAIR);
        if (terminal == RepairStatus.ISSUED) service.changeStatus(target.getId(), RepairStatus.READY);

        // Simulate a form read by one instance, followed by closure in another instance.
        var stale = orders.findById(target.getId()).orElseThrow();
        var otherDatabase = new Database(directory.resolve("mutations.db"));
        var otherService = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), new SqliteRepairOrderRepository(otherDatabase),
                new SqliteTechnicianRepository(otherDatabase));
        otherService.changeStatus(target.getId(), terminal);
        assertNotEquals(terminal, stale.getStatus());
        var before = snapshot(otherDatabase);

        assertThrows(IllegalStateException.class, () -> {
            switch (mutation) {
                case ADD_ITEM -> orders.addItem(stale.getId(), stale.getStatus(),
                        new PartUsage(0, "Поздняя деталь", 1, new BigDecimal("999.99")));
                case REMOVE_ITEM -> orders.removeItem(stale.getId(), stale.getStatus(),
                        stale.getItems().getFirst().id());
                case ASSIGN_TECHNICIAN -> orders.updateTechnician(stale.getId(), stale.getStatus(),
                        stale.getTechnician().map(Technician::id).orElse(null), replacement.id());
            }
        });

        var reopened = new Database(directory.resolve("mutations.db"));
        assertEquals(before, snapshot(reopened),
                "Rejected " + mutation + " must not change any client, order, device, assignment or item");
        var reopenedOrders = new SqliteRepairOrderRepository(reopened);
        var closed = reopenedOrders.findById(stale.getId()).orElseThrow();
        assertEquals(terminal, closed.getStatus());
        assertEquals(stale.getClient(), closed.getClient());
        assertEquals(stale.getTechnician(), closed.getTechnician());
        assertEquals(stale.getItems(), closed.getItems());
        assertEquals(stale.calculateTotal(), closed.calculateTotal());
        assertEquals(sameClient.calculateTotal(), reopenedOrders.findById(sameClient.getId()).orElseThrow().calculateTotal());
        assertEquals(neighbour.calculateTotal(), reopenedOrders.findById(neighbour.getId()).orElseThrow().calculateTotal());
    }

    private RepairOrder populatedOrder(Client client, String serial, Technician technician, BigDecimal price) {
        var order = service.createOrder(client,
                new Device(DeviceType.LAPTOP, "Lenovo", "T14", serial), "Ремонт " + serial);
        if (technician != null) service.assignTechnician(order.getId(), technician.id());
        service.addItem(order.getId(), ItemType.SERVICE, "Работа " + serial, 1, price);
        service.addItem(order.getId(), ItemType.PART, "Деталь " + serial, 2, new BigDecimal("0.10"));
        return service.getOrder(order.getId());
    }

    private static Map<String, List<List<Object>>> snapshot(Database database) throws SQLException {
        Map<String, List<List<Object>>> result = new LinkedHashMap<>();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : List.of("clients", "devices", "repair_orders", "technicians", "order_items")) {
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
