package kz.servicecenter.sqlserver;

import kz.servicecenter.repository.*;
import kz.servicecenter.security.AuthenticationContract;
import org.junit.jupiter.api.Test;
import java.sql.Connection;
import static org.junit.jupiter.api.Assertions.*;

class SqlServerAuthenticationIntegrationTest extends SqlServerIntegrationSupport implements AuthenticationContract {
    public AccountRepository accounts() { return new JdbcAccountRepository(database); }
    public ClientRepository clientRepository() { return clients; }
    public RepairOrderRepository orderRepository() { return orders; }
    public TechnicianRepository technicianRepository() { return technicians; }
    public PartRepository partRepository() { return parts; }
    public Connection authConnection() throws Exception { return checkedConnection(); }

    @Test void failedAccountInsertRollsBackTheNewClient() throws Exception {
        executeChecked("CREATE TRIGGER dbo.qa_fail_account ON dbo.user_accounts AFTER INSERT AS BEGIN "
                + "SET NOCOUNT ON; THROW 51004,'test failure',1; END");
        try {
            assertThrows(RuntimeException.class, () -> auth().register("user_01", password(), "Name", "1"));
            assertEquals(0, count("clients"));
            assertEquals(0, count("user_accounts"));
        } finally { executeChecked("DROP TRIGGER dbo.qa_fail_account"); }
    }

    @Test void upgradesVersionOneInPlaceAndPreservesBusinessRows() throws Exception {
        var client = clients.insert(new kz.servicecenter.model.Client("Existing", "1"));
        executeChecked("DROP TABLE dbo.user_accounts; DROP INDEX IX_parts_category ON dbo.parts; ALTER TABLE dbo.parts DROP CONSTRAINT CK_parts_category,DF_parts_category; ALTER TABLE dbo.parts DROP COLUMN category; UPDATE dbo.schema_version SET version=1");
        try {
            initializeChecked();
            initializeChecked();
            assertEquals(client, clients.findById(client.id()).orElseThrow());
            assertEquals(0, count("user_accounts"));
        } finally { initializeChecked(); }
    }
}
