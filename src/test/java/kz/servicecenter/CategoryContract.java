package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.*;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import kz.servicecenter.security.TestSessions;
import kz.servicecenter.service.PartService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

public interface CategoryContract {
    PartRepository catalog();
    PartCategoryBackfill classifier();
    Connection categoryConnection() throws Exception;
    void importCategories(PartDatasetImporter.PreparedImport prepared);
    void failUpdates() throws Exception;
    void allowUpdates() throws Exception;

    default Part part(String sku, PartCategory category) {
        return new Part(0, sku, "Название " + sku, new BigDecimal("123.45"), category);
    }
    default PartDatasetImporter.PreparedImport source(Part... parts) {
        return new PartDatasetImporter.PreparedImport("a".repeat(64), BigDecimal.ONE, List.of(parts), parts.length, 0, 0);
    }

    @Test default void allCategoriesPersistAndServicePreservesCategoryInLegacyEdits() {
        var service = new PartService(TestSessions.admin(), catalog());
        for (var category : PartCategory.values()) {
            var saved = service.addPart("CAT-" + category.name(), "Component", BigDecimal.ONE, category);
            assertEquals(category, catalog().findById(saved.id()).orElseThrow().category());
            var renamed = service.updatePart(saved, saved.sku(), "Updated", new BigDecimal("12.34"));
            assertEquals(category, renamed.category());
            assertEquals(renamed, catalog().findById(saved.id()).orElseThrow());
        }
        assertEquals(PartCategory.values().length, catalog().findAll().size());
    }

    @Test default void categoryOnlyConcurrentEditCannotBeOverwrittenByStaleForm() {
        var service = new PartService(TestSessions.admin(), catalog());
        var original = catalog().insert(part("GPU", PartCategory.OTHER));
        var current = service.updatePart(original, original.sku(), original.name(), original.unitPrice(), PartCategory.GRAPHICS_CARD);
        assertThrows(IllegalStateException.class, () -> service.updatePart(original, "CHANGED", "New", BigDecimal.ONE));
        assertEquals(current, catalog().findById(original.id()).orElseThrow());
        assertThrows(SecurityException.class, () -> new PartService(TestSessions.user(1), catalog())
                .updatePart(current, current.sku(), current.name(), current.unitPrice(), PartCategory.OTHER));
    }

    @Test default void unknownOrNullDatabaseCategoryIsRejected() throws Exception {
        var saved = catalog().insert(part("CPU", PartCategory.PROCESSOR));
        try (var connection = categoryConnection(); var query = connection.prepareStatement("UPDATE parts SET category=? WHERE id=?")) {
            query.setLong(2, saved.id()); query.setString(1, "NOT_A_CATEGORY");
            assertThrows(SQLException.class, query::executeUpdate);
            query.setString(1, null);
            assertThrows(SQLException.class, query::executeUpdate);
        }
        assertEquals(saved, catalog().findById(saved.id()).orElseThrow());
    }

    @Test default void newDatasetImportsCategoriesWithoutOverwritingExistingCatalog() {
        var manual = catalog().insert(part("KEEP", PartCategory.COOLING));
        var prepared = source(part("KEEP", PartCategory.MEMORY), part("NEW", PartCategory.GRAPHICS_CARD));
        importCategories(prepared);
        assertEquals(manual, catalog().findById(manual.id()).orElseThrow());
        assertEquals(PartCategory.GRAPHICS_CARD, catalog().findAll().stream()
                .filter(part -> part.sku().equals("NEW")).findFirst().orElseThrow().category());
    }

    @Test default void classificationUpdatesOnlyUncategorizedMatchesAndIsIdempotent() {
        var original = catalog().insert(new Part(0, "MATCH", "Edited title", new BigDecimal("987.65")));
        var manual = catalog().insert(part("MANUAL", PartCategory.ACCESSORY));
        var unknown = catalog().insert(part("UNKNOWN", PartCategory.OTHER));
        var source = source(part("MATCH", PartCategory.MEMORY), part("MANUAL", PartCategory.STORAGE),
                part("ABSENT", PartCategory.CASE), part("UNKNOWN", PartCategory.OTHER));
        assertEquals(new PartCategoryBackfill.Result(true, 1), classifier().apply(source));
        var result = catalog().findById(original.id()).orElseThrow();
        assertEquals(original.name(), result.name());
        assertEquals(original.unitPrice(), result.unitPrice());
        assertEquals(original.sku(), result.sku());
        assertEquals(PartCategory.MEMORY, result.category());
        assertEquals(manual, catalog().findById(manual.id()).orElseThrow());
        assertEquals(unknown, catalog().findById(unknown.id()).orElseThrow());
        assertEquals(3, catalog().findAll().size());
        var edited = new Part(result.id(), result.sku(), result.name(), result.unitPrice(), PartCategory.OTHER);
        catalog().update(result, edited);
        assertEquals(new PartCategoryBackfill.Result(false, 0), classifier().apply(source));
        assertEquals(edited, catalog().findById(result.id()).orElseThrow());
    }

    @Test default void classificationRollsBackBothRowsAndBatchMarkerOnFailure() throws Exception {
        var original = catalog().insert(part("MATCH", PartCategory.OTHER));
        var source = source(part("MATCH", PartCategory.PROCESSOR));
        failUpdates();
        try {
            assertThrows(StorageException.class, () -> classifier().apply(source));
            assertEquals(original, catalog().findById(original.id()).orElseThrow());
        } finally { allowUpdates(); }
        assertEquals(new PartCategoryBackfill.Result(true, 1), classifier().apply(source));
    }
}
