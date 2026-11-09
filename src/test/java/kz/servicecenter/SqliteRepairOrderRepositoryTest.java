package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.RepairOrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class SqliteRepairOrderRepositoryTest {
    @TempDir Path directory;

    private Database database() {
        var database = new Database(directory.resolve("test.db"));
        database.initialize();
        return database;
    }

    private RepairOrder order() {
        return RepairOrder.create(new Client("О'Коннор", "+7 700 123 45 67"),
                new Device(DeviceType.LAPTOP, "Lenovo", "ThinkPad", "SN-1"), "Не включается; проверить питание");
    }

    @Test
    void persistsOrderAndStatusAcrossConnections() {
        var repository = new SqliteRepairOrderRepository(database());
        var original = order();
        var saved = repository.insert(original);
        assertTrue(saved.getId() > 0);
        new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), repository, new SqliteTechnicianRepository(database())).changeStatus(saved.getId(), RepairStatus.DIAGNOSTICS);
        var reopened = new SqliteRepairOrderRepository(database());
        var loaded = reopened.findById(saved.getId()).orElseThrow();
        assertEquals(original.getClient().name(), loaded.getClient().name());
        assertEquals(original.getClient().phone(), loaded.getClient().phone());
        assertTrue(loaded.getClient().id() > 0);
        assertEquals(saved.getClient(), loaded.getClient());
        assertEquals(original.getDevice(), loaded.getDevice());
        assertEquals(original.getProblem(), loaded.getProblem());
        assertEquals(original.getCreatedAt(), loaded.getCreatedAt());
        assertEquals(RepairStatus.DIAGNOSTICS, loaded.getStatus());
        assertEquals(1, reopened.findAll().size());
        assertTrue(reopened.findById(999).isEmpty());
    }

    @Test
    void rejectsInvalidAndStaleStatusChanges() {
        var repository = new SqliteRepairOrderRepository(database());
        var saved = repository.insert(order());
        var service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), repository, new SqliteTechnicianRepository(database()));
        assertThrows(IllegalArgumentException.class, () -> service.changeStatus(saved.getId(), RepairStatus.ISSUED));
        service.changeStatus(saved.getId(), RepairStatus.DIAGNOSTICS);
        assertThrows(IllegalStateException.class,
                () -> repository.updateStatus(saved.getId(), RepairStatus.ACCEPTED, RepairStatus.CANCELLED));
        assertEquals(RepairStatus.DIAGNOSTICS, repository.findById(saved.getId()).orElseThrow().getStatus());
    }

    @Test
    void reusesClientForRepeatedVisit() throws Exception {
        var database = database();
        var repository = new SqliteRepairOrderRepository(database);
        repository.insert(order());
        repository.insert(order());
        try (var connection = database.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM clients")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
        assertEquals(2, repository.findAll().size());
    }

    @Test
    void rollsBackClientAndDeviceWhenOrderInsertFails() throws Exception {
        var database = database();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER reject_order BEFORE INSERT ON repair_orders BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        }
        var repository = new SqliteRepairOrderRepository(database);
        assertThrows(StorageException.class, () -> repository.insert(order()));
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : new String[]{"clients", "devices", "repair_orders"}) {
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    assertTrue(rows.next());
                    assertEquals(0, rows.getInt(1), table);
                }
            }
        }
    }
}
