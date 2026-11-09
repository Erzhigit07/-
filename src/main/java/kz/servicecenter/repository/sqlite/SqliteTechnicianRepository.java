package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.Technician;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.TechnicianRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SqliteTechnicianRepository implements TechnicianRepository {
    private final Database database;

    public SqliteTechnicianRepository(Database database) { this.database = database; }

    @Override
    public Technician insert(Technician technician) {
        if (technician.id() != 0) throw new IllegalArgumentException("Можно добавить только нового мастера.");
        try (var connection = database.connect();
             var query = connection.prepareStatement("INSERT INTO technicians(name, phone, specialization) VALUES (?, ?, ?)")) {
            query.setString(1, technician.name());
            query.setString(2, technician.phone());
            query.setString(3, technician.specialization());
            query.executeUpdate();
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
                if (!rows.next()) throw new SQLException("Не получен номер мастера.");
                return new Technician(rows.getLong(1), technician.name(), technician.phone(), technician.specialization());
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось сохранить мастера.", e);
        }
    }

    @Override
    public Technician update(Technician expected, Technician updated) {
        if (expected == null || updated == null || expected.id() <= 0 || expected.id() != updated.id()) {
            throw new IllegalArgumentException("Выберите сохранённого мастера. Номер мастера нельзя изменять.");
        }
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                UPDATE technicians SET name = ?, phone = ?, specialization = ?
                WHERE id = ? AND name = ? AND phone = ? AND specialization = ?
                """)) {
            query.setString(1, updated.name());
            query.setString(2, updated.phone());
            query.setString(3, updated.specialization());
            query.setLong(4, expected.id());
            query.setString(5, expected.name());
            query.setString(6, expected.phone());
            query.setString(7, expected.specialization());
            if (query.executeUpdate() != 1) {
                throw new IllegalStateException("Данные мастера уже изменены или мастер не найден. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException e) {
            throw new StorageException("Не удалось сохранить изменения мастера.", e);
        }
    }

    @Override
    public List<Technician> findAll() {
        try (var connection = database.connect();
             var query = connection.prepareStatement("SELECT id, name, phone, specialization FROM technicians ORDER BY name, id");
             var rows = query.executeQuery()) {
            List<Technician> technicians = new ArrayList<>();
            while (rows.next()) technicians.add(read(rows));
            return technicians;
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить мастеров.", e);
        }
    }

    @Override
    public Optional<Technician> findById(long id) {
        try (var connection = database.connect();
             var query = connection.prepareStatement("SELECT id, name, phone, specialization FROM technicians WHERE id = ?")) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить мастера.", e);
        }
    }

    private static Technician read(ResultSet rows) throws SQLException {
        return new Technician(rows.getLong("id"), rows.getString("name"), rows.getString("phone"), rows.getString("specialization"));
    }
}
