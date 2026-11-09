package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.Money;
import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.repository.PartRepository;
import kz.servicecenter.repository.StorageException;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class SqlitePartRepository implements PartRepository {
    private final Database database;

    public SqlitePartRepository(Database database) { this.database = database; }

    @Override
    public Part insert(Part value) {
        if (value == null || value.id() != 0) throw new IllegalArgumentException("Можно добавить только новое комплектующее.");
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                INSERT INTO parts(sku, name, unit_price_minor, category) VALUES (?, ?, ?, ?)
                """)) {
            query.setString(1, value.sku());
            query.setString(2, value.name());
            query.setLong(3, Money.toMinorUnits(value.unitPrice()));
            query.setString(4, value.category().name());
            query.executeUpdate();
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT last_insert_rowid()")) {
                if (!rows.next()) throw new SQLException("Не получен номер комплектующего.");
                return new Part(rows.getLong(1), value.sku(), value.name(), value.unitPrice(), value.category());
            }
        } catch (SQLException e) {
            throw storageError(e);
        }
    }

    @Override
    public Part update(Part expected, Part updated) {
        if (expected == null || updated == null || expected.id() <= 0 || expected.id() != updated.id()) {
            throw new IllegalArgumentException("Выберите сохранённое комплектующее. Его номер нельзя изменять.");
        }
        try (var connection = database.connect(); var query = connection.prepareStatement("""
                UPDATE parts SET sku = ?, name = ?, unit_price_minor = ?, category = ?
                WHERE id = ? AND sku = ? AND name = ? AND unit_price_minor = ? AND category = ?
                """)) {
            query.setString(1, updated.sku());
            query.setString(2, updated.name());
            query.setLong(3, Money.toMinorUnits(updated.unitPrice()));
            query.setString(4, updated.category().name());
            query.setLong(5, expected.id());
            query.setString(6, expected.sku());
            query.setString(7, expected.name());
            query.setLong(8, Money.toMinorUnits(expected.unitPrice()));
            query.setString(9, expected.category().name());
            if (query.executeUpdate() != 1) {
                throw new IllegalStateException("Данные комплектующего уже изменены или оно не найдено. Обновите список и повторите правку.");
            }
            return updated;
        } catch (SQLException e) {
            throw storageError(e);
        }
    }

    @Override
    public List<Part> findAll() {
        try (var connection = database.connect();
             var query = connection.prepareStatement("SELECT id, sku, name, unit_price_minor, category FROM parts ORDER BY sku, id");
             var rows = query.executeQuery()) {
            List<Part> parts = new ArrayList<>();
            while (rows.next()) parts.add(read(rows));
            return parts;
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить комплектующие.", e);
        }
    }

    @Override
    public Optional<Part> findById(long id) {
        try (var connection = database.connect();
             var query = connection.prepareStatement("SELECT id, sku, name, unit_price_minor, category FROM parts WHERE id = ?")) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("Не удалось загрузить комплектующее.", e);
        }
    }

    private static Part read(ResultSet rows) throws SQLException {
        return new Part(rows.getLong("id"), rows.getString("sku"), rows.getString("name"),
                Money.fromMinorUnits(rows.getLong("unit_price_minor")), PartCategory.valueOf(rows.getString("category")));
    }

    private static RuntimeException storageError(SQLException error) {
        if (error instanceof SQLiteException sqlite && sqlite.getResultCode() == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE) {
            return new IllegalArgumentException("Комплектующее с таким артикулом уже существует. Выберите другой артикул.", error);
        }
        return new StorageException("Не удалось сохранить комплектующее.", error);
    }
}
