package kz.servicecenter;

import kz.servicecenter.config.RepositoryFactory;
import kz.servicecenter.config.StorageSettings;
import kz.servicecenter.model.Client;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class StorageSettingsTest {
    @TempDir Path directory;

    private static Properties properties(String... pairs) {
        var result = new Properties();
        for (int i = 0; i < pairs.length; i += 2) result.setProperty(pairs[i], pairs[i + 1]);
        return result;
    }

    @Test void sqliteIsTheDefaultAndDoesNotNeedSqlServerCredentials() {
        var settings = new StorageSettings(new Properties(), Map.of(), new Properties());
        assertEquals(StorageSettings.Backend.SQLITE, settings.backend());
        assertEquals(Path.of("data/service-center.db"), settings.sqliteFile());
    }

    @Test void explicitOverridesTakePriorityOverFilesWithoutMutatingTheirInputs() {
        var file = properties("db.type", "sqlite", "sqlserver.host", "file-host");
        var system = properties("servicecenter.sqlserver.host", "system-host");
        var settings = new StorageSettings(file, Map.of("SERVICECENTER_DB_TYPE", "SQLSERVER",
                "SERVICECENTER_SQLSERVER_HOST", "environment-host"), system);
        file.setProperty("db.type", "invalid");
        system.setProperty("servicecenter.sqlserver.host", "later-change");
        assertEquals(StorageSettings.Backend.SQLSERVER, settings.backend());
        assertEquals("system-host", settings.value("sqlserver.host", ""));
    }

    @Test void sqlCredentialsArePassedAsPropertiesAndPasswordWhitespaceIsPreserved() {
        var settings = new StorageSettings(properties("sqlserver.user", " app ",
                "sqlserver.password", " secret;{} value "), Map.of(), new Properties());
        var jdbc = settings.sqlServerProperties();
        assertEquals("app", jdbc.getProperty("user"));
        assertEquals(" secret;{} value ", jdbc.getProperty("password"));
        assertEquals("RepairServiceCenter", jdbc.getProperty("databaseName"));
        assertEquals("true", jdbc.getProperty("encrypt"));
        assertEquals("false", jdbc.getProperty("trustServerCertificate"));
        jdbc.setProperty("password", "changed");
        assertEquals(" secret;{} value ", settings.sqlServerProperties().getProperty("password"));
    }

    @Test void windowsAuthenticationDoesNotRequireAnSqlPassword() {
        var settings = new StorageSettings(properties("sqlserver.integratedSecurity", "true"), Map.of(), new Properties());
        var jdbc = settings.sqlServerProperties();
        assertEquals("true", jdbc.getProperty("integratedSecurity"));
        assertFalse(jdbc.containsKey("password"));
        assertFalse(jdbc.containsKey("user"));
    }

    @Test void invalidBackendPortAndBooleanFailBeforeAnyConnection() {
        assertThrows(IllegalArgumentException.class, () -> new StorageSettings(properties("db.type", "unknown"),
                Map.of(), new Properties()).backend());
        for (var port : new String[]{"0", "65536", "text", ""}) {
            assertThrows(IllegalArgumentException.class, () -> new StorageSettings(properties("sqlserver.port", port),
                    Map.of(), new Properties()).sqlServerProperties());
        }
        assertThrows(IllegalArgumentException.class, () -> new StorageSettings(properties("sqlserver.encrypt", "perhaps"),
                Map.of(), new Properties()).sqlServerProperties());
    }

    @Test void unrelatedDatabasesAndMissingCredentialsAreRejected() {
        for (var name : new String[]{"", "MASTER", "model", "msdb", "tempdb", "AdventureWorks2008"}) {
            assertThrows(IllegalArgumentException.class, () -> new StorageSettings(properties("sqlserver.database", name),
                    Map.of(), new Properties()).sqlServerDatabaseName());
        }
        assertThrows(IllegalArgumentException.class, () -> new StorageSettings(new Properties(), Map.of(),
                new Properties()).sqlServerProperties());
    }

    @Test void sqliteFactoryWiresAllRepositoriesAndTheDemoActionSurvivesReopening() {
        var settings = new StorageSettings(properties("sqlite.file", directory.resolve("factory.db").toString()),
                Map.of(), new Properties());
        var storage = RepositoryFactory.open(settings);
        assertEquals("SQLite", storage.description());
        var existing = storage.clients().insert(new Client("Сохранённый клиент", "000"));
        assertTrue(storage.demoLoader().get().startsWith("Демоданные добавлены"));
        assertEquals(13, storage.clients().findAll().size());
        assertEquals(6, storage.technicians().findAll().size());
        assertEquals(12, storage.parts().findAll().size());
        assertEquals(18, storage.orders().findAll().size());
        var reopened = RepositoryFactory.open(settings);
        assertTrue(reopened.demoLoader().get().startsWith("Демоданные уже загружены"));
        assertEquals(existing, reopened.clients().findById(existing.id()).orElseThrow());
        assertEquals(18, reopened.orders().findAll().size());
    }
}
