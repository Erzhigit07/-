package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.DemoDataset.OrderSeed;
import kz.servicecenter.repository.sqlite.DemoDataSeeder;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import static kz.servicecenter.repository.DemoDataset.*;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

/** Loads the same fictional dataset as SQLite, once per database. */
public final class SqlServerDemoDataSeeder {
    private static final String BATCH_KEY = "repair-center-demo-v1";
    private final SqlServerDatabase database;

    public SqlServerDemoDataSeeder(SqlServerDatabase database) { this.database = database; }

    public DemoDataSeeder.SeedResult load() {
        try (var connection = database.connect()) {
            connection.setAutoCommit(false);
            try {
                // Serialize both existing and missing batch keys before any data writes.
                if (!claimBatch(connection)) {
                    connection.commit();
                    return new DemoDataSeeder.SeedResult(false, 0, 0, 0, 0, 0);
                }

                int clientCount = 0;
                var clientIds = new ArrayList<Long>();
                for (Client client : clients()) {
                    Long existingId = findClient(connection, client);
                    if (existingId != null) {
                        clientIds.add(existingId);
                    } else {
                        clientIds.add(insertId(connection, """
                                INSERT INTO dbo.clients(name, phone) OUTPUT INSERTED.id VALUES (?, ?)
                                """, client.name(), client.phone()));
                        clientCount++;
                    }
                }

                var masterIds = new ArrayList<Long>();
                for (Technician master : technicians()) {
                    masterIds.add(insertId(connection, """
                            INSERT INTO dbo.technicians(name, phone, specialization) OUTPUT INSERTED.id VALUES (?, ?, ?)
                            """, master.name(), master.phone(), master.specialization()));
                }

                int partCount = 0;
                var savedParts = new ArrayList<Part>();
                for (Part part : parts()) {
                    Part existing = findPart(connection, part.sku());
                    if (existing != null) {
                        savedParts.add(existing);
                    } else {
                        long id = insertId(connection, """
                                INSERT INTO dbo.parts(sku, name, unit_price_minor, category) OUTPUT INSERTED.id VALUES (?, ?, ?, ?)
                                """, part.sku(), part.name(), Money.toMinorUnits(part.unitPrice()), part.category().name());
                        savedParts.add(new Part(id, part.sku(), part.name(), part.unitPrice(), part.category()));
                        partCount++;
                    }
                }

                int itemCount = 0;
                var orders = orders();
                for (int index = 0; index < orders.size(); index++) {
                    OrderSeed order = orders.get(index);
                    long deviceId = insertId(connection, """
                            INSERT INTO dbo.devices(type, manufacturer, model, serial_number)
                            OUTPUT INSERTED.id VALUES (?, ?, ?, ?)
                            """, order.type().name(), order.brand(), order.model(), "DEMO-DEVICE-" + (index + 1));
                    long orderId = insertId(connection, """
                            INSERT INTO dbo.repair_orders(client_id, device_id, problem, created_at, status, technician_id)
                            OUTPUT INSERTED.id VALUES (?, ?, ?, ?, ?, ?)
                            """, clientIds.get(order.client()), deviceId, "[Демо] " + order.problem(),
                            LocalDateTime.of(2026, 10, 1, 9, 0).plusHours(index * 6L).toString(), order.status().name(),
                            order.technician() < 0 ? null : masterIds.get(order.technician()));
                    if (order.part() >= 0) {
                        Part part = savedParts.get(order.part());
                        int remaining = order.quantity();
                        long priceMinor = Money.toMinorUnits(part.unitPrice());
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
                return new DemoDataSeeder.SeedResult(true, clientCount, masterIds.size(), partCount, orders.size(), itemCount);
            } catch (SQLException | RuntimeException error) {
                rollback(connection, error);
                throw error;
            }
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить демонстрационные данные. Изменения отменены; можно повторить загрузку.", error);
        }
    }

    private static boolean claimBatch(Connection connection) throws SQLException {
        try (var query = prepare(connection, """
                SELECT batch_key FROM dbo.demo_data_batches WITH (UPDLOCK, HOLDLOCK) WHERE batch_key = ?
                """, BATCH_KEY); var rows = query.executeQuery()) {
            if (rows.next()) return false;
        }
        execute(connection, "INSERT INTO dbo.demo_data_batches(batch_key, applied_at) VALUES (?, ?)",
                BATCH_KEY, LocalDateTime.now().toString());
        return true;
    }

    private static Long findClient(Connection connection, Client client) throws SQLException {
        try (var query = prepare(connection, """
                SELECT id FROM dbo.clients WITH (UPDLOCK, HOLDLOCK) WHERE name = ? AND phone = ?
                """, client.name(), client.phone()); var rows = query.executeQuery()) {
            return rows.next() ? rows.getLong("id") : null;
        }
    }

    private static Part findPart(Connection connection, String sku) throws SQLException {
        try (var query = prepare(connection, """
                SELECT id, sku, name, unit_price_minor, category FROM dbo.parts WITH (UPDLOCK, HOLDLOCK) WHERE sku = ?
                """, sku); var rows = query.executeQuery()) {
            return rows.next() ? new Part(rows.getLong("id"), rows.getString("sku"), rows.getString("name"),
                    Money.fromMinorUnits(rows.getLong("unit_price_minor")), PartCategory.valueOf(rows.getString("category"))) : null;
        }
    }

    private static void insertItem(Connection connection, long orderId, OrderItem item) throws SQLException {
        insertId(connection, """
                INSERT INTO dbo.order_items(order_id, type, name, quantity, unit_price_minor)
                OUTPUT INSERTED.id VALUES (?, ?, ?, ?, ?)
                """, orderId, item.type().name(), item.name(), item.quantity(), Money.toMinorUnits(item.unitPrice()));
    }
}
