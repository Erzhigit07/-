package kz.servicecenter.security;

import kz.servicecenter.repository.*;
import kz.servicecenter.repository.sqlite.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.sql.Connection;
import static org.junit.jupiter.api.Assertions.*;

class SqliteAuthenticationTest implements AuthenticationContract {
    @TempDir Path directory;
    private Database database;
    @BeforeEach void initialize() { database = new Database(directory.resolve("auth.db")); database.initialize(); }
    public AccountRepository accounts() { return new JdbcAccountRepository(database); }
    public ClientRepository clientRepository() { return new SqliteClientRepository(database); }
    public RepairOrderRepository orderRepository() { return new SqliteRepairOrderRepository(database); }
    public TechnicianRepository technicianRepository() { return new SqliteTechnicianRepository(database); }
    public PartRepository partRepository() { return new SqlitePartRepository(database); }
    public Connection authConnection() throws Exception { return database.connect(); }

    @Test void failedAccountInsertRollsBackTheNewClient() throws Exception {
        try (var connection = authConnection(); var query = connection.createStatement()) {
            query.execute("CREATE TRIGGER fail_account AFTER INSERT ON user_accounts BEGIN SELECT RAISE(ABORT,'test failure'); END");
        }
        assertThrows(RuntimeException.class, () -> auth().register("user_01", password(), "Name", "1"));
        assertEquals(0, count("clients"));
        assertEquals(0, count("user_accounts"));
    }

    @Test void upgradesVersionThreeWithoutChangingBusinessRowsAndRollsBackConflicts() throws Exception {
        var existing = clientRepository().insert(new kz.servicecenter.model.Client("Existing", "1"));
        try (var connection = authConnection(); var query = connection.createStatement()) {
            query.execute("DROP TABLE user_accounts");
            query.execute("PRAGMA user_version=3");
            query.execute("DROP INDEX idx_parts_category");
            query.execute("ALTER TABLE parts DROP COLUMN category");
            query.execute("CREATE TABLE user_accounts(sentinel TEXT)");
            query.execute("INSERT INTO user_accounts VALUES ('keep')");
        }
        assertThrows(StorageException.class, database::initialize);
        try (var connection = authConnection(); var query = connection.createStatement()) {
            try (var rows = query.executeQuery("PRAGMA user_version")) { rows.next(); assertEquals(3, rows.getInt(1)); }
            try (var rows = query.executeQuery("SELECT sentinel FROM user_accounts")) { rows.next(); assertEquals("keep", rows.getString(1)); }
            query.execute("DROP TABLE user_accounts");
        }
        database.initialize(); database.initialize();
        assertEquals(existing, clientRepository().findById(existing.id()).orElseThrow());
        assertEquals(0, count("user_accounts"));
    }
}
