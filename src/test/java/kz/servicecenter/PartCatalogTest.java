package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class PartCatalogTest {
    @TempDir Path directory;
    private Database database;
    private SqlitePartRepository repository;
    private PartService service;

    @BeforeEach
    void setUp() {
        database = new Database(directory.resolve("parts.db"));
        database.initialize();
        repository = new SqlitePartRepository(database);
        service = new PartService(kz.servicecenter.security.TestSessions.admin(), repository);
    }

    @Test
    void normalizesSkuIndependentlyOfDefaultLocaleAndPersistsExactPrice() throws SQLException {
        Locale previous = Locale.getDefault();
        Part saved;
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            saved = service.addPart("\u2003 ssd-i_1.0-x \u2003", "SSD 'Pro'", new BigDecimal("1500.50"));
        } finally {
            Locale.setDefault(previous);
        }
        assertTrue(saved.id() > 0);
        assertEquals("SSD-I_1.0-X", saved.sku());
        var reopened = new Database(directory.resolve("parts.db"));
        reopened.initialize();
        var loaded = new SqlitePartRepository(reopened);
        assertEquals(saved, loaded.findById(saved.id()).orElseThrow());
        assertEquals(List.of(saved), loaded.findAll());
        try (var connection = reopened.connect(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT unit_price_minor, typeof(unit_price_minor) FROM parts")) {
            assertTrue(rows.next());
            assertEquals(150050L, rows.getLong(1));
            assertEquals("integer", rows.getString(2));
            assertFalse(rows.next());
        }
    }

    @Test
    void duplicateSkuOnAddOrEditDoesNotOverwriteEitherPart() throws SQLException {
        var first = service.addPart("ssd-01", "SSD", new BigDecimal("100.25"));
        var second = service.addPart("ram-02", "RAM", new BigDecimal("200.50"));
        assertThrows(IllegalArgumentException.class, () -> service.addPart(" SSD-01 ", "Другой SSD", BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> service.updatePart(second, " sSd-01 ", "Замена", BigDecimal.TEN));
        assertEquals(first, repository.findById(first.id()).orElseThrow());
        assertEquals(second, repository.findById(second.id()).orElseThrow());
        assertEquals(2, service.getParts().size());
        // SQLite must protect uniqueness even for callers bypassing normalization.
        try (var connection = database.connect(); var query = connection.prepareStatement(
                "INSERT INTO parts(sku,name,unit_price_minor) VALUES (?,?,?)")) {
            query.setString(1, "sSd-01");
            query.setString(2, "Duplicate");
            query.setLong(3, 1);
            assertThrows(SQLException.class, query::executeUpdate);
        }
        assertEquals(2, repository.findAll().size());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "SSD\n01", "SSD\r01", "SSD\t01", "SSD\u000001", "SSD\u007F01",
            "SSD\u200B01", "SSD\u200D01", "SSD\u202E01", "SSD\uFEFF01"})
    void rejectsInvalidSkuWithoutSaving(String sku) {
        assertThrows(IllegalArgumentException.class, () -> service.addPart(sku, "Деталь", BigDecimal.ONE));
        assertTrue(repository.findAll().isEmpty());
    }

    @Test
    void acceptsEightyCharacterSkuAndRejectsEightyOne() {
        var saved = service.addPart("a".repeat(80), "Деталь", BigDecimal.ZERO);
        assertEquals("A".repeat(80), saved.sku());
        assertThrows(IllegalArgumentException.class,
                () -> service.addPart("a".repeat(81), "Деталь", BigDecimal.ONE));
        assertEquals(List.of(saved), repository.findAll());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-SSD", ".SSD", "_SSD", "SSD 01", "SSD/01", "ЗАПЧАСТЬ", "SSD!", " ram / #1 (rev.2) "})
    void acceptsPrintableRealWorldSkusAndStillRejectsNormalizedDuplicates(String sku) {
        var saved = service.addPart(sku, "Деталь", BigDecimal.ONE);
        assertEquals(sku.strip().toUpperCase(Locale.ROOT), saved.sku());
        var reopened = new SqlitePartRepository(new Database(directory.resolve("parts.db")));
        assertEquals(saved, reopened.findById(saved.id()).orElseThrow());
        assertThrows(IllegalArgumentException.class,
                () -> service.addPart(" " + saved.sku().toLowerCase(Locale.ROOT) + " ", "Дубликат", BigDecimal.TEN));
        assertEquals(List.of(saved), reopened.findAll());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsMissingNameOnAddAndEdit(String name) {
        var saved = service.addPart("SSD", "SSD", BigDecimal.ONE);
        assertThrows(IllegalArgumentException.class, () -> service.addPart("RAM", name, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> service.updatePart(saved, "SSD", name, BigDecimal.ONE));
        assertEquals(List.of(saved), repository.findAll());
    }

    @Test
    void validatesPriceWithoutRoundingAndAcceptsStorageBoundaries() {
        var zero = service.addPart("FREE", "Бесплатная деталь", BigDecimal.ZERO);
        var maximum = service.addPart("MAX", "Максимальная цена", new BigDecimal("92233720368547758.07"));
        assertEquals(new BigDecimal("0.00"), zero.unitPrice());
        assertEquals(Long.MAX_VALUE, Money.toMinorUnits(repository.findById(maximum.id()).orElseThrow().unitPrice()));
        for (BigDecimal price : new BigDecimal[]{null, new BigDecimal("-0.01"), new BigDecimal("10.001"),
                new BigDecimal("92233720368547758.08")}) {
            assertThrows(IllegalArgumentException.class, () -> service.addPart("BAD", "Деталь", price));
            assertThrows(IllegalArgumentException.class, () -> service.updatePart(zero, "FREE", "Правка", price));
        }
        assertEquals(zero, repository.findById(zero.id()).orElseThrow());
        assertEquals(2, repository.findAll().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"sku", "name", "price"})
    void rejectsStaleEditForEachChangedFieldAndAllowsUnchangedSave(String changedField) {
        var original = service.addPart("SSD", "SSD", new BigDecimal("50.25"));
        assertEquals(original, service.updatePart(original, " ssd ", original.name(), original.unitPrice()));
        var otherService = new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(new Database(directory.resolve("parts.db"))));
        var updated = otherService.updatePart(original,
                changedField.equals("sku") ? "SSD-NEW" : original.sku(),
                changedField.equals("name") ? "Новый SSD" : original.name(),
                changedField.equals("price") ? new BigDecimal("60.75") : original.unitPrice());
        assertEquals(original.id(), updated.id());
        assertThrows(IllegalStateException.class,
                () -> service.updatePart(original, "STALE", "Устаревшая правка", BigDecimal.ONE));
        assertThrows(IllegalStateException.class,
                () -> service.updatePart(original, original.sku(), original.name(), original.unitPrice()));
        var reopened = new SqlitePartRepository(new Database(directory.resolve("parts.db")));
        assertEquals(List.of(updated), reopened.findAll());
        assertEquals(updated, service.updatePart(updated, updated.sku(), updated.name(), updated.unitPrice()));
    }

    @Test
    void catalogChangesDoNotRewritePricesOrNamesAlreadyStoredInOrders() {
        var part = service.addPart("RAM", "Память исходная", new BigDecimal("2500.10"));
        var orders = new SqliteRepairOrderRepository(database);
        var orderService = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), orders, new SqliteTechnicianRepository(database));
        var savedOrders = new java.util.ArrayList<RepairOrder>();
        for (var status : List.of(RepairStatus.ACCEPTED, RepairStatus.CANCELLED, RepairStatus.ISSUED)) {
            var order = orderService.createOrder(new Client("Клиент", "123"),
                    new Device(DeviceType.LAPTOP, "Lenovo", "T14", status.name()), "Ремонт");
            orderService.addItem(order.getId(), ItemType.PART, part.name(), 2, part.unitPrice());
            if (status == RepairStatus.ISSUED) {
                for (var next : List.of(RepairStatus.DIAGNOSTICS, RepairStatus.IN_REPAIR, RepairStatus.READY, status)) {
                    orderService.changeStatus(order.getId(), next);
                }
            } else if (status == RepairStatus.CANCELLED) orderService.changeStatus(order.getId(), status);
            savedOrders.add(orderService.getOrder(order.getId()));
        }
        var updated = service.updatePart(part, "RAM-NEW", "Память новая", new BigDecimal("9999.99"));
        var reopened = new Database(directory.resolve("parts.db"));
        assertEquals(updated, new SqlitePartRepository(reopened).findById(part.id()).orElseThrow());
        for (var before : savedOrders) {
            var after = new SqliteRepairOrderRepository(reopened).findById(before.getId()).orElseThrow();
            assertEquals(before.getStatus(), after.getStatus());
            assertEquals(before.getItems(), after.getItems());
            assertEquals(new BigDecimal("5000.20"), after.calculateTotal());
        }
    }
}
