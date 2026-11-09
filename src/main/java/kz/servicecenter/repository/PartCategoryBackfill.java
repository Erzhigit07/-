package kz.servicecenter.repository;

import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.repository.sqlite.Database;
import kz.servicecenter.repository.sqlite.PartDatasetImporter.PreparedImport;
import kz.servicecenter.repository.sqlserver.SqlServerDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.LinkedHashMap;

/** Explicit one-time classification of an existing catalog. Never writes prices or order items. */
public final class PartCategoryBackfill {
    @FunctionalInterface private interface Connections { Connection open() throws SQLException; }
    private final Connections connections;
    private final boolean sqlServer;
    public record Result(boolean applied, int updated) { }
    public PartCategoryBackfill(Database database) { connections = database::connect; sqlServer = false; }
    public PartCategoryBackfill(SqlServerDatabase database) { connections = database::connect; sqlServer = true; }

    public Result apply(PreparedImport source) {
        if (source == null) throw new IllegalArgumentException("Сначала подготовьте CSV.");
        var categories = new LinkedHashMap<String, PartCategory>();
        for (Part part : source.parts()) categories.put(part.sku(), part.category());
        for (Part part : DemoDataset.parts()) categories.putIfAbsent(part.sku(), part.category());
        String key = "part-categories-v1:" + source.sourceSha256();
        try (var connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                if (sqlServer) {
                    connection.setSavepoint();
                    try (var query = connection.createStatement()) {
                        query.execute("""
                                DECLARE @r int;
                                EXEC @r=sys.sp_getapplock @Resource=N'kz.servicecenter.parts-csv',
                                    @LockMode='Exclusive',@LockOwner='Transaction',@LockTimeout=15000;
                                IF @r<0 THROW 51061,N'Повторите распределение категорий позже.',1;
                                """);
                    }
                }
                // Claim the marker before updating parts; SQLite obtains its write lock here.
                String claim = sqlServer ? """
                        INSERT INTO demo_data_batches(batch_key,applied_at)
                        SELECT ?,? WHERE NOT EXISTS
                        (SELECT 1 FROM demo_data_batches WITH (UPDLOCK,HOLDLOCK) WHERE batch_key=?)
                        """ : "INSERT INTO demo_data_batches(batch_key,applied_at) VALUES (?,?) ON CONFLICT(batch_key) DO NOTHING";
                try (var query = connection.prepareStatement(claim)) {
                    text(query, 1, key); text(query, 2, Instant.now().toString());
                    if (sqlServer) text(query, 3, key);
                    if (query.executeUpdate() == 0) { connection.commit(); return new Result(false, 0); }
                }
                int updated = 0;
                try (var query = connection.prepareStatement("UPDATE parts SET category=? WHERE sku=? AND category='OTHER'")) {
                    for (var entry : categories.entrySet()) {
                        if (entry.getValue() == PartCategory.OTHER) continue;
                        text(query, 1, entry.getValue().name()); text(query, 2, entry.getKey());
                        updated += query.executeUpdate();
                    }
                }
                connection.commit();
                return new Result(true, updated);
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); } catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        } catch (SQLException error) { throw new StorageException("Не удалось распределить комплектующие по категориям. Изменения отменены.", error); }
    }

    private void text(PreparedStatement query, int index, String value) throws SQLException {
        if (sqlServer) query.setNString(index, value); else query.setString(index, value);
    }
}
