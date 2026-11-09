package kz.servicecenter.tools;

import kz.servicecenter.config.StorageSettings;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlserver.SqliteDataTransfer;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.SQLException;

/** Explicit CLI; destination is configured separately, db.type is never changed. */
public final class MigrateSqliteToSqlServer {
    private MigrateSqliteToSqlServer() { }

    public static void main(String[] args) {
        int status = run(args, System.out, System.err);
        if (status != 0) System.exit(status);
    }

    /** Returns 0 for success/no-op, 2 for invalid input/configuration, 1 for I/O/SQL failure. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 1) {
            err.println("Использование: MigrateSqliteToSqlServer <путь-к-существующей-SQLite.db>");
            return 2;
        }
        try {
            var destination = StorageSettings.load().sqlServerDatabase();
            var prepared = SqliteDataTransfer.prepare(Path.of(args[0]));
            out.println("Исходная SQLite: " + prepared.sourceFile());
            out.println("Согласованная резервная копия: " + prepared.backupFile());
            out.println("SHA-256 канонических данных: " + prepared.contentSha256());
            prepared.rowCounts().forEach((table, count) -> out.println(table + ": " + count));
            var result = new SqliteDataTransfer(destination).transfer(prepared);
            if (result.transferred()) {
                out.println("Перенос завершён. Все 7 таблиц сверены до COMMIT; идентификаторы и суммы сохранены.");
            } else {
                out.println("Перенос уже завершён ранее. Повторная запись не выполнялась; данные SQL Server сохранены.");
                if (!result.sourceMatchesCompletedTransfer()) {
                    out.println("Указанный источник или его содержимое отличаются от завершённого переноса. Новые изменения НЕ перенесены; добавочный перенос не поддерживается.");
                }
            }
            out.println("Маркер: " + result.completionMarker());
            out.println("Дата завершения: " + result.completedAt());
            out.println("Исходная SQLite и настройка db.type не изменены.");
            return 0;
        } catch (SqliteDataTransfer.TransferValidationException error) {
            err.println(error.getMessage());
            return 2;
        } catch (IllegalArgumentException error) {
            err.println("Некорректный путь или настройки SQL Server. Проверьте локальную конфигурацию и переменные окружения.");
            return 2;
        } catch (IOException error) {
            err.println("Не удалось создать или прочитать резервную копию. Проверьте файл и права доступа.");
            return 1;
        } catch (SQLException | StorageException error) {
            // Driver errors may contain connection details: never print URLs, causes or stacks.
            err.println("Ошибка SQL при переносе. При ошибке до COMMIT изменения откатываются. Если связь потеряна во время COMMIT, повторный запуск проверит маркер завершения.");
            return 1;
        } catch (RuntimeException error) {
            err.println("Перенос прерван. Проверьте окружение; повторный запуск безопасно проверит маркер завершения.");
            return 1;
        }
    }
}
