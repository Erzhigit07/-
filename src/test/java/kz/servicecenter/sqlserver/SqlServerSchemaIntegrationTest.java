package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerSchemaIntegrationTest extends SqlServerIntegrationSupport {
    @Test
    void futureSchemaVersionIsRejectedWithoutChangingDataAndCanBeRestored() throws Exception {
        populatedOrder(new Client("Existing", "123"), "KEEP");
        int currentVersion;
        try (var connection = checkedConnection(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT version FROM dbo.schema_version WHERE singleton_id=1")) {
            assertTrue(rows.next());
            currentVersion = rows.getInt(1);
            assertEquals(3, currentVersion, "SQL Server schema version is independent of SQLite version 5");
            assertFalse(rows.next());
        }
        var before = snapshot();
        executeChecked("UPDATE dbo.schema_version SET version=" + (currentVersion + 1) + " WHERE singleton_id=1");
        try {
            assertThrows(StorageException.class, this::initializeChecked);
            assertEquals(before, snapshot());
            try (var connection = checkedConnection(); var query = connection.createStatement();
                 var rows = query.executeQuery("SELECT version FROM dbo.schema_version WHERE singleton_id=1")) {
                assertTrue(rows.next());
                assertEquals(currentVersion + 1, rows.getInt(1), "Initialization must not downgrade a future schema");
            }
        } finally {
            executeChecked("UPDATE dbo.schema_version SET version=" + currentVersion + " WHERE singleton_id=1");
        }
        initializeChecked();
        assertEquals(before, snapshot());
    }

    @Test
    void missingSchemaMarkerIsRejectedWithoutRecreatingExistingTables() throws Exception {
        populatedOrder(new Client("Existing", "123"), "KEEP");
        var before = snapshot();
        executeChecked("DELETE FROM dbo.schema_version WHERE singleton_id=1");
        try {
            assertThrows(StorageException.class, this::initializeChecked);
            assertEquals(before, snapshot());
            try (var connection = checkedConnection(); var query = connection.createStatement();
                 var rows = query.executeQuery("SELECT COUNT(*) FROM dbo.schema_version")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        } finally {
            executeChecked("INSERT INTO dbo.schema_version(singleton_id,application,version) VALUES (1,N'kz.servicecenter',3)");
        }
        initializeChecked();
    }

    @Test
    void repeatedInitializationPreservesExistingDataAndGeneratedIdentities() throws Exception {
        var client = clients.insert(new Client("Клиент", "123"));
        var technician = technicians.insert(new Technician(0, "Мастер", "456", "ПК"));
        var first = populatedOrder(client, "EXISTING");
        service.assignTechnician(first.getId(), technician.id());
        closeOrder(first.getId(), RepairStatus.ISSUED);
        parts.insert(new Part(0, "RAM / #1", "Память", new BigDecimal("2500.10")));
        executeChecked("INSERT INTO dbo.demo_data_batches(batch_key,applied_at) VALUES (N'qa-preserve',N'2026-10-15T12:30:00')");
        var before = snapshot();
        initializeChecked();
        initializeChecked();
        assertEquals(before, snapshot());
        var second = populatedOrder(client, "AFTER-INITIALIZATION");
        assertNotEquals(first.getId(), second.getId());
        assertEquals(2, orders.findAll().size());
        assertEquals(RepairStatus.ISSUED, orders.findById(first.getId()).orElseThrow().getStatus());
    }

    @Test
    void schemaUsesBigintIdentitiesIntegerMoneyAndUnicodeIsoDates() throws Exception {
        try (var connection = checkedConnection(); var query = connection.prepareStatement("""
                SELECT c.DATA_TYPE,c.CHARACTER_MAXIMUM_LENGTH,
                       COLUMNPROPERTY(OBJECT_ID(N'dbo.'+c.TABLE_NAME),c.COLUMN_NAME,'IsIdentity') AS identity_flag
                FROM INFORMATION_SCHEMA.COLUMNS c
                WHERE c.TABLE_SCHEMA='dbo' AND c.TABLE_NAME=? AND c.COLUMN_NAME=?
                """)) {
            for (var table : List.of("clients", "technicians", "parts", "devices", "repair_orders", "order_items")) {
                query.setString(1, table);
                query.setString(2, "id");
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next(), table);
                    assertEquals("bigint", rows.getString(1), table);
                    assertEquals(1, rows.getInt(3), table);
                }
            }
            for (var table : List.of("parts", "order_items")) {
                query.setString(1, table);
                query.setString(2, "unit_price_minor");
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("bigint", rows.getString(1));
                }
            }
            query.setString(1, "order_items");
            query.setString(2, "quantity");
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); assertEquals("int", rows.getString(1)); }
            query.setString(1, "repair_orders");
            query.setString(2, "created_at");
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("nvarchar", rows.getString(1));
                assertEquals(40, rows.getInt(2));
            }
        }
    }

    @Test
    void foreignKeysAndItemConstraintsRejectInvalidSqlWithoutChangingRows() throws Exception {
        var order = populatedOrder(new Client("Клиент", "123"), "SN");
        var before = snapshot();
        try (var connection = checkedConnection(); var query = connection.prepareStatement("""
                INSERT INTO dbo.order_items(order_id,type,name,quantity,unit_price_minor) VALUES (?,N'PART',N'Деталь',?,?)
                """)) {
            for (long[] invalid : List.of(new long[]{Long.MAX_VALUE, 1, 1}, new long[]{order.getId(), 0, 1},
                    new long[]{order.getId(), 1, -1}, new long[]{order.getId(), 2, Long.MAX_VALUE})) {
                query.setLong(1, invalid[0]);
                query.setInt(2, (int) invalid[1]);
                query.setLong(3, invalid[2]);
                assertThrows(SQLException.class, query::executeUpdate);
            }
        }
        assertEquals(before, snapshot());
    }
}
