package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.RepairOrderRepository;
import kz.servicecenter.repository.StorageException;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SqliteRepairOrderRepository implements RepairOrderRepository {
    private static final String SELECT = """
            SELECT r.id, r.problem, r.created_at, r.status, c.id AS client_id, c.name, c.phone,
                   d.type, d.manufacturer, d.model, d.serial_number,
                   t.id AS technician_id, t.name AS technician_name,
                   t.phone AS technician_phone, t.specialization
            FROM repair_orders r
            JOIN clients c ON c.id = r.client_id
            JOIN devices d ON d.id = r.device_id
            LEFT JOIN technicians t ON t.id = r.technician_id
            """;
    private final Database database;

    public SqliteRepairOrderRepository(Database database) { this.database = database; }

    @Override
    public RepairOrder insert(RepairOrder order) {
        if (order.getId() != 0 || order.getStatus() != RepairStatus.ACCEPTED) {
            throw new IllegalArgumentException("Можно добавить только новый заказ.");
        }
        if (order.getItems().stream().anyMatch(item -> item.id() != 0)) {
            throw new IllegalArgumentException("Новый заказ должен содержать только новые позиции.");
        }
        try (var connection = database.connect()) {
            connection.setAutoCommit(false);
            try {
                Client client = SqliteClientRepository.resolveForOrder(connection, order.getClient());
                long clientId = client.id();
                Device device = order.getDevice();
                execute(connection, "INSERT INTO devices(type, manufacturer, model, serial_number) VALUES (?, ?, ?, ?)",
                        device.type().name(), device.manufacturer(), device.model(), device.serialNumber());
                long deviceId = lastId(connection);
                execute(connection, "INSERT INTO repair_orders(client_id, device_id, problem, created_at, status, technician_id) VALUES (?, ?, ?, ?, ?, ?)",
                        clientId, deviceId, order.getProblem(), order.getCreatedAt().toString(), order.getStatus().name(),
                        order.getTechnician().map(Technician::id).orElse(null));
                long orderId = lastId(connection);
                for (OrderItem item : order.getItems()) {
                    execute(connection, "INSERT INTO order_items(order_id, type, name, quantity, unit_price_minor) VALUES (?, ?, ?, ?, ?)",
                            orderId, item.type().name(), item.name(), item.quantity(), Money.toMinorUnits(item.unitPrice()));
                }
                List<OrderItem> items = readItems(connection, orderId);
                connection.commit();
                return new RepairOrder(orderId, client, device, order.getProblem(), order.getCreatedAt(), order.getStatus(),
                        order.getTechnician().orElse(null), items);
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось сохранить заказ.", e);
        }
    }

    @Override
    public List<RepairOrder> findAll() {
        try (var connection = database.connect()) {
            connection.setAutoCommit(false); // Статусы и позиции читаются из одного снимка базы.
            try (var query = connection.prepareStatement(SELECT + " ORDER BY r.id DESC"); var rows = query.executeQuery()) {
                List<RepairOrder> orders = new ArrayList<>();
                while (rows.next()) orders.add(read(connection, rows));
                connection.commit();
                return orders;
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить заказы.", e);
        }
    }

    @Override
    public List<RepairOrder> findByClientId(long clientId) {
        try (var connection = database.connect();
             var query = connection.prepareStatement(SELECT + " WHERE r.client_id = ? ORDER BY r.id DESC")) {
            connection.setAutoCommit(false);
            query.setLong(1, clientId);
            try (var rows = query.executeQuery()) {
                List<RepairOrder> orders = new ArrayList<>();
                while (rows.next()) orders.add(read(connection, rows));
                connection.commit();
                return orders;
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить историю заказов клиента.", e);
        }
    }

    @Override
    public Optional<RepairOrder> findById(long id) {
        try (var connection = database.connect(); var query = connection.prepareStatement(SELECT + " WHERE r.id = ?")) {
            connection.setAutoCommit(false);
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                Optional<RepairOrder> order = rows.next() ? Optional.of(read(connection, rows)) : Optional.empty();
                connection.commit();
                return order;
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить заказ.", e);
        }
    }

    @Override
    public void updateStatus(long id, RepairStatus expected, RepairStatus next) {
        if (!expected.allowedNext().contains(next)) throw new IllegalArgumentException("Недопустимая смена статуса.");
        try (var connection = database.connect();
             var query = connection.prepareStatement("UPDATE repair_orders SET status = ? WHERE id = ? AND status = ?")) {
            query.setString(1, next.name());
            query.setLong(2, id);
            query.setString(3, expected.name());
            if (query.executeUpdate() != 1) {
                throw new IllegalStateException("Заказ изменён или удалён. Обновите список.");
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось изменить статус.", e);
        }
    }

    @Override
    public void updateTechnician(long id, RepairStatus expectedStatus, Long expectedTechnicianId, long technicianId) {
        if (expectedStatus == RepairStatus.ISSUED || expectedStatus == RepairStatus.CANCELLED) {
            throw new IllegalStateException("Нельзя назначить мастера закрытому заказу.");
        }
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                UPDATE repair_orders SET technician_id = ?
                WHERE id = ? AND status = ? AND technician_id IS ?
                """)) {
            query.setLong(1, technicianId);
            query.setLong(2, id);
            query.setString(3, expectedStatus.name());
            query.setObject(4, expectedTechnicianId);
            if (query.executeUpdate() != 1) {
                throw new IllegalStateException("Заказ изменён или удалён. Обновите список.");
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось назначить мастера.", e);
        }
    }

    @Override
    public void addItem(long orderId, RepairStatus expectedStatus, OrderItem item) {
        requireEditableStatus(expectedStatus);
        if (item == null || item.id() != 0) throw new IllegalArgumentException("Добавьте новую позицию.");
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                INSERT INTO order_items(order_id, type, name, quantity, unit_price_minor)
                SELECT id, ?, ?, ?, ? FROM repair_orders WHERE id = ? AND status = ?
                """)) {
            query.setString(1, item.type().name());
            query.setString(2, item.name());
            query.setInt(3, item.quantity());
            query.setLong(4, Money.toMinorUnits(item.unitPrice()));
            query.setLong(5, orderId);
            query.setString(6, expectedStatus.name());
            if (query.executeUpdate() != 1) throw new IllegalStateException("Заказ изменён или удалён. Обновите карточку.");
        } catch (SQLException e) {
            throw new StorageException("Не удалось сохранить позицию заказа.", e);
        }
    }

    @Override
    public void removeItem(long orderId, RepairStatus expectedStatus, long itemId) {
        requireEditableStatus(expectedStatus);
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                DELETE FROM order_items WHERE id = ? AND order_id = ?
                AND EXISTS (SELECT 1 FROM repair_orders WHERE id = ? AND status = ?)
                """)) {
            query.setLong(1, itemId);
            query.setLong(2, orderId);
            query.setLong(3, orderId);
            query.setString(4, expectedStatus.name());
            if (query.executeUpdate() != 1) throw new IllegalStateException("Заказ или позиция изменены. Обновите карточку.");
        } catch (SQLException e) {
            throw new StorageException("Не удалось удалить позицию заказа.", e);
        }
    }

    private static void requireEditableStatus(RepairStatus status) {
        if (status == null || status == RepairStatus.ISSUED || status == RepairStatus.CANCELLED) {
            throw new IllegalStateException("Нельзя менять стоимость закрытого заказа.");
        }
    }

    private static List<OrderItem> readItems(Connection connection, long orderId) throws SQLException {
        try (var query = connection.prepareStatement("SELECT id, type, name, quantity, unit_price_minor FROM order_items WHERE order_id = ? ORDER BY id")) {
            query.setLong(1, orderId);
            try (var rows = query.executeQuery()) {
                List<OrderItem> items = new ArrayList<>();
                while (rows.next()) {
                    items.add(OrderItem.create(ItemType.valueOf(rows.getString("type")), rows.getLong("id"),
                            rows.getString("name"), rows.getInt("quantity"), Money.fromMinorUnits(rows.getLong("unit_price_minor"))));
                }
                return items;
            }
        }
    }

    private static void execute(Connection connection, String sql, Object... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) query.setObject(i + 1, values[i]);
            query.executeUpdate();
        }
    }

    private static long lastId(Connection connection) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT last_insert_rowid()")) {
            if (!rows.next()) throw new SQLException("Не получен идентификатор записи.");
            return rows.getLong(1);
        }
    }

    private static RepairOrder read(Connection connection, ResultSet rows) throws SQLException {
        long technicianId = rows.getLong("technician_id");
        Technician technician = rows.wasNull() ? null : new Technician(technicianId,
                rows.getString("technician_name"), rows.getString("technician_phone"), rows.getString("specialization"));
        return new RepairOrder(rows.getLong("id"), new Client(rows.getLong("client_id"), rows.getString("name"), rows.getString("phone")),
                new Device(DeviceType.valueOf(rows.getString("type")), rows.getString("manufacturer"),
                        rows.getString("model"), rows.getString("serial_number")),
                rows.getString("problem"), LocalDateTime.parse(rows.getString("created_at")),
                RepairStatus.valueOf(rows.getString("status")), technician, readItems(connection, rows.getLong("id")));
    }
}
