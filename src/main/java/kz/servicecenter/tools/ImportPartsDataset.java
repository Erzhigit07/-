package kz.servicecenter.tools;

import kz.servicecenter.config.StorageSettings;
import kz.servicecenter.repository.sqlite.Database;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import kz.servicecenter.repository.sqlserver.SqlServerPartDatasetImporter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Explicit CSV import entry point; normal application startup never imports a file. */
public final class ImportPartsDataset {
    private ImportPartsDataset() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("Укажите аргументы: путь-к-CSV курс-в-тенге путь-к-SQLite (или --sqlserver). "
                    + "Например: datasets/ComponentesPC_Scraper_DataSet.csv 501.68 data/service-center.db");
        }
        Path source = Path.of(args[0]).toAbsolutePath().normalize();
        boolean sqlServer = "--sqlserver".equals(args[2]);
        Path target = sqlServer ? null : Path.of(args[2]).toAbsolutePath().normalize();
        if (source.equals(target)) throw new IllegalArgumentException("CSV и база должны быть разными файлами.");
        var prepared = PartDatasetImporter.prepare(source, new BigDecimal(args[1].strip().replace(',', '.')));
        System.out.println("Строк в CSV: " + prepared.sourceRows() + "; уникальных артикулов: " + prepared.parts().size()
                + "; повторов: " + prepared.duplicateRows() + ".");
        System.out.println("Множитель в тенге: " + prepared.rate().toPlainString() + "; округление HALF_UP до двух знаков после умножения.");

        PartDatasetImporter.ImportResult result;
        if (sqlServer) {
            var database = StorageSettings.load().sqlServerDatabase();
            database.initialize();
            result = new SqlServerPartDatasetImporter(database).load(prepared);
        } else {
            boolean existing = Files.isRegularFile(target);
            var database = new Database(target);
            if (existing) {
                Path backupDirectory = target.getParent().resolve("backups");
                Files.createDirectories(backupDirectory);
                Path backup = backupDirectory.resolve("service-center-before-csv-"
                        + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".db");
                try (var connection = database.connect(); var query = connection.prepareStatement("VACUUM INTO ?")) {
                    query.setString(1, backup.toString());
                    query.execute();
                }
                System.out.println("Резервная копия: " + backup);
            }
            database.initialize();
            result = new PartDatasetImporter(database).load(prepared);
        }
        if (!result.imported()) {
            System.out.println("Этот CSV уже загружен. Данные и прежние цены сохранены; повторный запуск с другим курсом их не меняет.");
            return;
        }
        System.out.println("Добавлено запчастей: " + result.added() + "; существующих артикулов сохранено: " + result.skipped() + ".");
        Path report = sqlServer
                ? Path.of("data", "imports", "parts-SQL-Server-" + prepared.sourceSha256() + "-" + java.util.UUID.randomUUID() + ".txt")
                : target.getParent().resolve("imports").resolve("parts-" + prepared.sourceSha256() + ".txt");
        try {
            Files.createDirectories(report.getParent());
            String content = (sqlServer ? "backend=SQL Server\n" : "")
                    + "source=" + source.getFileName() + "\nsha256=" + prepared.sourceSha256()
                    + "\nsource_currency=not specified\ntarget_currency=KZT\nrate=" + prepared.rate().toPlainString()
                    + "\nrounding=HALF_UP, 2 decimals after multiplication"
                    + "\ndeduplication=maximum numeric timestamp; last CSV record on tie"
                    + "\nname_cleanup=remove edge whitespace including non-breaking spaces; preserve internal text"
                    + "\nsource_rows=" + prepared.sourceRows() + "\nunique_parts=" + prepared.parts().size()
                    + "\nduplicate_rows=" + prepared.duplicateRows() + "\nrounded_prices=" + prepared.roundedPrices()
                    + "\nadded=" + result.added() + "\nexisting_preserved=" + result.skipped() + "\n";
            Files.writeString(report, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            System.out.println("Отчёт об импорте: " + report);
        } catch (java.io.IOException error) {
            System.err.println("Импорт сохранён, но отчёт не записан: " + error.getMessage());
        }
    }
}
