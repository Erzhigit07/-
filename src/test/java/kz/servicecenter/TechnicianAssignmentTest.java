package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class TechnicianAssignmentTest {
    @TempDir Path directory;
    private Database database;
    private SqliteRepairOrderRepository orders;
    private SqliteTechnicianRepository technicians;
    private RepairOrderService service;
    private TechnicianService technicianService;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("test.db"));
        database.initialize();
        orders = new SqliteRepairOrderRepository(database);
        technicians = new SqliteTechnicianRepository(database);
        service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, technicians);
        technicianService = new TechnicianService(kz.servicecenter.security.TestSessions.admin(), technicians);
    }

    private RepairOrder createOrder() {
        return service.createOrder(new Client("Клиент", "123"),
                new Device(DeviceType.LAPTOP, "Lenovo", "ThinkPad", ""), "Не включается");
    }

    @Test
    void addsTechniciansAndPersistsAssignmentAndReplacement() {
        var first = technicianService.addTechnician("  О'Коннор  ", "123", "Ноутбуки");
        var second = technicianService.addTechnician("Айдар", "456", "Материнские платы");
        assertEquals("О'Коннор", first.name());
        assertEquals(2, technicianService.getTechnicians().size());
        assertTrue(first.id() > 0);
        assertNotEquals(first.id(), second.id());
        var order = createOrder();
        assertTrue(order.getTechnician().isEmpty());
        assertEquals(1, orders.findAll().size()); // LEFT JOIN сохраняет заказы без мастера.
        service.assignTechnician(order.getId(), first.id());
        database.initialize(); // Повторный запуск не сбрасывает справочник и назначения.
        var reopened = new SqliteRepairOrderRepository(new Database(directory.resolve("test.db")));
        assertEquals(first, reopened.findById(order.getId()).orElseThrow().getTechnician().orElseThrow());
        service.assignTechnician(order.getId(), second.id());
        assertEquals(second, reopened.findAll().getFirst().getTechnician().orElseThrow());
    }

    @Test
    void rejectsBlankTechnicianFieldsWithoutSaving() {
        assertThrows(IllegalArgumentException.class, () -> technicianService.addTechnician(" ", "123", "Ремонт"));
        assertThrows(IllegalArgumentException.class, () -> technicianService.addTechnician("Айдар", " ", "Ремонт"));
        assertThrows(IllegalArgumentException.class, () -> technicianService.addTechnician("Айдар", "123", " "));
        assertTrue(technicianService.getTechnicians().isEmpty());
    }

    @Test
    void rejectsMissingOrderOrTechnician() {
        var order = createOrder();
        var technician = technicianService.addTechnician("Айдар", "123", "Ноутбуки");
        assertThrows(IllegalArgumentException.class, () -> service.assignTechnician(999, technician.id()));
        assertThrows(IllegalArgumentException.class, () -> service.assignTechnician(order.getId(), 999));
        assertThrows(StorageException.class,
                () -> orders.updateTechnician(order.getId(), RepairStatus.ACCEPTED, null, 999));
        assertTrue(orders.findById(order.getId()).orElseThrow().getTechnician().isEmpty());
    }

    @Test
    void preventsChangingTechnicianOnClosedOrders() {
        var first = technicianService.addTechnician("Айдар", "123", "Ноутбуки");
        var second = technicianService.addTechnician("Алия", "456", "ПК");
        for (RepairStatus terminal : new RepairStatus[]{RepairStatus.ISSUED, RepairStatus.CANCELLED}) {
            var order = createOrder();
            service.assignTechnician(order.getId(), first.id());
            if (terminal == RepairStatus.ISSUED) {
                service.changeStatus(order.getId(), RepairStatus.DIAGNOSTICS);
                service.changeStatus(order.getId(), RepairStatus.IN_REPAIR);
                service.changeStatus(order.getId(), RepairStatus.READY);
            }
            service.changeStatus(order.getId(), terminal);
            var closed = orders.findById(order.getId()).orElseThrow();
            assertFalse(closed.canAssignTechnician());
            assertThrows(IllegalStateException.class, () -> closed.assignTechnician(second));
            assertThrows(IllegalStateException.class, () -> service.assignTechnician(order.getId(), second.id()));
            assertEquals(first, orders.findById(order.getId()).orElseThrow().getTechnician().orElseThrow());
        }
    }

    @Test
    void rejectsStaleAssignmentsAndConcurrentClosing() {
        var first = technicianService.addTechnician("Айдар", "123", "Ноутбуки");
        var second = technicianService.addTechnician("Алия", "456", "ПК");
        var order = createOrder();
        service.assignTechnician(order.getId(), first.id());
        assertThrows(IllegalStateException.class,
                () -> orders.updateTechnician(order.getId(), RepairStatus.ACCEPTED, null, second.id()));
        service.changeStatus(order.getId(), RepairStatus.CANCELLED);
        assertThrows(IllegalStateException.class,
                () -> orders.updateTechnician(order.getId(), RepairStatus.ACCEPTED, first.id(), second.id()));
        assertEquals(first, orders.findById(order.getId()).orElseThrow().getTechnician().orElseThrow());
    }

    @Test
    void modelRequiresSavedTechnicianAndInsertPreservesAssignment() {
        var order = RepairOrder.create(new Client("Клиент", "123"),
                new Device(DeviceType.DESKTOP, "Dell", "OptiPlex", ""), "Диагностика");
        assertThrows(IllegalArgumentException.class, () -> order.assignTechnician(new Technician(0, "Айдар", "123", "ПК")));
        assertThrows(IllegalArgumentException.class, () -> order.assignTechnician(null));
        var technician = technicianService.addTechnician("Айдар", "123", "ПК");
        order.assignTechnician(technician);
        var saved = orders.insert(order);
        assertEquals(technician, saved.getTechnician().orElseThrow());
        assertEquals(technician, orders.findById(saved.getId()).orElseThrow().getTechnician().orElseThrow());
    }
}
