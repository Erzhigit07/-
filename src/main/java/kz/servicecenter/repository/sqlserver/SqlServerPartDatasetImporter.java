package kz.servicecenter.repository.sqlserver;

import kz.servicecenter.model.Money;
import kz.servicecenter.model.Part;
import kz.servicecenter.repository.sqlite.PartDatasetImporter.ImportResult;
import kz.servicecenter.repository.sqlite.PartDatasetImporter.PreparedImport;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import static kz.servicecenter.repository.sqlserver.SqlServerRepositorySupport.*;

/** Writes a fully validated CSV preparation; parsing and conversion remain shared with SQLite. */
public final class SqlServerPartDatasetImporter {
    private final SqlServerDatabase database;

    public SqlServerPartDatasetImporter(SqlServerDatabase database) { this.database = database; }

    public ImportResult load(PreparedImport prepared) {
        if (prepared == null) throw new IllegalArgumentException("Сначала подготовьте импорт CSV.");
        try (var connection = database.connect()) {
            connection.setAutoCommit(false);
            try {
                lockImports(connection);
                String batchKey = "parts-csv:" + prepared.sourceSha256();
                boolean imported;
                try (var query = prepare(connection, """
                        SELECT batch_key FROM dbo.demo_data_batches WITH (UPDLOCK, HOLDLOCK) WHERE batch_key = ?
                        """, batchKey); var rows = query.executeQuery()) {
                    imported = rows.next();
                }
                if (imported) {
                    connection.commit();
                    return new ImportResult(false, 0, 0);
                }
                execute(connection, "INSERT INTO dbo.demo_data_batches(batch_key, applied_at) VALUES (?, ?)",
                        batchKey, LocalDateTime.now().toString());
                int added = 0;
                try (var query = connection.prepareStatement("""
                        INSERT INTO dbo.parts(sku, name, unit_price_minor, category)
                        SELECT ?, ?, ?, ?
                        WHERE NOT EXISTS (SELECT 1 FROM dbo.parts WITH (UPDLOCK, HOLDLOCK) WHERE sku = ?)
                        """)) {
                    for (Part part : prepared.parts()) {
                        query.setNString(1, part.sku());
                        query.setNString(2, part.name());
                        query.setLong(3, Money.toMinorUnits(part.unitPrice()));
                        query.setNString(4, part.category().name());
                        query.setNString(5, part.sku());
                        added += query.executeUpdate();
                    }
                }
                connection.commit();
                return new ImportResult(true, added, prepared.parts().size() - added);
            } catch (SQLException | RuntimeException error) {
                rollback(connection, error);
                throw error;
            }
        } catch (SQLException error) {
            throw storageError("Не удалось импортировать запчасти в SQL Server. Изменения отменены; можно повторить импорт.", error);
        }
    }

    private static void lockImports(Connection connection) throws SQLException {
        // JDBC starts exactly one transaction here; explicit BEGIN under IMPLICIT_TRANSACTIONS can nest it.
        connection.setSavepoint("parts_csv_import");
        // A shared resource name serializes different files too, avoiding reversed SKU lock order.
        try (var query = prepare(connection, """
                DECLARE @result int;
                EXEC @result = sys.sp_getapplock @Resource = ?, @LockMode = 'Exclusive',
                    @LockOwner = 'Transaction', @LockTimeout = 15000, @DbPrincipal = 'public';
                SELECT @result;
                """, "kz.servicecenter.parts-csv"); var rows = query.executeQuery()) {
            if (!rows.next() || rows.getInt(1) < 0) {
                throw new SQLException("Не удалось заблокировать импорт запчастей. Повторите действие.");
            }
        }
    }
}
