package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TechnicianEditingTest {
    @TempDir Path directory;
    private Database database;
    private SqliteTechnicianRepository technicians;
    private TechnicianService service;
    private Technician original;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("test.db"));
        database.initialize();
        technicians = new SqliteTechnicianRepository(database);
        service = new TechnicianService(kz.servicecenter.security.TestSessions.admin(), technicians);
        original = service.addTechnician("Айдар", "123", "Ноутбуки");
    }

    @Test
    void persistsAllFieldsWithSameIdAfterReopeningDatabase() throws Exception {
        var updated = service.updateTechnician(original, "  О'Коннор  ", " 456 ", "  Платы  ");
        assertEquals(new Technician(original.id(), "О'Коннор", "456", "Платы"), updated);
        var reopened = new Database(directory.resolve("test.db"));
        reopened.initialize();
        var repository = new SqliteTechnicianRepository(reopened);
        assertEquals(updated, repository.findById(original.id()).orElseThrow());
        assertEquals(List.of(updated), new TechnicianService(kz.servicecenter.security.TestSessions.admin(), repository).getTechnicians());
        try (var connection = reopened.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(5, rows.getInt(1));
        }
    }

    @Test
    void allowsSavingUnchangedValues() {
        assertEquals(original, service.updateTechnician(original, original.name(), original.phone(), original.specialization()));
        assertEquals(original, service.updateTechnician(original, " Айдар ", " 123 ", " Ноутбуки "));
        assertEquals(List.of(original), service.getTechnicians());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsEmptyFieldsWithoutChangingStoredData(String invalid) {
        assertThrows(IllegalArgumentException.class,
                () -> service.updateTechnician(original, invalid, "456", "Платы"));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateTechnician(original, "Новое имя", invalid, "Платы"));
        assertThrows(IllegalArgumentException.class,
                () -> service.updateTechnician(original, "Новое имя", "456", invalid));
        assertEquals(List.of(original), service.getTechnicians());
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "phone", "specialization"})
    void rejectsStaleEditsWhenAnyFieldChangedInAnotherInstance(String field) {
        var otherService = new TechnicianService(kz.servicecenter.security.TestSessions.admin(), new SqliteTechnicianRepository(new Database(directory.resolve("test.db"))));
        var updated = otherService.updateTechnician(original,
                field.equals("name") ? "Алия" : original.name(),
                field.equals("phone") ? "456" : original.phone(),
                field.equals("specialization") ? "Платы" : original.specialization());
        var error = assertThrows(IllegalStateException.class,
                () -> service.updateTechnician(original, "Старая правка", "789", "ПК"));
        assertTrue(error.getMessage().contains("Обновите список"));
        // Даже сохранение старой формы без правок не должно возвращать прежние данные.
        assertThrows(IllegalStateException.class,
                () -> service.updateTechnician(original, original.name(), original.phone(), original.specialization()));
        assertEquals(updated, technicians.findById(original.id()).orElseThrow());
        assertEquals(updated, service.updateTechnician(updated, updated.name(), updated.phone(), updated.specialization()));
    }

    @Test
    void reportsMissingTechnicianWithoutInsertingOne() {
        var missing = new Technician(original.id() + 100, "Нет", "999", "ПК");
        var error = assertThrows(IllegalStateException.class,
                () -> service.updateTechnician(missing, "Новое имя", "456", "Платы"));
        assertTrue(error.getMessage().contains("мастер не найден"));
        assertEquals(List.of(original), service.getTechnicians());
    }

    @Test
    void rejectsMissingSelectionUnsavedTechnicianAndIdChanges() {
        assertThrows(IllegalArgumentException.class,
                () -> service.updateTechnician(null, "Имя", "456", "Платы"));
        var unsaved = new Technician(0, "Имя", "456", "Платы");
        assertThrows(IllegalArgumentException.class,
                () -> service.updateTechnician(unsaved, "Имя", "456", "Платы"));
        var other = service.addTechnician("Другой", "789", "ПК");
        assertThrows(IllegalArgumentException.class, () -> technicians.update(original, other));
        assertEquals(original, technicians.findById(original.id()).orElseThrow());
        assertEquals(other, technicians.findById(other.id()).orElseThrow());
        assertEquals(2, service.getTechnicians().size());
    }

    @Test
    void preservesAssignmentsAndOrderDataIncludingClosedOrders() {
        var orders = new SqliteRepairOrderRepository(database);
        var orderService = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, technicians);
        var other = service.addTechnician("Айдар", "789", "ПК");
        for (RepairStatus status : List.of(RepairStatus.ACCEPTED, RepairStatus.ISSUED, RepairStatus.CANCELLED)) {
            var order = createOrder(orderService);
            orderService.assignTechnician(order.getId(), original.id());
            orderService.addItem(order.getId(), ItemType.SERVICE, "Диагностика", 1, new BigDecimal("1500.50"));
            orderService.addItem(order.getId(), ItemType.PART, "Память", 2, new BigDecimal("2500.10"));
            if (status == RepairStatus.ISSUED) {
                for (RepairStatus next : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY, status)) {
                    orderService.changeStatus(order.getId(), next);
                }
            } else if (status == RepairStatus.CANCELLED) {
                orderService.changeStatus(order.getId(), status);
            }
        }
        var otherOrder = createOrder(orderService);
        orderService.assignTechnician(otherOrder.getId(), other.id());
        var unassigned = createOrder(orderService);
        var before = orders.findAll();

        var updated = service.updateTechnician(original, "Новое имя", "456", "Платы");
        var reopened = new Database(directory.resolve("test.db"));
        reopened.initialize();
        var after = new SqliteRepairOrderRepository(reopened).findAll();
        assertEquals(before.stream().map(RepairOrder::getId).toList(), after.stream().map(RepairOrder::getId).toList());
        for (int i = 0; i < before.size(); i++) {
            var previous = before.get(i);
            var loaded = after.get(i);
            assertEquals(previous.getClient(), loaded.getClient());
            assertEquals(previous.getDevice(), loaded.getDevice());
            assertEquals(previous.getProblem(), loaded.getProblem());
            assertEquals(previous.getCreatedAt(), loaded.getCreatedAt());
            assertEquals(previous.getStatus(), loaded.getStatus());
            assertEquals(previous.getItems(), loaded.getItems());
            assertEquals(previous.calculateTotal(), loaded.calculateTotal());
            if (loaded.getId() == unassigned.getId()) {
                assertTrue(loaded.getTechnician().isEmpty());
            } else if (loaded.getId() == otherOrder.getId()) {
                assertEquals(other, loaded.getTechnician().orElseThrow());
            } else {
                assertEquals(updated, loaded.getTechnician().orElseThrow());
                assertEquals(new BigDecimal("6500.70"), loaded.calculateTotal());
            }
        }
    }

    private RepairOrder createOrder(RepairOrderService orders) {
        return orders.createOrder(new Client("Клиент", "123"),
                new Device(DeviceType.LAPTOP, "Lenovo", "T14", "SN-1"), "Не включается");
    }
}
