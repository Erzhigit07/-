package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.Technician;
import kz.servicecenter.repository.TechnicianRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

public final class SqlServerTechnicianRepository implements TechnicianRepository {
    private final SqlServerDatabase database;

    public SqlServerTechnicianRepository(SqlServerDatabase database) { this.database = database; }

    @Override
    public Technician insert(Technician technician) {
        if (technician == null || technician.id() != 0) throw new IllegalArgumentException("Можно добавить только нового мастера.");
        try (var connection = database.connect()) {
            long id = insertId(connection, """
                    INSERT INTO dbo.technicians(name, phone, specialization) OUTPUT INSERTED.id VALUES (?, ?, ?)
                    """, technician.name(), technician.phone(), technician.specialization());
            return new Technician(id, technician.name(), technician.phone(), technician.specialization());
        } catch (SQLException error) {
            throw storageError("Не удалось сохранить мастера.", error);
        }
    }

    @Override
    public Technician update(Technician expected, Technician updated) {
        if (expected == null || updated == null || expected.id() <= 0 || expected.id() != updated.id()) {
            throw new IllegalArgumentException("Выберите сохранённого мастера. Номер мастера нельзя изменять.");
        }
        try (var connection = database.connect()) {
            int changed = execute(connection, """
                    UPDATE dbo.technicians SET name = ?, phone = ?, specialization = ?
                    WHERE id = ? AND name = ? AND phone = ? AND specialization = ?
                    """, updated.name(), updated.phone(), updated.specialization(), expected.id(),
                    expected.name(), expected.phone(), expected.specialization());
            if (changed != 1) {
                throw new IllegalStateException("Данные мастера уже изменены или мастер не найден. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException error) {
            throw storageError("Не удалось сохранить изменения мастера.", error);
        }
    }

    @Override
    public List<Technician> findAll() {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, name, phone, specialization FROM dbo.technicians ORDER BY name, id");
             var rows = query.executeQuery()) {
            List<Technician> technicians = new ArrayList<>();
            while (rows.next()) technicians.add(read(rows));
            return technicians;
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить мастеров.", error);
        }
    }

    @Override
    public Optional<Technician> findById(long id) {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, name, phone, specialization FROM dbo.technicians WHERE id = ?", id);
             var rows = query.executeQuery()) {
            return rows.next() ? Optional.of(read(rows)) : Optional.empty();
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить мастера.", error);
        }
    }

    private static Technician read(ResultSet rows) throws SQLException {
        return new Technician(rows.getLong("id"), rows.getString("name"), rows.getString("phone"), rows.getString("specialization"));
    }
}
