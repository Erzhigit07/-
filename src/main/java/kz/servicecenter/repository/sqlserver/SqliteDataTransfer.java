package kz.servicecenter.repository.sqlserver;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Explicit one-time transfer, never used during normal application startup. */
public final class SqliteDataTransfer {
    public static final String COMPLETION_PREFIX = "sqlite-transfer-v1:";
    private static final int BATCH_SIZE = 250;
    private final SqlServerDatabase destination;

    private record Column(String name, int sqlType, int maxLength, boolean nullable) { }
    private record Table(String name, List<Column> columns, boolean identity) {
        String columnNames() { return String.join(",", columns.stream().map(Column::name).toList()); }
    }
    private static Column text(String name, int length) { return new Column(name, Types.NVARCHAR, length, false); }
    private static Column number(String name) { return new Column(name, Types.BIGINT, 0, false); }
    private static Table table(String name, Column... columns) { return new Table(name, List.of(columns), true); }
    // Parent-first insertion order. Names are fixed code constants, never user SQL identifiers.
    private static final List<Table> TABLES = List.of(
            table("clients", number("id"), text("name", 450), text("phone", 256)),
            table("technicians", number("id"), text("name", 450), text("phone", 256), text("specialization", -1)),
            table("devices", number("id"), text("type", 32), text("manufacturer", 450), text("model", 450), text("serial_number", 450)),
            table("repair_orders", number("id"), number("client_id"), number("device_id"), text("problem", -1),
                    text("created_at", 40), text("status", 32), new Column("technician_id", Types.BIGINT, 0, true)),
            table("order_items", number("id"), number("order_id"), text("type", 32), text("name", -1),
                    new Column("quantity", Types.INTEGER, 0, false), number("unit_price_minor")),
            table("parts", number("id"), text("sku", 160), text("name", -1), number("unit_price_minor"), text("category", 32)),
            new Table("user_accounts", List.of(text("id", 36), text("login", 64), text("password_hash", 256),
                    text("role", 16), new Column("client_id", Types.BIGINT, 0, true),
                    new Column("failed_attempts", Types.INTEGER, 0, false), number("locked_until")), false),
            new Table("demo_data_batches", List.of(text("batch_key", 450), text("applied_at", 40)), false));

    /** A validated immutable snapshot. Rows are kept private so callers cannot alter prepared data. */
    public static final class PreparedTransfer {
        private final Path sourceFile;
        private final Path backupFile;
        private final Map<String, List<List<Object>>> rows;
        private final Map<String, Long> counts;
        private final Map<String, Long> identityHighWaterMarks;
        private final String contentSha256;
        private final String marker;

        private PreparedTransfer(Path source, Path backup, Map<String, List<List<Object>>> rows, Map<String, Long> identityHighWaterMarks) throws IOException {
            this.sourceFile = source;
            this.backupFile = backup;
            this.rows = Collections.unmodifiableMap(new LinkedHashMap<>(rows));
            var counts = new LinkedHashMap<String, Long>();
            rows.forEach((table, values) -> counts.put(table, (long) values.size()));
            this.counts = Collections.unmodifiableMap(counts);
            this.identityHighWaterMarks = Collections.unmodifiableMap(new LinkedHashMap<>(identityHighWaterMarks));
            this.contentSha256 = fingerprint(rows, identityHighWaterMarks);
            this.marker = COMPLETION_PREFIX + contentSha256 + ":source:" + hash(source.toString());
        }
        public Path sourceFile() { return sourceFile; }
        public Path backupFile() { return backupFile; }
        public Map<String, Long> rowCounts() { return counts; }
        public Map<String, Long> identityHighWaterMarks() { return identityHighWaterMarks; }
        /** SHA-256 of canonical typed rows, independent of VACUUM file layout/backup filename. */
        public String contentSha256() { return contentSha256; }
        public String completionMarker() { return marker; }
    }

    public record TransferResult(boolean transferred, boolean sourceMatchesCompletedTransfer,
                                 Path sourceFile, Path backupFile, Map<String, Long> sourceRowCounts,
                                 String contentSha256, String completionMarker, String completedAt) {
        public TransferResult { sourceRowCounts = Collections.unmodifiableMap(new LinkedHashMap<>(sourceRowCounts)); }
    }

    /** Contains only controlled validation text (no JDBC URLs, credentials or row contents). */
    public static final class TransferValidationException extends IllegalArgumentException {
        private TransferValidationException(String message) { super(message); }
    }

