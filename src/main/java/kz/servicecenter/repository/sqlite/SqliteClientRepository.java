package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.Client;
import kz.servicecenter.repository.ClientRepository;
import kz.servicecenter.repository.StorageException;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SqliteClientRepository implements ClientRepository {
    private final Database database;

    public SqliteClientRepository(Database database) { this.database = database; }

    @Override
    public Client insert(Client client) {
        if (client.id() != 0) throw new IllegalArgumentException("Можно добавить только нового клиента.");
        try (var connection = database.connect();
             var query = connection.prepareStatement("INSERT INTO clients(name, phone) VALUES (?, ?)")) {
            query.setString(1, client.name());
            query.setString(2, client.phone());
            query.executeUpdate();
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
                if (!rows.next()) throw new SQLException("Не получен номер клиента.");
                return new Client(rows.getLong(1), client.name(), client.phone());
            }
        } catch (SQLException e) {
            throw storageError(e);
        }
    }

    @Override
    public Client update(Client expected, Client updated) {
        if (expected.id() <= 0 || expected.id() != updated.id()) throw new IllegalArgumentException("Выберите сохранённого клиента.");
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                UPDATE clients SET name = ?, phone = ? WHERE id = ? AND name = ? AND phone = ?
                """)) {
            query.setString(1, updated.name());
            query.setString(2, updated.phone());
            query.setLong(3, expected.id());
            query.setString(4, expected.name());
            query.setString(5, expected.phone());
            if (query.executeUpdate() != 1) {
                throw new IllegalStateException("Данные клиента уже изменены или клиент удалён. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException e) {
            throw storageError(e);
        }
    }

    @Override
    public List<Client> findAll() {
        try (var connection = database.connect();
             var query = connection.prepareStatement("SELECT id, name, phone FROM clients ORDER BY name, id");
             var rows = query.executeQuery()) {
            List<Client> clients = new ArrayList<>();
            while (rows.next()) clients.add(read(rows));
            return clients;
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить клиентов.", e);
        }
    }

    @Override
    public Optional<Client> findById(long id) {
        try (var connection = database.connect()) {
            return findById(connection, id);
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить клиента.", e);
        }
    }

    // Вызывается внутри транзакции создания заказа: не открывает отдельное соединение.
    static Client resolveForOrder(Connection connection, Client client) throws SQLException {
        if (client.id() > 0) {
            return findById(connection, client.id())
                    .orElseThrow(() -> new IllegalArgumentException("Клиент не найден. Обновите справочник."));
        }
        try (var query = connection.prepareStatement("INSERT INTO clients(name, phone) VALUES (?, ?) ON CONFLICT(name, phone) DO NOTHING")) {
            query.setString(1, client.name());
            query.setString(2, client.phone());
            query.executeUpdate();
        }
        try (var query = connection.prepareStatement("SELECT id, name, phone FROM clients WHERE name = ? AND phone = ?")) {
            query.setString(1, client.name());
            query.setString(2, client.phone());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("Клиент не найден после сохранения.");
                return read(rows);
            }
        }
    }

    private static Optional<Client> findById(Connection connection, long id) throws SQLException {
        try (var query = connection.prepareStatement("SELECT id, name, phone FROM clients WHERE id = ?")) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        }
    }

    private static Client read(ResultSet rows) throws SQLException {
        return new Client(rows.getLong("id"), rows.getString("name"), rows.getString("phone"));
    }

    private static RuntimeException storageError(SQLException error) {
        if (error.getErrorCode() == 19) {
            return new IllegalArgumentException("Клиент с такими именем и телефоном уже существует. Выберите его в списке.", error);
        }
        return new StorageException("Не удалось сохранить клиента.", error);
    }
}
