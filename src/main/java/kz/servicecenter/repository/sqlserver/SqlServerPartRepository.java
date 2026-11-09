package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.Money;
import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.repository.PartRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

public final class SqlServerPartRepository implements PartRepository {
    private final SqlServerDatabase database;

    public SqlServerPartRepository(SqlServerDatabase database) { this.database = database; }

    @Override
    public Part insert(Part value) {
        if (value == null || value.id() != 0) throw new IllegalArgumentException("Можно добавить только новое комплектующее.");
        try (var connection = database.connect()) {
            long id = insertId(connection, """
                    INSERT INTO dbo.parts(sku, name, unit_price_minor, category) OUTPUT INSERTED.id VALUES (?, ?, ?, ?)
                    """, value.sku(), value.name(), Money.toMinorUnits(value.unitPrice()), value.category().name());
            return new Part(id, value.sku(), value.name(), value.unitPrice(), value.category());
        } catch (SQLException error) {
            throw partError(error);
        }
    }

    @Override
    public Part update(Part expected, Part updated) {
        if (expected == null || updated == null || expected.id() <= 0 || expected.id() != updated.id()) {
            throw new IllegalArgumentException("Выберите сохранённое комплектующее. Его номер нельзя изменять.");
        }
        try (var connection = database.connect()) {
            int changed = execute(connection, """
                    UPDATE dbo.parts SET sku = ?, name = ?, unit_price_minor = ?, category = ?
                    WHERE id = ? AND sku = ? AND name = ? AND unit_price_minor = ? AND category = ?
                    """, updated.sku(), updated.name(), Money.toMinorUnits(updated.unitPrice()), updated.category().name(), expected.id(),
                    expected.sku(), expected.name(), Money.toMinorUnits(expected.unitPrice()), expected.category().name());
            if (changed != 1) {
                throw new IllegalStateException("Данные комплектующего уже изменены или оно не найдено. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException error) {
            throw partError(error);
        }
    }

    @Override
    public List<Part> findAll() {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, sku, name, unit_price_minor, category FROM dbo.parts ORDER BY sku, id");
             var rows = query.executeQuery()) {
            List<Part> parts = new ArrayList<>();
            while (rows.next()) parts.add(read(rows));
            return parts;
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить комплектующие.", error);
        }
    }

    @Override
    public Optional<Part> findById(long id) {
        try (var connection = database.connect();
             var query = prepare(connection, "SELECT id, sku, name, unit_price_minor, category FROM dbo.parts WHERE id = ?", id);
             var rows = query.executeQuery()) {
            return rows.next() ? Optional.of(read(rows)) : Optional.empty();
        } catch (SQLException error) {
            throw storageError("Не удалось загрузить комплектующее.", error);
        }
    }

    private static Part read(ResultSet rows) throws SQLException {
        return new Part(rows.getLong("id"), rows.getString("sku"), rows.getString("name"),
                Money.fromMinorUnits(rows.getLong("unit_price_minor")), PartCategory.valueOf(rows.getString("category")));
    }

    private static RuntimeException partError(SQLException error) {
        if (isDuplicate(error)) {
            return new IllegalArgumentException("Комплектующее с таким артикулом уже существует. Выберите другой артикул.", error);
        }
        return storageError("Не удалось сохранить комплектующее.", error);
    }
}