    public SqliteDataTransfer(SqlServerDatabase destination) {
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    /** Creates and validates a consistent SQLite backup without connecting to SQL Server. */
    public static PreparedTransfer prepare(Path sqliteFile) throws IOException, SQLException {
        Objects.requireNonNull(sqliteFile, "sqliteFile");
        if (!Files.isRegularFile(sqliteFile)) throw invalid("Исходный файл SQLite не найден; новая пустая база не будет создана.");
        Path source = sqliteFile.toRealPath();
        Path backupDirectory = source.getParent().resolve("backups");
        Files.createDirectories(backupDirectory);
        // Reserve a unique empty file. VACUUM INTO permits an existing zero-length target.
        Path backup = Files.createFile(backupDirectory.resolve("sqlite-to-sqlserver-" + UUID.randomUUID() + ".db"));
        try (var connection = openReadOnly(source); var query = connection.prepareStatement("VACUUM INTO ?")) {
            query.setQueryTimeout(120);
            query.setString(1, backup.toString());
            query.execute();
        }
        // VACUUM INTO includes committed WAL contents; do not copy the raw main .db file.
        // A failed/partial backup is retained for diagnosis and is never passed to transfer().
        try (var connection = openReadOnly(backup)) {
            connection.setAutoCommit(false);
            int version = checkSqlite(connection);
            var rows = new LinkedHashMap<String, List<List<Object>>>();
            for (Table table : TABLES) rows.put(table.name(),
                    version == 3 && table.name().equals("user_accounts") ? List.of() : readRows(connection, table, false, version < 5));
            validateSource(rows);
            return new PreparedTransfer(source, backup, rows, readIdentityHighWaterMarks(connection, rows));
        }
    }

    public TransferResult transfer(Path sqliteFile) throws IOException, SQLException {
        return transfer(prepare(sqliteFile));
    }

    /**
     * Initializes the selected SQL schema first, then transfers all eight tables in one
     * transaction. Requires ALTER for IDENTITY_INSERT; DBCC CHECKIDENT additionally requires
     * a table owner/db_ddladmin/db_owner when SQLite's deleted AUTOINCREMENT ids exceed MAX(id).
     * the normal repair_app role is deliberately insufficient. Never changes db.type.
     */
    public TransferResult transfer(PreparedTransfer source) throws SQLException {
        Objects.requireNonNull(source, "source");
        destination.initialize();
        try (var connection = destination.connect()) {
            connection.setAutoCommit(false);
            try {
                // Start the JDBC transaction without creating a nested T-SQL BEGIN level.
                connection.setSavepoint();
                execute(connection, """
                        DECLARE @lock_result int;
                        EXEC @lock_result = sys.sp_getapplock
                            @Resource=N'kz.servicecenter.sqlite-transfer', @LockMode='Exclusive',
                            @LockOwner='Transaction', @LockTimeout=15000, @DbPrincipal='public';
                        IF @lock_result < 0 THROW 51050, N'Не удалось заблокировать перенос. Повторите позже.', 1;
                        """);
                var counts = lockAndCount(connection);
                var marker = existingMarker(connection);
                if (marker != null) {
                    connection.commit();
                    return result(source, false, source.marker.equals(marker.get(0)), marker.get(0), marker.get(1));
                }
                for (var entry : counts.entrySet()) {
                    if (entry.getValue() != 0) throw invalid("Целевая БД не пуста: таблица " + entry.getKey()
                            + ". Перенос разрешён только в пустую БД; существующие записи не изменены.");
                }
                for (Table table : TABLES) insertRows(connection, table, source.rows.get(table.name()));
                for (Table table : TABLES) {
                    if (table.identity()) preserveIdentity(connection, table, source.identityHighWaterMarks.get(table.name()), source.rows.get(table.name()).isEmpty());
                }
                // Compare exact strings, NULLs and integral minor units, not merely totals.
                // Java key ordering avoids differences between SQLite BINARY and SQL BIN2.
                for (Table table : TABLES) {
                    var actual = readRows(connection, table, true);
                    if (!source.rows.get(table.name()).equals(actual)) {
                        throw invalid("Контрольная сверка таблицы " + table.name() + " не прошла. Перенос отменён.");
                    }
                }
                String completedAt = Instant.now().toString();
                try (var query = connection.prepareStatement("INSERT INTO dbo.demo_data_batches(batch_key,applied_at) VALUES (?,?)")) {
                    query.setNString(1, source.marker);
                    query.setNString(2, completedAt);
                    if (query.executeUpdate() != 1) throw new SQLException("Не удалось записать маркер завершения переноса.");
                }
                connection.commit();
                return result(source, true, true, source.marker, completedAt);
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); } catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        }
    }

