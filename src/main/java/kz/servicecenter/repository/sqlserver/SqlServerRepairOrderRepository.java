package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.RepairOrderRepository;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

public final class SqlServerRepairOrderRepository implements RepairOrderRepository {
    private static final String SELECT = """
            SELECT r.id, r.problem, r.created_at, r.status, c.id AS client_id, c.name, c.phone,
                   d.type, d.manufacturer, d.model, d.serial_number,
                   t.id AS technician_id, t.name AS technician_name,
                   t.phone AS technician_phone, t.specialization
            FROM dbo.repair_orders r
            JOIN dbo.clients c ON c.id = r.client_id
            JOIN dbo.devices d ON d.id = r.device_id
            LEFT JOIN dbo.technicians t ON t.id = r.technician_id
            """;
    private final SqlServerDatabase database;

    public SqlServerRepairOrderRepository(SqlServerDatabase database) { this.database = database; }

    @Override
    public RepairOrder insert(RepairOrder order) {
        if (order == null || order.getId() != 0 || order.getStatus() != RepairStatus.ACCEPTED) {
            throw new IllegalArgumentException("Можно добавить только новый заказ.");
        }
        if (order.getItems().stream().anyMatch(item -> item.id() != 0)) {
            throw new IllegalArgumentException("Новый заказ должен содержать только новые позиции.");
        }
        return transaction("Не удалось сохранить заказ.", false, connection -> {
            Client client = SqlServerClientRepository.resolveForOrder(connection, order.getClient());
            Device device = order.getDevice();
            long deviceId = insertId(connection, """
                    INSERT INTO dbo.devices(type, manufacturer, model, serial_number)
                    OUTPUT INSERTED.id VALUES (?, ?, ?, ?)
                    """, device.type().name(), device.manufacturer(), device.model(), device.serialNumber());
            long orderId = insertId(connection, """
                    INSERT INTO dbo.repair_orders(client_id, device_id, problem, created_at, status, technician_id)
                    OUTPUT INSERTED.id VALUES (?, ?, ?, ?, ?, ?)
                    """, client.id(), deviceId, order.getProblem(), order.getCreatedAt().toString(), order.getStatus().name(),
                    order.getTechnician().map(Technician::id).orElse(null));
            List<OrderItem> items = new ArrayList<>();
            for (OrderItem item : order.getItems()) items.add(insertItem(connection, orderId, item));
            return new RepairOrder(orderId, client, device, order.getProblem(), order.getCreatedAt(), order.getStatus(),
                    order.getTechnician().orElse(null), items);
        });
    }

    @Override
    public List<RepairOrder> findAll() {
        return loadOrders(" ORDER BY r.id DESC", "Не удалось загрузить заказы.");
    }

    @Override
    public List<RepairOrder> findByClientId(long clientId) {
        return loadOrders(" WHERE r.client_id = ? ORDER BY r.id DESC", "Не удалось загрузить историю заказов клиента.", clientId);
    }

    @Override
    public Optional<RepairOrder> findById(long id) {
        List<RepairOrder> orders = loadOrders(" WHERE r.id = ?", "Не удалось загрузить заказ.", id);
        return orders.isEmpty() ? Optional.empty() : Optional.of(orders.getFirst());
    }

    private List<RepairOrder> loadOrders(String suffix, String errorMessage, Object... values) {
        // SERIALIZABLE keeps order fields and positions consistent without requiring snapshot DB settings.
        return transaction(errorMessage, true, connection -> {
            List<RepairOrder> headers = new ArrayList<>();
            try (var query = prepare(connection, SELECT + suffix, values); var rows = query.executeQuery()) {
                while (rows.next()) headers.add(readHeader(rows));
            }
            // Close the first ResultSet before another query: MARS is not required.
            List<RepairOrder> orders = new ArrayList<>();
            for (RepairOrder header : headers) {
                orders.add(new RepairOrder(header.getId(), header.getClient(), header.getDevice(), header.getProblem(),
                        header.getCreatedAt(), header.getStatus(), header.getTechnician().orElse(null),
                        readItems(connection, header.getId())));
            }
            return orders;
        });
    }

    @Override
    public void updateStatus(long id, RepairStatus expected, RepairStatus next) {
        if (expected == null || next == null || !expected.allowedNext().contains(next)) {
            throw new IllegalArgumentException("Недопустимая смена статуса.");
        }
        try (var connection = database.connect()) {
            int changed = execute(connection, "UPDATE dbo.repair_orders SET status = ? WHERE id = ? AND status = ?",
                    next.name(), id, expected.name());
            if (changed != 1) throw new IllegalStateException("Заказ изменён или удалён. Обновите список.");
        } catch (SQLException error) {
            throw storageError("Не удалось изменить статус.", error);
        }
    }

