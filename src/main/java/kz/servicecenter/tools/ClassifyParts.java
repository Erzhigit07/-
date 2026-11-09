package kz.servicecenter.tools;

import kz.servicecenter.config.StorageSettings;
import kz.servicecenter.repository.PartCategoryBackfill;
import kz.servicecenter.repository.sqlite.Database;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import java.math.BigDecimal;
import java.nio.file.Path;

/** Local data maintenance command. The existing prices are never updated. */
public final class ClassifyParts {
    public static void main(String[] args) {
        if (args.length != 2 || !(args[1].equals("--sqlite") || args[1].equals("--sqlserver"))) {
            System.err.println("ClassifyParts <CSV> --sqlite|--sqlserver"); System.exit(2);
        }
        try {
            // A neutral preparation rate validates the source; this command uses only SKU/category.
            var prepared = PartDatasetImporter.prepare(Path.of(args[0]), BigDecimal.ONE);
            var settings = StorageSettings.load();
            PartCategoryBackfill.Result result;
            if (args[1].equals("--sqlite")) {
                var database = new Database(settings.sqliteFile()); database.initialize();
                result = new PartCategoryBackfill(database).apply(prepared);
            } else {
                var database = settings.sqlServerDatabase(); database.initialize();
                result = new PartCategoryBackfill(database).apply(prepared);
            }
            System.out.println(result.applied() ? "Категории обновлены: " + result.updated()
                    : "Категории этого источника уже обработаны. Ручные правки сохранены.");
        } catch (RuntimeException error) {
            System.err.println(error.getMessage()); System.exit(1);
        }
    }
}