    private static TransferResult result(PreparedTransfer source, boolean transferred, boolean matches, String marker, String completedAt) {
        return new TransferResult(transferred, matches, source.sourceFile, source.backupFile, source.counts,
                source.contentSha256, marker, completedAt);
    }

    private static Connection openReadOnly(Path file) throws SQLException {
        // URI escaping handles spaces, Unicode, '?' and '#'; mode=ro prevents source creation/write.
        var connection = DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro");
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=15000");
            return connection;
        } catch (SQLException error) {
            try { connection.close(); } catch (SQLException closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    private static int checkSqlite(Connection connection) throws SQLException {
        int version;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next() || rows.getInt(1) < 3 || rows.getInt(1) > 5) throw invalid("Нужна SQLite-схема версии 3, 4 или 5. Обновите её приложением отдельно; перенос не меняет исходную схему.");
            version = rows.getInt(1);
        }
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA quick_check")) {
            if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next()) throw invalid("Проверка целостности копии SQLite не прошла.");
        }
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
            if (rows.next()) throw invalid("В копии SQLite обнаружены нарушенные связи между таблицами.");
        }
        for (Table table : TABLES) {
            if (version == 3 && table.name().equals("user_accounts")) continue;
            try (var query = connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
                query.setString(1, table.name());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw invalid("В SQLite отсутствует обязательная таблица " + table.name() + ".");
                }
            }
        }
        return version;
    }

    private static Map<String, Long> lockAndCount(Connection connection) throws SQLException {
        var counts = new LinkedHashMap<String, Long>();
        // Lock the marker table first, matching the demo/import loaders. Table locks also
        // exclude ordinary application writes that do not participate in our applock.
        var order = new ArrayList<>(TABLES);
        Collections.rotate(order, 1);
        for (Table table : order) {
            try (var query = connection.createStatement(); var rows = query.executeQuery(
                    "SELECT COUNT_BIG(*) FROM dbo." + table.name() + " WITH (TABLOCKX,HOLDLOCK)")) {
                if (!rows.next()) throw new SQLException("Не удалось проверить целевую таблицу.");
                counts.put(table.name(), rows.getLong(1));
            }
        }
        return counts;
    }

    private static List<String> existingMarker(Connection connection) throws SQLException {
        List<String> found = null;
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT batch_key,applied_at FROM dbo.demo_data_batches")) {
            while (rows.next()) {
                String key = rows.getString(1);
                if (!key.startsWith(COMPLETION_PREFIX)) continue;
                if (found != null || !key.matches("sqlite-transfer-v1:[0-9a-f]{64}:source:[0-9a-f]{64}")) {
                    throw invalid("В целевой БД неоднозначный маркер переноса; автоматическое продолжение запрещено.");
                }
                String timestamp = rows.getString(2);
                try { Instant.parse(timestamp); }
                catch (RuntimeException error) { throw invalid("Некорректная дата маркера переноса; автоматическое продолжение запрещено."); }
                found = List.of(key, timestamp);
            }
        }
        return found;
    }

    private static List<List<Object>> readRows(Connection connection, Table table, boolean sqlServer) throws SQLException {
        return readRows(connection, table, sqlServer, false);
    }

    private static List<List<Object>> readRows(Connection connection, Table table, boolean sqlServer, boolean legacyParts) throws SQLException {
        var result = new ArrayList<List<Object>>();
        String columns = legacyParts && table.name().equals("parts")
                ? "id,sku,name,unit_price_minor,'OTHER' AS category" : table.columnNames();
        String sql = "SELECT " + columns + " FROM " + (sqlServer ? "dbo." : "") + table.name();
        try (var query = connection.createStatement(); var rows = query.executeQuery(sql)) {
            while (rows.next()) {
                var row = new ArrayList<Object>();
                for (int i = 0; i < table.columns().size(); i++) {
                    Column column = table.columns().get(i);
                    Object value = rows.getObject(i + 1);
                    if (value == null) {
                        if (!column.nullable()) throw invalid("NULL в обязательном поле " + table.name() + "." + column.name() + ".");
                    } else if (column.sqlType() == Types.NVARCHAR) {
                        if (!(value instanceof String)) throw invalid("Ожидался текст в " + table.name() + "." + column.name() + ".");
                        String text = (String) value;
                        int limit = column.maxLength() > 0 ? column.maxLength() : 1_073_741_823; // NVARCHAR(MAX) byte limit / 2.
                        if (text.length() > limit) {
                            throw invalid("Поле " + table.name() + "." + column.name() + ", строка " + (result.size() + 1)
                                    + ": длина " + text.length() + " превышает лимит SQL Server " + limit
                                    + " UTF-16 единиц. Данные не обрезаются.");
                        }
                    } else {
                        if (!(value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte)) {
                            throw invalid("Ожидалось целое число без преобразования в " + table.name() + "." + column.name() + ".");
                        }
                        long number = ((Number) value).longValue();
                        if (column.sqlType() == Types.INTEGER && (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE)) {
                            throw invalid("Число не помещается в INT: " + table.name() + "." + column.name() + ".");
                        }
                        value = number;
                    }
                    row.add(value);
                }
                // List.copyOf cannot represent a nullable technician_id.
                result.add(Collections.unmodifiableList(row));
            }
        }
        Comparator<List<Object>> keyOrder = table.identity()
                ? Comparator.comparingLong(row -> (Long) row.getFirst())
                : Comparator.comparing(row -> (String) row.getFirst());
        result.sort(keyOrder);
        for (int i = 1; i < result.size(); i++) {
            if (keyOrder.compare(result.get(i - 1), result.get(i)) == 0) throw invalid("Повтор первичного ключа в " + table.name() + ".");
        }
        return Collections.unmodifiableList(result);
    }

    private static void validateSource(Map<String, List<List<Object>>> rows) {
        for (Table table : TABLES) {
            for (var row : rows.get(table.name())) {
                if (table.identity() && (Long) row.getFirst() <= 0) throw invalid("Неположительный сохранённый id в " + table.name() + ".");
                if (table.name().equals("order_items")) {
                    long quantity = (Long) row.get(4), price = (Long) row.get(5);
                    if (quantity <= 0 || price < 0 || price > Long.MAX_VALUE / quantity) throw invalid("Недопустимое количество или сумма позиции в order_items.");
                }
                if (table.name().equals("parts") && (Long) row.get(3) < 0) throw invalid("Отрицательная цена в parts.");
                if (table.name().equals("demo_data_batches") && ((String) row.getFirst()).startsWith(COMPLETION_PREFIX)) {
                    throw invalid("SQLite содержит зарезервированный маркер SQL-переноса. Такая копия не принимается автоматически.");
                }
            }
        }
    }

    private static Map<String, Long> readIdentityHighWaterMarks(Connection connection, Map<String, List<List<Object>>> rows) throws SQLException {
        var marks = new LinkedHashMap<String, Long>();
        for (Table table : TABLES) {
            if (table.identity()) {
                var values = rows.get(table.name());
                marks.put(table.name(), values.isEmpty() ? 0L : (Long) values.getLast().getFirst());
            }
        }
        try (var statement = connection.createStatement();
             var tables = statement.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='sqlite_sequence'")) {
            if (!tables.next()) return marks;
        }
        var seen = new java.util.HashSet<String>();
        try (var statement = connection.createStatement(); var sequences = statement.executeQuery("SELECT name,seq FROM sqlite_sequence")) {
            while (sequences.next()) {
                String table = sequences.getString(1);
                if (!marks.containsKey(table)) continue;
                Object value = sequences.getObject(2);
                if (!seen.add(table) || !(value instanceof Long || value instanceof Integer) || ((Number) value).longValue() < 0) {
                    throw invalid("Некорректная последовательность SQLite для " + table + ".");
                }
                long lastUsed = ((Number) value).longValue();
                if (lastUsed == Long.MAX_VALUE && rows.get(table).isEmpty()) {
                    throw invalid("Последовательность " + table + " исчерпала BIGINT; безопасный следующий номер не существует.");
                }
                marks.put(table, Math.max(marks.get(table), lastUsed));
            }
        }
        return marks;
    }

    private static void insertRows(Connection connection, Table table, List<List<Object>> rows) throws SQLException {
        if (rows.isEmpty()) return;
        boolean identityOn = false;
        Throwable failure = null;
        try {
            if (table.identity()) {
                execute(connection, "SET IDENTITY_INSERT dbo." + table.name() + " ON");
                identityOn = true;
            }
            String placeholders = String.join(",", Collections.nCopies(table.columns().size(), "?"));
            try (var query = connection.prepareStatement("INSERT INTO dbo." + table.name() + "(" + table.columnNames() + ") VALUES (" + placeholders + ")")) {
                query.setQueryTimeout(60);
                int pending = 0;
                for (var row : rows) {
                    for (int i = 0; i < row.size(); i++) bind(query, i + 1, table.columns().get(i), row.get(i));
                    query.addBatch();
                    if (++pending == BATCH_SIZE) { checkBatch(query.executeBatch()); query.clearBatch(); pending = 0; }
                }
                if (pending > 0) checkBatch(query.executeBatch());
            }
        } catch (SQLException | RuntimeException error) {
            failure = error;
            throw error;
        } finally {
            if (identityOn) {
                try { execute(connection, "SET IDENTITY_INSERT dbo." + table.name() + " OFF"); }
                catch (SQLException | RuntimeException error) {
                    if (failure != null) failure.addSuppressed(error); else throw error;
                }
            }
        }
    }

    private static void preserveIdentity(Connection connection, Table table, long sourceHighWaterMark, boolean empty) throws SQLException {
        Long current;
        try (var query = connection.prepareStatement("SELECT CONVERT(bigint,last_value) FROM sys.identity_columns WHERE object_id=OBJECT_ID(?) AND name=N'id'")) {
            query.setNString(1, "dbo." + table.name());
            try (var values = query.executeQuery()) {
                if (!values.next()) throw invalid("Не найден IDENTITY в целевой таблице " + table.name() + ".");
                long value = values.getLong(1);
                current = values.wasNull() ? null : value;
            }
        }
        if (sourceHighWaterMark == 0 || (current != null && current >= sourceHighWaterMark)) return;
        // Explicit positive IDENTITY_INSERT normally advances last_value without DBCC.
        // Reseed only for a deleted SQLite AUTOINCREMENT high-water mark. An untouched,
        // empty SQL table uses the reseed value itself for its next INSERT, not value+1.
        long seed = empty && current == null ? Math.addExact(sourceHighWaterMark, 1) : sourceHighWaterMark;
        try {
            execute(connection, "DBCC CHECKIDENT ('dbo." + table.name() + "', RESEED, " + seed + ") WITH NO_INFOMSGS");
        } catch (SQLException error) {
            throw new SQLException("Не удалось сохранить последовательность " + table.name()
                    + ": для DBCC CHECKIDENT нужны права владельца таблицы/db_ddladmin/db_owner. Перенос откатывается.", error.getSQLState(), error.getErrorCode(), error);
        }
    }

    private static void bind(PreparedStatement query, int index, Column column, Object value) throws SQLException {
        if (value == null) query.setNull(index, column.sqlType());
        else if (column.sqlType() == Types.NVARCHAR) query.setNString(index, (String) value);
        else if (column.sqlType() == Types.INTEGER) query.setInt(index, Math.toIntExact((Long) value));
        else query.setLong(index, (Long) value);
    }

    private static void checkBatch(int[] changes) throws SQLException {
        for (int count : changes) {
            if (count != 1 && count != Statement.SUCCESS_NO_INFO) throw new SQLException("Пакетная вставка переноса не выполнена полностью.");
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var query = connection.createStatement()) { query.setQueryTimeout(60); query.execute(sql); }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 недоступен.", impossible); }
    }

    private static String hash(String value) {
        return HexFormat.of().formatHex(sha256().digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String fingerprint(Map<String, List<List<Object>>> rows, Map<String, Long> identityHighWaterMarks) throws IOException {
        var digest = sha256();
        try (var output = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            for (Table table : TABLES) {
                // Keep fingerprints of pre-authentication data stable when no accounts exist.
                if (table.name().equals("user_accounts") && rows.get(table.name()).isEmpty()) continue;
                // All-OTHER catalog keeps the exact pre-category fingerprint for old completion markers.
                boolean legacyParts = table.name().equals("parts")
                        && rows.get(table.name()).stream().allMatch(row -> "OTHER".equals(row.getLast()));
                int columns = table.columns().size() - (legacyParts ? 1 : 0);
                output.writeUTF(table.name());
                output.writeInt(columns);
                output.writeLong(rows.get(table.name()).size());
                output.writeLong(identityHighWaterMarks.getOrDefault(table.name(), 0L));
                for (var row : rows.get(table.name())) {
                    for (Object value : row.subList(0, columns)) {
                        if (value == null) output.writeByte(0);
                        else if (value instanceof Long number) { output.writeByte(1); output.writeLong(number); }
                        else {
                            output.writeByte(2);
                            // UTF-16 code units are exact, including any unusual characters;
                            // delimit fields with lengths so concatenation cannot collide.
                            String text = (String) value;
                            output.writeInt(text.length());
                            for (int i = 0; i < text.length(); i++) output.writeChar(text.charAt(i));
                        }
                    }
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static TransferValidationException invalid(String message) { return new TransferValidationException(message); }
}
