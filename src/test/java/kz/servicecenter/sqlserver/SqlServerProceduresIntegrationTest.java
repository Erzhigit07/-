package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerProceduresIntegrationTest extends SqlServerIntegrationSupport {
    private static final String CREATED_AT = "2026-10-15T12:34:56.123456789";

    @Test
    void createProcedureReturnsIdentityReusesClientAndKeepsExactDate() throws Exception {
        var technician = technicians.insert(new Technician(0, "Мастер", "123", "ПК"));
        long firstId;
        try (var connection = checkedConnection()) {
            firstId = create(connection, null, "Әлібек О'Коннор", "456", technician.id());
        }
        var first = orders.findById(firstId).orElseThrow();
        assertEquals(RepairStatus.ACCEPTED, first.getStatus());
        assertEquals(LocalDateTime.parse(CREATED_AT), first.getCreatedAt());
        assertEquals("Procedure problem", first.getProblem());
        assertEquals(new Device(DeviceType.LAPTOP, "Lenovo", "T14", "PROC-SN"), first.getDevice());
        assertEquals(technician, first.getTechnician().orElseThrow());
        long secondId;
        try (var connection = checkedConnection()) {
            secondId = create(connection, null, first.getClient().name(), first.getClient().phone(), null);
        }
        assertEquals(first.getClient(), orders.findById(secondId).orElseThrow().getClient());
        var updated = clients.update(first.getClient(), new Client(first.getClient().id(), "Updated contact", "789"));
        long thirdId;
        try (var connection = checkedConnection()) {
            thirdId = create(connection, updated.id(), "Stale name", "stale phone", null);
        }
        assertEquals(updated, orders.findById(thirdId).orElseThrow().getClient());
        assertEquals(1, clients.findAll().size());
        assertEquals(3, orders.findAll().size());
    }

    @Test
    void missingTechnicianDuringCreateRollsBackNewClientAndDevice() throws Exception {
        populatedOrder(new Client("Existing", "123"), "KEEP");
        var before = snapshot();
        try (var connection = checkedConnection()) {
            var failure = assertThrows(SQLException.class,
                    () -> create(connection, null, "New provisional client", "999", Long.MAX_VALUE));
            assertEquals(51019, failure.getErrorCode());
        }
        assertEquals(before, snapshot());
    }

    @Test
    void assignmentAndAddingItemsAcceptReadyAndRejectStaleSnapshots() throws Exception {
        var order = emptyOrder("PROC");
        var first = technicians.insert(new Technician(0, "First", "123", "PC"));
        var second = technicians.insert(new Technician(0, "Second", "456", "PC"));
        try (var connection = checkedConnection()) {
            assign(connection, order.getId(), "ACCEPTED", first.id(), null);
            var failure = assertThrows(SQLException.class,
                    () -> assign(connection, order.getId(), "ACCEPTED", second.id(), null));
            assertEquals(51022, failure.getErrorCode());
        }
        for (var status : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY)) service.changeStatus(order.getId(), status);
        try (var connection = checkedConnection()) {
            assign(connection, order.getId(), "READY", second.id(), first.id());
            add(connection, order.getId(), "READY", "SERVICE", "Диагностика", 1, 150050L);
            add(connection, order.getId(), "READY", "PART", "Память", 2, 250010L);
        }
        assertEquals(second, orders.findById(order.getId()).orElseThrow().getTechnician().orElseThrow());
        assertEquals(new BigDecimal("6500.70"), orders.findById(order.getId()).orElseThrow().calculateTotal());
        var before = snapshot();
        try (var connection = checkedConnection()) {
            assertEquals(51022, assertThrows(SQLException.class,
                    () -> assign(connection, order.getId(), "IN_REPAIR", first.id(), second.id())).getErrorCode());
            assertEquals(51032, assertThrows(SQLException.class,
                    () -> add(connection, order.getId(), "IN_REPAIR", "PART", "Late", 1, 1L)).getErrorCode());
        }
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @EnumSource(value = RepairStatus.class, names = {"ISSUED", "CANCELLED"})
    void closedOrdersRejectProcedureMutationsWithoutAffectingNeighbours(RepairStatus terminal) throws Exception {
        var order = populatedOrder(new Client("Client", "123"), "CLOSED");
        populatedOrder(order.getClient(), "NEIGHBOUR");
        var technician = technicians.insert(new Technician(0, "Master", "456", "PC"));
        closeOrder(order.getId(), terminal);
        var before = snapshot();
        for (String expected : List.of("ACCEPTED", terminal.name())) {
            try (var connection = checkedConnection()) {
                assertEquals(51021, assertThrows(SQLException.class,
                        () -> assign(connection, order.getId(), expected, technician.id(), null)).getErrorCode());
                assertEquals(51031, assertThrows(SQLException.class,
                        () -> add(connection, order.getId(), expected, "PART", "Late", 1, 1L)).getErrorCode());
            }
            assertEquals(before, snapshot());
        }
    }

    @ParameterizedTest
    @CsvSource({"0,1,51035", "-1,1,51035", "1,-1,51036", "2,9223372036854775807,51036"})
    void itemProcedureRejectsInvalidQuantityPriceAndOverflow(int quantity, long price, int expectedCode) throws Exception {
        var order = emptyOrder("INVALID-ITEM");
        var before = snapshot();
        try (var connection = checkedConnection()) {
            assertEquals(expectedCode, assertThrows(SQLException.class,
                    () -> add(connection, order.getId(), "ACCEPTED", "PART", "Part", quantity, price)).getErrorCode());
        }
        assertEquals(before, snapshot());
    }

    @ParameterizedTest(name = "{0}, caller already wrote = {1}")
    @CsvSource({"create,false", "create,true", "assign,false", "assign,true", "add,false", "add,true"})
    void proceduresNeverCommitOrNestCallerTransaction(String operation, boolean previousWrite) throws Exception {
        var order = emptyOrder("CALLER");
        var technician = technicians.insert(new Technician(0, "Master", "123", "PC"));
        var before = snapshot();
        try (var connection = checkedConnection()) {
            connection.setAutoCommit(false);
            try {
                if (previousWrite) {
                    try (var statement = connection.createStatement()) {
                        statement.executeUpdate("INSERT INTO dbo.parts(sku,name,unit_price_minor) VALUES (N'QA-PROVISIONAL',N'Caller row',1)");
                    }
                }
                // With previousWrite=false the procedure is the first command after setAutoCommit(false).
                switch (operation) {
                    case "create" -> create(connection, null, "Provisional", "999", null);
                    case "assign" -> assign(connection, order.getId(), "ACCEPTED", technician.id(), null);
                    case "add" -> add(connection, order.getId(), "ACCEPTED", "SERVICE", "Provisional", 1, 123L);
                    default -> fail("Unknown procedure");
                }
                try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT @@TRANCOUNT,XACT_STATE()")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1), "Procedure must leave exactly the caller transaction open");
                    assertEquals(1, rows.getInt(2), "Successful procedure must leave a committable caller transaction");
                }
            } finally {
                connection.rollback();
            }
        }
        assertEquals(before, snapshot(), "Caller rollback must undo the procedure and any earlier caller writes");
    }

    @Test
    void callerCanRollbackEarlierSuccessfulProcedureAfterLaterProcedureFails() throws Exception {
        var before = snapshot();
        try (var connection = checkedConnection()) {
            connection.setAutoCommit(false);
            try {
                long orderId = create(connection, null, "Caller client", "999", null);
                add(connection, orderId, "ACCEPTED", "SERVICE", "Valid work", 1, 100L);
                assertThrows(SQLException.class, () -> add(connection, orderId, "ACCEPTED", "PART", "Invalid", 0, 100L));
            } finally {
                // XACT_ABORT may doom the outer transaction; rollback remains the caller's responsibility.
                connection.rollback();
            }
        }
        assertEquals(before, snapshot());
    }

    @Test
    void viewsIncludeEmptyOrdersAndIdleTechniciansAndKeepTotalsBeyondBigint() throws Exception {
        var busy = technicians.insert(new Technician(0, "Busy", "123", "PC"));
        var idle = technicians.insert(new Technician(0, "Idle", "456", "PC"));
        var empty = emptyOrder("EMPTY");
        var ready = emptyOrder("READY");
        service.assignTechnician(ready.getId(), busy.id());
        for (var status : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY)) service.changeStatus(ready.getId(), status);
        var cancelled = emptyOrder("CANCELLED");
        service.assignTechnician(cancelled.getId(), busy.id());
        try (var connection = checkedConnection()) {
            add(connection, ready.getId(), "READY", "SERVICE", "Huge work", 1, Long.MAX_VALUE);
            add(connection, ready.getId(), "READY", "PART", "Huge part", 1, Long.MAX_VALUE);
            add(connection, cancelled.getId(), "ACCEPTED", "PART", "Small part", 1, 25L);
        }
        closeOrder(cancelled.getId(), RepairStatus.CANCELLED);
        var maximum = BigDecimal.valueOf(Long.MAX_VALUE);
        var twice = maximum.multiply(BigDecimal.valueOf(2));
        try (var connection = checkedConnection(); var query = connection.prepareStatement(
                "SELECT services_total_minor,parts_total_minor,total_minor FROM dbo.v_order_totals WHERE order_id=?")) {
            query.setLong(1, empty.getId());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                for (int i = 1; i <= 3; i++) assertDecimal(BigDecimal.ZERO, rows.getBigDecimal(i));
            }
            query.setLong(1, ready.getId());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertDecimal(maximum, rows.getBigDecimal(1));
                assertDecimal(maximum, rows.getBigDecimal(2));
                assertDecimal(twice, rows.getBigDecimal(3));
            }
        }
        try (var connection = checkedConnection(); var query = connection.prepareStatement("""
                SELECT total_orders,active_orders,ready_orders,closed_orders,services_total_minor,parts_total_minor,total_minor
                FROM dbo.v_technician_workload WHERE technician_id=?
                """)) {
            query.setLong(1, idle.id());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next(), "Idle technicians must have a row");
                for (int i = 1; i <= 7; i++) assertDecimal(BigDecimal.ZERO, rows.getBigDecimal(i));
            }
            query.setLong(1, busy.id());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(2, rows.getLong(1));
                assertEquals(1, rows.getLong(2));
                assertEquals(1, rows.getLong(3));
                assertEquals(1, rows.getLong(4));
                assertDecimal(maximum, rows.getBigDecimal(5));
                assertDecimal(maximum.add(new BigDecimal("25")), rows.getBigDecimal(6));
                assertDecimal(twice.add(new BigDecimal("25")), rows.getBigDecimal(7));
            }
        }
    }

    private RepairOrder emptyOrder(String serial) {
        return service.createOrder(new Client("Client", "123"), new Device(DeviceType.LAPTOP, "Brand", "Model", serial), "Problem");
    }

    private static long create(Connection connection, Long clientId, String name, String phone, Long technicianId) throws SQLException {
        try (var call = connection.prepareCall("{call dbo.usp_create_order(?,?,?,?,?,?,?,?,?,?,?)}")) {
            call.setNString(1, "LAPTOP");
            call.setNString(2, "Lenovo");
            call.setNString(3, "T14");
            call.setNString(4, "Procedure problem");
            call.setNString(5, CREATED_AT);
            call.registerOutParameter(6, Types.BIGINT);
            nullableId(call, 7, clientId);
            call.setNString(8, name);
            call.setNString(9, phone);
            call.setNString(10, "PROC-SN");
            nullableId(call, 11, technicianId);
            long resultId = executeAndReadId(call, "order_id");
            assertEquals(resultId, call.getLong(6));
            assertFalse(call.wasNull());
            return resultId;
        }
    }

    private static void assign(Connection connection, long orderId, String expected, Long technicianId, Long previous) throws SQLException {
        try (var call = connection.prepareCall("{call dbo.usp_assign_technician(?,?,?,?)}")) {
            call.setLong(1, orderId);
            call.setNString(2, expected);
            nullableId(call, 3, technicianId);
            nullableId(call, 4, previous);
            assertEquals(orderId, executeAndReadId(call, "order_id"));
        }
    }

    private static long add(Connection connection, long orderId, String expected, String type, String name, int quantity, long price) throws SQLException {
        try (var call = connection.prepareCall("{call dbo.usp_add_item(?,?,?,?,?,?,?)}")) {
            call.setLong(1, orderId);
            call.setNString(2, expected);
            call.setNString(3, type);
            call.setNString(4, name);
            call.setInt(5, quantity);
            call.setLong(6, price);
            call.registerOutParameter(7, Types.BIGINT);
            long resultId = executeAndReadId(call, "item_id");
            assertEquals(resultId, call.getLong(7));
            assertFalse(call.wasNull());
            return resultId;
        }
    }

    private static long executeAndReadId(CallableStatement call, String column) throws SQLException {
        boolean result = call.execute();
        Long id = null;
        while (true) {
            if (result) {
                try (var rows = call.getResultSet()) {
                    assertTrue(rows.next(), "Procedure must return its identity");
                    assertNull(id, "Unexpected additional procedure result set");
                    id = rows.getLong(column);
                    assertFalse(rows.wasNull());
                    assertFalse(rows.next());
                }
            } else if (call.getUpdateCount() == -1) break;
            result = call.getMoreResults();
        }
        assertNotNull(id);
        assertTrue(id > 0);
        return id;
    }

    private static void nullableId(CallableStatement call, int index, Long value) throws SQLException {
        if (value == null) call.setNull(index, Types.BIGINT); else call.setLong(index, value);
    }

    private static void assertDecimal(BigDecimal expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, expected.compareTo(actual), "Exact decimal value");
    }
}
