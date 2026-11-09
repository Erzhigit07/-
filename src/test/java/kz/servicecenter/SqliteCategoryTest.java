package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.*;
import kz.servicecenter.repository.sqlite.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.sql.Connection;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.*;

class SqliteCategoryTest implements CategoryContract {
    @TempDir Path directory;
    Database database;
    @BeforeEach void initialize() { database = new Database(directory.resolve("categories.db")); database.initialize(); }
    public PartRepository catalog() { return new SqlitePartRepository(database); }
    public PartCategoryBackfill classifier() { return new PartCategoryBackfill(database); }
    public Connection categoryConnection() throws Exception { return database.connect(); }
    public void importCategories(PartDatasetImporter.PreparedImport source) { new PartDatasetImporter(database).load(source); }
    public void failUpdates() throws Exception {
        execute("CREATE TRIGGER qa_category_failure AFTER UPDATE ON parts BEGIN SELECT RAISE(ABORT,'fail'); END");
    }
    public void allowUpdates() throws Exception { execute("DROP TRIGGER qa_category_failure"); }
    private void execute(String sql) throws Exception { try (var c = categoryConnection(); var q = c.createStatement()) { q.execute(sql); } }

    @Test void categoryMigrationIsAtomicAndPreservesRowsAndAccounts() throws Exception {
        var old = catalog().insert(new Part(0, "OLD", "Old", BigDecimal.TEN));
        execute("INSERT INTO user_accounts VALUES ('admin-fixture','admin','hash','ADMIN',NULL,0,0)");
        execute("DROP INDEX idx_parts_category");
        execute("ALTER TABLE parts DROP COLUMN category");
        execute("PRAGMA user_version=4");
        execute("CREATE INDEX idx_parts_category ON clients(name)");
        assertThrows(StorageException.class, database::initialize);
        try (var c = categoryConnection(); var q = c.createStatement(); var r = q.executeQuery("PRAGMA user_version")) {
            r.next(); assertEquals(4, r.getInt(1));
        }
        execute("DROP INDEX idx_parts_category");
        database.initialize(); database.initialize();
        assertEquals(old, catalog().findById(old.id()).orElseThrow());
        try (var c = categoryConnection(); var q = c.createStatement(); var r = q.executeQuery("SELECT password_hash FROM user_accounts")) {
            assertTrue(r.next()); assertEquals("hash", r.getString(1));
        }
    }
}
