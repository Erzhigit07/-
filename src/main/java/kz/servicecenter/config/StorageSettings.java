package kz.servicecenter.config;

import kz.servicecenter.repository.sqlserver.SqlServerDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Local secrets, environment and system overrides never appear in diagnostic output. */
public final class StorageSettings {
    public enum Backend { SQLITE, SQLSERVER }
    private final Properties values;
    private final Map<String, String> environment;
    private final Properties system;

    public StorageSettings(Properties values, Map<String, String> environment, Properties system) {
        this.values = new Properties();
        this.values.putAll(values);
        this.environment = Map.copyOf(environment);
        this.system = new Properties();
        this.system.putAll(system);
    }

    public static StorageSettings load() {
        String configured = System.getProperty("servicecenter.config", System.getenv().getOrDefault("SERVICECENTER_CONFIG", "config/application.properties"));
        Path file = Path.of(configured);
        Properties values = new Properties();
        readIfPresent(file, values);
        readIfPresent(file.resolveSibling("application.local.properties"), values);
        return new StorageSettings(values, System.getenv(), System.getProperties());
    }

    private static void readIfPresent(Path file, Properties values) {
        if (!Files.exists(file)) return;
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { values.load(reader); }
        catch (IOException e) { throw new IllegalArgumentException("Не удалось прочитать настройки подключения: " + file, e); }
    }

    public String value(String key, String fallback) {
        String sys = system.getProperty("servicecenter." + key);
        if (sys != null) return sys;
        String env = environment.get("SERVICECENTER_" + key.toUpperCase(Locale.ROOT).replace('.', '_'));
        return env == null ? values.getProperty(key, fallback) : env;
    }

    public Backend backend() {
        return switch (value("db.type", "sqlite").strip().toLowerCase(Locale.ROOT)) {
            case "sqlite" -> Backend.SQLITE;
            case "sqlserver" -> Backend.SQLSERVER;
            default -> throw new IllegalArgumentException("db.type должен быть sqlite или sqlserver.");
        };
    }

    public Path sqliteFile() { return Path.of(value("sqlite.file", "data/service-center.db")); }

    public String sqlServerDatabaseName() {
        String name = value("sqlserver.database", "RepairServiceCenter").strip();
        if (name.isBlank() || name.length() > 128) throw new IllegalArgumentException("Укажите имя проектной базы SQL Server.");
        if (java.util.Set.of("master", "model", "msdb", "tempdb", "adventureworks2008").contains(name.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Для приложения нужна отдельная проектная база SQL Server.");
        }
        return name;
    }

    public Properties sqlServerProperties() {
        Properties result = new Properties();
        result.setProperty("serverName", value("sqlserver.host", "localhost").strip());
        String port = value("sqlserver.port", "1433").strip();
        try { if (Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535) throw new NumberFormatException(); }
        catch (NumberFormatException error) { throw new IllegalArgumentException("Порт SQL Server должен быть числом от 1 до 65535."); }
        result.setProperty("portNumber", port);
        result.setProperty("databaseName", sqlServerDatabaseName());
        result.setProperty("encrypt", Boolean.toString(booleanValue("sqlserver.encrypt", true)));
        result.setProperty("trustServerCertificate", Boolean.toString(booleanValue("sqlserver.trustServerCertificate", false)));
        result.setProperty("applicationName", "RepairServiceCenter");
        result.setProperty("loginTimeout", "8");
        result.setProperty("socketTimeout", "30000");
        boolean integrated = booleanValue("sqlserver.integratedSecurity", false);
        result.setProperty("integratedSecurity", Boolean.toString(integrated));
        if (!integrated) {
            String user = value("sqlserver.user", "").strip();
            String password = value("sqlserver.password", "");
            if (user.isEmpty() || password.isEmpty()) throw new IllegalArgumentException("Задайте SERVICECENTER_SQLSERVER_USER и SERVICECENTER_SQLSERVER_PASSWORD либо локальные настройки SQL Server.");
            result.setProperty("user", user);
            result.setProperty("password", password);
        }
        return result;
    }

    private boolean booleanValue(String key, boolean fallback) {
        return switch (value(key, Boolean.toString(fallback)).strip().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Настройка " + key + " должна быть true или false.");
        };
    }

    public SqlServerDatabase sqlServerDatabase() { return new SqlServerDatabase("jdbc:sqlserver://", sqlServerProperties()); }
}