    @Override
    public void updateTechnician(long id, RepairStatus expectedStatus, Long expectedTechnicianId, long technicianId) {
        if (expectedStatus == null || expectedStatus == RepairStatus.ISSUED || expectedStatus == RepairStatus.CANCELLED) {
            throw new IllegalStateException("Нельзя назначить мастера закрытому заказу.");
        }
        try (var connection = database.connect()) {
            int changed = execute(connection, """
                    UPDATE dbo.repair_orders SET technician_id = ?
                    WHERE id = ? AND status = ?
                    AND (technician_id = ? OR (technician_id IS NULL AND ? IS NULL))
                    """, technicianId, id, expectedStatus.name(), expectedTechnicianId, expectedTechnicianId);
            if (changed != 1) throw new IllegalStateException("Заказ изменён или удалён. Обновите список.");
        } catch (SQLException error) {
            throw storageError("Не удалось назначить мастера.", error);
        }
    }

    @Override
    public void addItem(long orderId, RepairStatus expectedStatus, OrderItem item) {
        requireEditableStatus(expectedStatus);
        if (item == null || item.id() != 0) throw new IllegalArgumentException("Добавьте новую позицию.");
        transaction("Не удалось сохранить позицию заказа.", false, connection -> {
            lockOrder(connection, orderId, expectedStatus);
            insertItem(connection, orderId, item);
            return null;
        });
    }

    @Override
    public void removeItem(long orderId, RepairStatus expectedStatus, long itemId) {
        requireEditableStatus(expectedStatus);
        transaction("Не удалось удалить позицию заказа.", false, connection -> {
            lockOrder(connection, orderId, expectedStatus);
            if (execute(connection, "DELETE FROM dbo.order_items WHERE id = ? AND order_id = ?", itemId, orderId) != 1) {
                throw new IllegalStateException("Заказ или позиция изменены. Обновите карточку.");
            }
            return null;
        });
    }

    private static void requireEditableStatus(RepairStatus status) {
        if (status == null || status == RepairStatus.ISSUED || status == RepairStatus.CANCELLED) {
            throw new IllegalStateException("Нельзя менять стоимость закрытого заказа.");
        }
    }

    private static void lockOrder(Connection connection, long orderId, RepairStatus expectedStatus) throws SQLException {
        // Hold the parent update lock until commit, including when READ_COMMITTED_SNAPSHOT is enabled.
        try (var query = prepare(connection, """
                SELECT status FROM dbo.repair_orders WITH (UPDLOCK, HOLDLOCK) WHERE id = ?
                """, orderId); var rows = query.executeQuery()) {
            if (!rows.next() || !expectedStatus.name().equals(rows.getString("status"))) {
                throw new IllegalStateException("Заказ изменён или удалён. Обновите карточку.");
            }
        }
    }

    private static OrderItem insertItem(Connection connection, long orderId, OrderItem item) throws SQLException {
        long id = insertId(connection, """
                INSERT INTO dbo.order_items(order_id, type, name, quantity, unit_price_minor)
                OUTPUT INSERTED.id VALUES (?, ?, ?, ?, ?)
                """, orderId, item.type().name(), item.name(), item.quantity(), Money.toMinorUnits(item.unitPrice()));
        return OrderItem.create(item.type(), id, item.name(), item.quantity(), item.unitPrice());
    }

    private static List<OrderItem> readItems(Connection connection, long orderId) throws SQLException {
        try (var query = prepare(connection, """
                SELECT id, type, name, quantity, unit_price_minor FROM dbo.order_items WHERE order_id = ? ORDER BY id
                """, orderId); var rows = query.executeQuery()) {
            List<OrderItem> items = new ArrayList<>();
            while (rows.next()) {
                items.add(OrderItem.create(ItemType.valueOf(rows.getString("type")), rows.getLong("id"),
                        rows.getString("name"), rows.getInt("quantity"), Money.fromMinorUnits(rows.getLong("unit_price_minor"))));
            }
            return items;
        }
    }

    private static RepairOrder readHeader(ResultSet rows) throws SQLException {
        long technicianId = rows.getLong("technician_id");
        Technician technician = rows.wasNull() ? null : new Technician(technicianId,
                rows.getString("technician_name"), rows.getString("technician_phone"), rows.getString("specialization"));
        return new RepairOrder(rows.getLong("id"), new Client(rows.getLong("client_id"), rows.getString("name"), rows.getString("phone")),
                new Device(DeviceType.valueOf(rows.getString("type")), rows.getString("manufacturer"),
                        rows.getString("model"), rows.getString("serial_number")),
                rows.getString("problem"), LocalDateTime.parse(rows.getString("created_at")),
                RepairStatus.valueOf(rows.getString("status")), technician);
    }

    @FunctionalInterface
    private interface TransactionWork<T> { T run(Connection connection) throws SQLException; }

    private <T> T transaction(String errorMessage, boolean consistentRead, TransactionWork<T> work) {
        try (var connection = database.connect()) {
            if (consistentRead) connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                rollback(connection, error);
                throw error;
            }
        } catch (SQLException error) {
            throw storageError(errorMessage, error);
        }
    }
}
