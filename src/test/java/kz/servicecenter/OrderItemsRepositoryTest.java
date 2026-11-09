package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.RepairOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import static org.junit.jupiter.api.Assertions.*;

class OrderItemsRepositoryTest {
    @TempDir Path directory;
    private Database database;
    private SqliteRepairOrderRepository orders;
    private RepairOrderService service;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("test.db"));
        database.initialize();
        orders = new SqliteRepairOrderRepository(database);
        service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, new SqliteTechnicianRepository(database));
    }

    private RepairOrder createOrder() {
        return service.createOrder(new Client("Клиент", "123"), new Device(DeviceType.LAPTOP, "Lenovo", "T14", ""), "Ремонт");
    }

    @Test
    void persistsItemsAndExactTotalsAcrossConnectionsAndRemovesOnlySelectedItem() {
        var order = createOrder();
        var other = createOrder();
        service.addItem(order.getId(), ItemType.SERVICE, "Диагностика 'ПК'", 1, new BigDecimal("1500.50"));
        service.addItem(order.getId(), ItemType.PART, "Память", 2, new BigDecimal("2500.10"));
        service.addItem(other.getId(), ItemType.PART, "SSD", 1, new BigDecimal("10000"));
        database.initialize();
        var reopened = new SqliteRepairOrderRepository(new Database(directory.resolve("test.db")));
        var loaded = reopened.findById(order.getId()).orElseThrow();
        assertEquals(new BigDecimal("6500.70"), loaded.calculateTotal());
        assertInstanceOf(ServiceItem.class, loaded.getItems().getFirst());
        assertInstanceOf(PartUsage.class, loaded.getItems().get(1));
        assertEquals("Диагностика 'ПК'", loaded.getItems().getFirst().name());
        assertEquals(2, loaded.getItems().get(1).quantity());
        assertEquals(loaded.calculateTotal(), reopened.findAll().stream().filter(o -> o.getId() == order.getId()).findFirst().orElseThrow().calculateTotal());
        long itemId = loaded.getItems().getFirst().id();
        assertThrows(IllegalArgumentException.class, () -> service.removeItem(other.getId(), itemId));
        assertThrows(IllegalStateException.class, () -> orders.removeItem(other.getId(), RepairStatus.ACCEPTED, itemId));
        service.removeItem(order.getId(), itemId);
        assertEquals(new BigDecimal("5000.20"), service.getOrder(order.getId()).calculateTotal());
        assertEquals(new BigDecimal("10000.00"), service.getOrder(other.getId()).calculateTotal());
        assertThrows(IllegalArgumentException.class, () -> service.removeItem(order.getId(), itemId));
    }

    @Test
    void rejectsClosedOrdersAndStaleStatusWithoutChangingCosts() {
        for (RepairStatus terminal : new RepairStatus[]{RepairStatus.ISSUED, RepairStatus.CANCELLED}) {
            var order = createOrder();
            service.addItem(order.getId(), ItemType.SERVICE, "Диагностика", 1, BigDecimal.TEN);
            long itemId = service.getOrder(order.getId()).getItems().getFirst().id();
            if (terminal == RepairStatus.ISSUED) {
                service.changeStatus(order.getId(), RepairStatus.DIAGNOSTICS);
                service.changeStatus(order.getId(), RepairStatus.IN_REPAIR);
                service.changeStatus(order.getId(), RepairStatus.READY);
            }
            service.changeStatus(order.getId(), terminal);
            assertThrows(IllegalStateException.class, () -> service.addItem(order.getId(), ItemType.PART, "SSD", 1, BigDecimal.ONE));
            assertThrows(IllegalStateException.class, () -> service.removeItem(order.getId(), itemId));
            assertThrows(IllegalStateException.class, () -> orders.addItem(order.getId(), RepairStatus.ACCEPTED, new ServiceItem(0, "Работа", 1, BigDecimal.ONE)));
            assertThrows(IllegalStateException.class, () -> orders.removeItem(order.getId(), RepairStatus.ACCEPTED, itemId));
            assertEquals(new BigDecimal("10.00"), service.getOrder(order.getId()).calculateTotal());
        }
    }

    @Test
    void rejectsMissingOrderAndInvalidValues() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> service.addItem(999, ItemType.PART, "SSD", 1, BigDecimal.ONE));
        var order = createOrder();
        assertThrows(IllegalArgumentException.class, () -> service.addItem(order.getId(), ItemType.PART, "SSD", 0, BigDecimal.ONE));
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            assertThrows(SQLException.class, () -> statement.execute("INSERT INTO order_items(order_id,type,name,quantity,unit_price_minor) VALUES ("
                    + order.getId() + ", 'PART','SSD',1,-1)"));
            assertThrows(SQLException.class, () -> statement.execute("INSERT INTO order_items(order_id,type,name,quantity,unit_price_minor) VALUES (999,'PART','SSD',1,100)"));
        }
        assertTrue(service.getOrder(order.getId()).getItems().isEmpty());
    }

    @Test
    void newOrderWithItemsIsSavedAtomically() throws Exception {
        var order = RepairOrder.create(new Client("Клиент", "123"), new Device(DeviceType.DESKTOP, "Dell", "OptiPlex", ""), "Ремонт");
        order.addItem(new ServiceItem(0, "Диагностика", 1, BigDecimal.TEN));
        order.addItem(new PartUsage(0, "SSD", 2, new BigDecimal("100.10")));
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_part BEFORE INSERT ON order_items WHEN NEW.type = 'PART' BEGIN SELECT RAISE(ABORT, 'test'); END");
        }
        assertThrows(StorageException.class, () -> orders.insert(order));
        assertTrue(orders.findAll().isEmpty());
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : new String[]{"clients", "devices", "order_items"}) {
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rows.next());
                    assertEquals(0, rows.getInt(1));
                }
            }
            statement.execute("DROP TRIGGER reject_part");
        }
        var saved = orders.insert(order);
        assertTrue(saved.getItems().stream().allMatch(item -> item.id() > 0));
        assertEquals(new BigDecimal("210.20"), service.getOrder(saved.getId()).calculateTotal());
    }

    @Test
    void deletedIdsAreNotReusedByNewPositions() {
        var order = createOrder();
        service.addItem(order.getId(), ItemType.SERVICE, "Работа", 1, BigDecimal.ONE);
        long oldId = service.getOrder(order.getId()).getItems().getFirst().id();
        service.removeItem(order.getId(), oldId);
        service.addItem(order.getId(), ItemType.PART, "Деталь", 1, BigDecimal.ONE);
        assertNotEquals(oldId, service.getOrder(order.getId()).getItems().getFirst().id());
        assertThrows(IllegalStateException.class, () -> orders.removeItem(order.getId(), RepairStatus.ACCEPTED, oldId));
        assertEquals(1, service.getOrder(order.getId()).getItems().size());
    }
}
