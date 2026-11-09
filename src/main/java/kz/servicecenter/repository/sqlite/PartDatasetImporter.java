package kz.servicecenter.repository.sqlite;

import kz.servicecenter.model.Money;
import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.repository.StorageException;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Validates the complete source before opening a write transaction. */
public final class PartDatasetImporter {
    private static final Pattern NAME_EDGE_SPACES = Pattern.compile("\\A[\\p{javaWhitespace}\\p{Zs}]+|[\\p{javaWhitespace}\\p{Zs}]+\\z");
    private final Database database;

    public PartDatasetImporter(Database database) { this.database = database; }

    public record PreparedImport(String sourceSha256, BigDecimal rate, List<Part> parts,
                                 int sourceRows, int duplicateRows, int roundedPrices) {
        public PreparedImport {
            if (sourceSha256 == null || !sourceSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Некорректный SHA-256 источника.");
            }
            requireRate(rate);
            if (parts == null) throw new IllegalArgumentException("Не задан список запчастей.");
            parts = List.copyOf(parts);
            var skus = new HashSet<String>();
            for (Part part : parts) {
                if (part.id() != 0 || !skus.add(part.sku())) {
                    throw new IllegalArgumentException("Подготовленный импорт должен содержать новые запчасти с уникальными артикулами.");
                }
            }
            if (sourceRows < parts.size() || duplicateRows != sourceRows - parts.size()
                    || roundedPrices < 0 || roundedPrices > parts.size()) {
                throw new IllegalArgumentException("Некорректные счётчики подготовленного импорта.");
            }
        }
    }

    public record ImportResult(boolean imported, int added, int skipped) { }

    private record CsvRow(int line, List<String> fields) { }
    private record Candidate(BigDecimal timestamp, Part part, boolean rounded) { }

