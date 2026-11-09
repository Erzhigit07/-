package kz.servicecenter.sqlserver;

import kz.servicecenter.CategoryContract;
import kz.servicecenter.model.*;
import kz.servicecenter.repository.*;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import kz.servicecenter.repository.sqlserver.*;
import org.junit.jupiter.api.Test;
import java.sql.Connection;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class SqlServerCategoryIntegrationTest extends SqlServerIntegrationSupport implements CategoryContract {
    public PartRepository catalog() { return parts; }
    public PartCategoryBackfill classifier() { return new PartCategoryBackfill(database); }
    public Connection categoryConnection() throws Exception { return checkedConnection(); }
    public void importCategories(PartDatasetImporter.PreparedImport source) { new SqlServerPartDatasetImporter(database).load(source); }
    public void failUpdates() throws Exception {
        executeChecked("CREATE TRIGGER dbo.qa_category_failure ON dbo.parts AFTER UPDATE AS BEGIN SET NOCOUNT ON; THROW 51004,'fail',1; END");
    }
    public void allowUpdates() throws Exception { executeChecked("DROP TRIGGER dbo.qa_category_failure"); }

    @Test void categoryMigrationRollsBackOnIndexConflictAndPreservesData() throws Exception {
        var old = parts.insert(new Part(0, "OLD", "Old", BigDecimal.TEN));
        executeChecked("INSERT INTO dbo.user_accounts VALUES (N'admin-fixture',N'admin',N'hash',N'ADMIN',NULL,0,0)");
        executeChecked("DROP INDEX IX_parts_category ON dbo.parts; ALTER TABLE dbo.parts DROP CONSTRAINT CK_parts_category,DF_parts_category;"
                + " ALTER TABLE dbo.parts DROP COLUMN category; UPDATE dbo.schema_version SET version=2;"
                + " CREATE INDEX IX_parts_category ON dbo.parts(sku)");
        try {
            assertThrows(StorageException.class, this::initializeChecked);
            try (var c = checkedConnection(); var q = c.createStatement();
                 var r = q.executeQuery("SELECT version,COL_LENGTH(N'dbo.parts',N'category') FROM dbo.schema_version")) {
                assertTrue(r.next()); assertEquals(2, r.getInt(1)); assertNull(r.getObject(2));
            }
        }
        finally {
            executeChecked("DROP INDEX IX_parts_category ON dbo.parts");
            initializeChecked();
        }
        initializeChecked();
        assertEquals(old, parts.findById(old.id()).orElseThrow());
        try (var c = checkedConnection(); var q = c.createStatement(); var r = q.executeQuery("SELECT password_hash FROM dbo.user_accounts")) {
            assertTrue(r.next()); assertEquals("hash", r.getString(1));
        }
    }
}
