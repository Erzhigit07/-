package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.Client;
import kz.servicecenter.repository.ClientRepository;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

public final class SqlServerClientRepository implements ClientRepository {
    private final SqlServerDatabase database;

    public SqlServerClientRepository(SqlServerDatabase database) { this.database = database; }

    @Override
    public Client insert(Client client) {
        if (client == null || client.id() != 0) throw new IllegalArgumentException("Можно добавить только нового клиента.");
        try (var connection = database.connect()) {
            return insert(connection, client);
        } catch (SQLException error) {
            throw clientError(error);
        }
    }

    private static Client insert(Connection connection, Client client) throws SQLException {
        long id = insertId(connection,
                "INSERT INTO dbo.clients(name, phone) OUTPUT INSERTED.id VALUES (?, ?)", client.name(), client.phone());
        return new Client(id, client.name(), client.phone());
    }

    @Override
    public Client update(Client expected, Client updated) {
        if (expected == null || updated == null || expected.id() <= 0 || expected.id() != updated.id()) {
            throw new IllegalArgumentException("Выберите сохранённого клиента.");
        }
        try (var connection = database.connect()) {
            int changed = execute(connection, """
                    UPDATE dbo.clients SET name = ?, phone = ? WHERE id = ? AND name = ? AND phone = ?
                    """, updated.name(), updated.phone(), expected.id(), expected.name(), expected.phone());
            if (changed != 1) {
                throw new IllegalStateException("Данные клиента уже изменены или клиент удалён. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException error) {
            throw clientError(error);
        }
    }

    @Override
    public List<Client> findAll() {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, name, phone FROM dbo.clients ORDER BY name, id");
             var rows = query.executeQuery()) {
            List<Client> clients = new ArrayList<>();
            while (rows.next()) clients.add(read(rows));
            return clients;
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить клиентов.", error);
        }
    }

    @Override
    public Optional<Client> findById(long id) {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, name, phone FROM dbo.clients WHERE id = ?", id);
             var rows = query.executeQuery()) {
            return rows.next() ? Optional.of(read(rows)) : Optional.empty();
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить клиента.", error);
        }
    }

    // Caller owns the order transaction. The unique (name, phone) index protects the missing-key range.
    static Client resolveForOrder(Connection connection, Client client) throws SQLException {
        if (connection.getAutoCommit()) throw new IllegalStateException("Создание заказа требует транзакции.");
        if (client.id() > 0) {
            try (var query = prepare(connection, """
                    SELECT id, name, phone FROM dbo.clients WITH (UPDLOCK, HOLDLOCK) WHERE id = ?
                    """, client.id()); var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("Клиент не найден. Обновите справочник.");
                return read(rows);
            }
        }
        try (var query = prepare(connection, """
                SELECT id, name, phone FROM dbo.clients WITH (UPDLOCK, HOLDLOCK) WHERE name = ? AND phone = ?
                """, client.name(), client.phone()); var rows = query.executeQuery()) {
            if (rows.next()) return read(rows);
        }
        return insert(connection, client);
    }

    private static Client read(ResultSet rows) throws SQLException {
        return new Client(rows.getLong("id"), rows.getString("name"), rows.getString("phone"));
    }

    private static RuntimeException clientError(SQLException error) {
        if (isDuplicate(error)) {
            return new IllegalArgumentException("Клиент с такими именем и телефоном уже существует. Выберите его в списке.", error);
        }
        return storageError("Не удалось сохранить клиента.", error);
    }
}
