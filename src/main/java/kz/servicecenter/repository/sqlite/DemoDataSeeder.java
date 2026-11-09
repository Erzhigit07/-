package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.DemoDataset.OrderSeed;
import static kz.servicecenter.repository.DemoDataset.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Adds a fictional teaching dataset once, without replacing existing records. */
public final class DemoDataSeeder {
    private static final String BATCH_KEY = "repair-center-demo-v1";
    private final Database database;

    public DemoDataSeeder(Database database) { this.database = database; }

    public record SeedResult(boolean inserted, int clients, int technicians, int parts, int orders, int items) { }

    public SeedResult load() {
        try (var connection = database.connect()) {
            connection.setAutoCommit(false);
            try {
                // Claim the batch with a write before reading: concurrent loaders cannot both insert it.
                try (var query = connection.prepareStatement("""
                        INSERT INTO demo_data_batches(batch_key, applied_at) VALUES (?, ?)
                        ON CONFLICT(batch_key) DO NOTHING
                        """)) {
                    query.setString(1, BATCH_KEY);
                    query.setString(2, LocalDateTime.now().toString());
                    if (query.executeUpdate() == 0) {
                        connection.commit();
                        return new SeedResult(false, 0, 0, 0, 0, 0);
                    }
                }

                int clientCount = 0;
                var clientIds = new ArrayList<Long>();
                for (Client client : clients()) {
                    try (var query = connection.prepareStatement("""
                            INSERT INTO clients(name, phone) VALUES (?, ?)
                            ON CONFLICT(name, phone) DO NOTHING
                            """)) {
                        query.setString(1, client.name());
                        query.setString(2, client.phone());
                        clientCount += query.executeUpdate();
                    }
                    clientIds.add(SqliteClientRepository.resolveForOrder(connection, client).id());
                }

                var masterIds = new ArrayList<Long>();
                for (Technician master : technicians()) {
                    try (var query = connection.prepareStatement("INSERT INTO technicians(name, phone, specialization) VALUES (?, ?, ?)")) {
                        query.setString(1, master.name());
                        query.setString(2, master.phone());
                        query.setString(3, master.specialization());
                        query.executeUpdate();
                    }
                    masterIds.add(lastId(connection));
                }

                int partCount = 0;
                var savedParts = new ArrayList<Part>();
                for (Part part : parts()) {
                    try (var query = connection.prepareStatement("""
                            INSERT INTO parts(sku, name, unit_price_minor, category) VALUES (?, ?, ?, ?)
                            ON CONFLICT(sku) DO NOTHING
                            """)) {
                        query.setString(1, part.sku());
                        query.setString(2, part.name());
                        query.setLong(3, Money.toMinorUnits(part.unitPrice()));
                        query.setString(4, part.category().name());
                        partCount += query.executeUpdate();
                    }
                    try (var query = connection.prepareStatement("SELECT id, sku, name, unit_price_minor, category FROM parts WHERE sku = ?")) {
                        query.setString(1, part.sku());
                        try (var rows = query.executeQuery()) {
                            if (!rows.next()) throw new SQLException("Не найдена запчасть после загрузки демоданных.");
                            savedParts.add(new Part(rows.getLong("id"), rows.getString("sku"), rows.getString("name"),
                                    Money.fromMinorUnits(rows.getLong("unit_price_minor")), PartCategory.valueOf(rows.getString("category"))));
                        }
                    }
                }

                int itemCount = 0;
                List<OrderSeed> orders = orders();
                for (int index = 0; index < orders.size(); index++) {
                    OrderSeed order = orders.get(index);
                    long deviceId = insertDevice(connection, order, index);
                    long orderId;
                    try (var query = connection.prepareStatement("""
                            INSERT INTO repair_orders(client_id, device_id, problem, created_at, status, technician_id)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)) {
                        query.setLong(1, clientIds.get(order.client()));
                        query.setLong(2, deviceId);
                        query.setString(3, "[Демо] " + order.problem());
                        query.setString(4, LocalDateTime.of(2026, 10, 1, 9, 0).plusHours(index * 6L).toString());
                        query.setString(5, order.status().name());
                        if (order.technician() < 0) query.setNull(6, Types.INTEGER);
                        else query.setLong(6, masterIds.get(order.technician()));
                        query.executeUpdate();
                        orderId = lastId(connection);
                    }
                    if (order.part() >= 0) {
                        Part part = savedParts.get(order.part());
                        int remaining = order.quantity();
                        long priceMinor = Money.toMinorUnits(part.unitPrice());
                        // A reused catalog price can be valid for one unit but overflow a multi-unit line.
                        while (remaining > 0) {
                            int quantity = priceMinor == 0 ? remaining : (int) Math.min(remaining, Long.MAX_VALUE / priceMinor);
                            insertItem(connection, orderId, new PartUsage(0, part.name(), quantity, part.unitPrice()));
                            remaining -= quantity;
                            itemCount++;
                        }
                        insertItem(connection, orderId, new ServiceItem(0, order.work(), 1, new BigDecimal(order.workPrice())));
                        itemCount++;
                        if (order.status() == RepairStatus.ISSUED) {
                            insertItem(connection, orderId, new ServiceItem(0, "Контрольное тестирование", 1, new BigDecimal("1500.50")));
                            itemCount++;
                        }
                    } else if (order.work() != null) {
                        insertItem(connection, orderId, new ServiceItem(0, order.work(), 1, new BigDecimal(order.workPrice())));
                        itemCount++;
                    }
                }
                connection.commit();
                return new SeedResult(true, clientCount, masterIds.size(), partCount, orders.size(), itemCount);
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        } catch (SQLException error) {
            throw new StorageException("Не удалось загрузить демонстрационные данные. Изменения отменены; можно повторить загрузку.", error);
        }
    }

    private static long lastId(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
            if (!rows.next()) throw new SQLException("Не получен номер добавленной записи.");
            return rows.getLong(1);
        }
    }

    private static long insertDevice(Connection connection, OrderSeed order, int index) throws SQLException {
        try (var query = connection.prepareStatement("INSERT INTO devices(type, manufacturer, model, serial_number) VALUES (?, ?, ?, ?)")) {
            query.setString(1, order.type().name());
            query.setString(2, order.brand());
            query.setString(3, order.model());
            query.setString(4, "DEMO-DEVICE-" + (index + 1));
            query.executeUpdate();
            return lastId(connection);
        }
    }

    private static void insertItem(Connection connection, long orderId, OrderItem item) throws SQLException {
        try (var query = connection.prepareStatement("""
                INSERT INTO order_items(order_id, type, name, quantity, unit_price_minor) VALUES (?, ?, ?, ?, ?)
                """)) {
            query.setLong(1, orderId);
            query.setString(2, item.type().name());
            query.setString(3, item.name());
            query.setInt(4, item.quantity());
            query.setLong(5, Money.toMinorUnits(item.unitPrice()));
            query.executeUpdate();
        }
    }

}