    public static PreparedImport prepare(Path csv, BigDecimal rate) {
        requireRate(rate);
        if (csv == null) throw new IllegalArgumentException("Выберите CSV-файл.");
        byte[] bytes;
        String source;
        try {
            bytes = Files.readAllBytes(csv);
            source = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (IOException error) {
            throw new IllegalArgumentException("Не удалось прочитать CSV в кодировке UTF-8: " + csv, error);
        }
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        List<CsvRow> rows = parseCsv(source);
        if (rows.isEmpty()) throw new IllegalArgumentException("CSV-файл пуст: отсутствует заголовок.");
        var headers = new HashMap<String, Integer>();
        List<String> header = rows.getFirst().fields();
        for (int i = 0; i < header.size(); i++) {
            String name = header.get(i);
            if (name.isBlank() || headers.putIfAbsent(name, i) != null) {
                throw csvError(rows.getFirst().line(), "Пустой или повторяющийся заголовок столбца.");
            }
        }
        for (String required : List.of("timestamp", "name", "product_number", "price")) {
            if (!headers.containsKey(required)) throw csvError(1, "Отсутствует обязательный столбец " + required + ".");
        }
        var selected = new LinkedHashMap<String, Candidate>();
        for (int i = 1; i < rows.size(); i++) {
            CsvRow row = rows.get(i);
            if (row.fields().size() != header.size()) {
                throw csvError(row.line(), "Количество полей не совпадает с заголовком.");
            }
            try {
                BigDecimal timestamp = new BigDecimal(row.fields().get(headers.get("timestamp")).strip());
                BigDecimal price = new BigDecimal(row.fields().get(headers.get("price")).strip());
                if (price.signum() < 0) throw new IllegalArgumentException("Исходная цена не может быть отрицательной.");
                BigDecimal converted = price.multiply(rate);
                BigDecimal rounded = converted.setScale(2, RoundingMode.HALF_UP);
                Part part = new Part(0, row.fields().get(headers.get("product_number")),
                        NAME_EDGE_SPACES.matcher(row.fields().get(headers.get("name"))).replaceAll(""), rounded,
                        PartCategory.fromDataset(headers.containsKey("category") ? row.fields().get(headers.get("category")) : null));
                Candidate candidate = new Candidate(timestamp, part, converted.compareTo(rounded) != 0);
                Candidate previous = selected.get(part.sku());
                if (previous == null || timestamp.compareTo(previous.timestamp()) >= 0) {
                    selected.put(part.sku(), candidate);
                }
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("CSV, строка " + row.line() + ": timestamp и price должны быть числами.", error);
            } catch (IllegalArgumentException | ArithmeticException error) {
                throw new IllegalArgumentException("CSV, строка " + row.line() + ": " + error.getMessage(), error);
            }
        }
        var parts = selected.values().stream().map(Candidate::part).toList();
        int roundedPrices = (int) selected.values().stream().filter(Candidate::rounded).count();
        return new PreparedImport(sha256(bytes), rate, parts, rows.size() - 1,
                rows.size() - 1 - parts.size(), roundedPrices);
    }

    public ImportResult load(PreparedImport prepared) {
        if (prepared == null) throw new IllegalArgumentException("Сначала подготовьте импорт CSV.");
        try (var connection = database.connect()) {
            connection.setAutoCommit(false);
            try {
                // The first write serializes concurrent imports of the same source.
                try (var query = connection.prepareStatement("""
                        INSERT INTO demo_data_batches(batch_key, applied_at) VALUES (?, ?)
                        ON CONFLICT(batch_key) DO NOTHING
                        """)) {
                    query.setString(1, "parts-csv:" + prepared.sourceSha256());
                    query.setString(2, LocalDateTime.now().toString());
                    if (query.executeUpdate() == 0) {
                        connection.commit();
                        return new ImportResult(false, 0, 0);
                    }
                }
                int added = 0;
                try (var query = connection.prepareStatement("""
                        INSERT INTO parts(sku, name, unit_price_minor, category) VALUES (?, ?, ?, ?)
                        ON CONFLICT(sku) DO NOTHING
                        """)) {
                    for (Part part : prepared.parts()) {
                        query.setString(1, part.sku());
                        query.setString(2, part.name());
                        query.setLong(3, Money.toMinorUnits(part.unitPrice()));
                        query.setString(4, part.category().name());
                        added += query.executeUpdate();
                    }
                }
                connection.commit();
                return new ImportResult(true, added, prepared.parts().size() - added);
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
                throw error;
            }
        } catch (SQLException error) {
            throw new StorageException("Не удалось импортировать запчасти. Изменения отменены; можно повторить импорт.", error);
        }
    }

    private static void requireRate(BigDecimal rate) {
        if (rate == null || rate.signum() <= 0) throw new IllegalArgumentException("Множитель пересчёта должен быть больше нуля.");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 недоступен.", error);
        }
    }

    private static IllegalArgumentException csvError(int line, String message) {
        return new IllegalArgumentException("CSV, строка " + line + ": " + message);
    }

    private static List<CsvRow> parseCsv(String text) {
        var rows = new ArrayList<CsvRow>();
        var fields = new ArrayList<String>();
        var field = new StringBuilder();
        // 0: field start, 1: unquoted, 2: quoted, 3: closing quote seen.
        int state = 0;
        int line = 1;
        int rowLine = 1;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (state == 2) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else state = 3;
                } else {
                    field.append(ch);
                    if (ch == '\r' || (ch == '\n' && (i == 0 || text.charAt(i - 1) != '\r'))) line++;
                }
            } else if (ch == ',' || ch == '\r' || ch == '\n') {
                fields.add(field.toString());
                field.setLength(0);
                state = 0;
                if (ch != ',') {
                    rows.add(new CsvRow(rowLine, List.copyOf(fields)));
                    fields.clear();
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    line++;
                    rowLine = line;
                }
            } else if (ch == '"' && state == 0) {
                state = 2;
            } else {
                if (state == 3 || ch == '"') throw csvError(line, "Некорректное расположение кавычек.");
                field.append(ch);
                state = 1;
            }
        }
        if (state == 2) throw csvError(rowLine, "Незакрытое поле в кавычках.");
        if (state != 0 || !fields.isEmpty()) {
            fields.add(field.toString());
            rows.add(new CsvRow(rowLine, List.copyOf(fields)));
        }
        return rows;
    }
}
