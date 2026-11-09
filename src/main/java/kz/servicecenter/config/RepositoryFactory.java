package kz.servicecenter.config;

import kz.servicecenter.repository.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.repository.sqlserver.*;
import java.util.function.Supplier;

public final class RepositoryFactory {
    private RepositoryFactory() { }

    public record Storage(ClientRepository clients, TechnicianRepository technicians,
                          PartRepository parts, RepairOrderRepository orders,
                          AccountRepository accounts,
                          Supplier<String> demoLoader, String description) { }

    public static Storage open(StorageSettings settings) {
        if (settings.backend() == StorageSettings.Backend.SQLITE) {
            var db = new Database(settings.sqliteFile());
            db.initialize();
            return new Storage(new SqliteClientRepository(db), new SqliteTechnicianRepository(db),
                    new SqlitePartRepository(db), new SqliteRepairOrderRepository(db),
                    new JdbcAccountRepository(db),
                    () -> seedMessage(new DemoDataSeeder(db).load()), "SQLite");
        }
        var db = settings.sqlServerDatabase();
        db.initialize();
        return new Storage(new SqlServerClientRepository(db), new SqlServerTechnicianRepository(db),
                new SqlServerPartRepository(db), new SqlServerRepairOrderRepository(db),
                new JdbcAccountRepository(db),
                () -> seedMessage(new SqlServerDemoDataSeeder(db).load()), "SQL Server · " + settings.sqlServerDatabaseName());
    }

    private static String seedMessage(DemoDataSeeder.SeedResult result) {
        return result.inserted()
                ? "Демоданные добавлены: клиентов — " + result.clients() + ", мастеров — " + result.technicians()
                  + ", комплектующих — " + result.parts() + ", заказов — " + result.orders() + ", позиций — " + result.items() + "."
                : "Демоданные уже загружены. Повторная загрузка не создаёт копий и сохраняет ваши правки.";
    }
}
