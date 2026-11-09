package kz.servicecenter;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.*;
import kz.servicecenter.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PartDatasetImporterTest {
    private static final String HEADER = "timestamp,name,product_number,price\n";
    private static final BigDecimal RATE = new BigDecimal("501.68");
    @TempDir Path directory;

    private Database database() {
        var database = new Database(directory.resolve("import.db"));
        database.initialize();
        return database;
    }

    private Path csv(String text) throws Exception {
        return Files.writeString(directory.resolve("input.csv"), text, StandardCharsets.UTF_8);
    }

    @ParameterizedTest(name = "RFC CSV with BOM and line ending {0}")
    @ValueSource(strings = {"\n", "\r\n"})
    void readsBomQuotedCommasEscapedQuotesAndMultilineFields(String newline) throws Exception {
        String name = "Память, \"Pro\"" + newline + "вторая строка";
        // Required columns may be reordered, and extra scraper columns should be ignored.
        String text = "\uFEFFprice,product_number,name,timestamp,url" + newline
                + "1.00,\" ram / #1 \",\"Память, \"\"Pro\"\"" + newline
                + "вторая строка\",10,\"https://example.invalid/a,b\"" + newline
                + "2.00,\"SSD/\"\"A\"\"#2\",SSD,11,ignored";
        Path source = csv(text);
        var prepared = PartDatasetImporter.prepare(source, RATE);
        assertEquals(2, prepared.sourceRows());
        assertEquals(0, prepared.duplicateRows());
        assertEquals(0, prepared.roundedPrices());
        assertEquals(RATE, prepared.rate());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(source))),
                prepared.sourceSha256());
        var parts = bySku(prepared.parts());
        assertEquals(2, parts.size());
        assertEquals(new Part(0, "RAM / #1", name, new BigDecimal("501.68")), parts.get("RAM / #1"));
        assertEquals(new Part(0, "SSD/\"A\"#2", "SSD", new BigDecimal("1003.36")), parts.get("SSD/\"A\"#2"));
        var database = database();
        assertEquals(new PartDatasetImporter.ImportResult(true, 2, 0), new PartDatasetImporter(database).load(prepared));
        var loaded = bySku(new SqlitePartRepository(database).findAll());
        assertEquals(name, loaded.get("RAM / #1").name());
        assertEquals(new BigDecimal("1003.36"), loaded.get("SSD/\"A\"#2").unitPrice());
    }

    @Test
    void removesScraperSpacingOnlyAtNameEdges() throws Exception {
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,\u00A0\u202F MSI\u00A0B550\u00A0\u00A0,BOARD,149.89\n"), RATE);
        assertEquals("MSI\u00A0B550", prepared.parts().getFirst().name());
    }

    @Test
    void rejectsNamesContainingOnlyNonBreakingSpaces() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> PartDatasetImporter.prepare(csv(HEADER
                + "1,\u00A0\u202F,BOARD,149.89\n"), RATE));
    }

    @Test
    void multipliesBeforeRoundingHalfUpToTwoDecimalsAtUserRate() throws Exception {
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,Fraction,FRACTION,1.2345\n"
                + "2,Half,HALF,0.0625\n"
                + "3,Tiny,TINY,0.00001\n"
                + "4,Free,FREE,0\n"
                + "5,Exact,EXACT,1\n"), RATE);
        assertEquals(5, prepared.sourceRows());
        assertEquals(0, prepared.duplicateRows());
        assertEquals(3, prepared.roundedPrices());
        var parts = bySku(prepared.parts());
        assertEquals(new BigDecimal("619.32"), parts.get("FRACTION").unitPrice());
        assertEquals(new BigDecimal("31.36"), parts.get("HALF").unitPrice());
        assertEquals(new BigDecimal("0.01"), parts.get("TINY").unitPrice());
        assertEquals(new BigDecimal("0.00"), parts.get("FREE").unitPrice());
        assertEquals(new BigDecimal("501.68"), parts.get("EXACT").unitPrice());
        var database = database();
        new PartDatasetImporter(database).load(prepared);
        try (var connection = database.connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT sku,unit_price_minor,typeof(unit_price_minor) FROM parts")) {
            Map<String, Long> expected = Map.of("FRACTION", 61932L, "HALF", 3136L, "TINY", 1L, "FREE", 0L, "EXACT", 50168L);
            int count = 0;
            while (rows.next()) {
                assertEquals(expected.get(rows.getString(1)).longValue(), rows.getLong(2));
                assertEquals("integer", rows.getString(3));
                count++;
            }
            assertEquals(5, count);
        }
    }

    @Test
    void deduplicatesNormalizedSkuByNumericTimestampAndLastRowOnEqualTimestamp() throws Exception {
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "9,Old, ram / #1 ,1\n"
                + "10,First at maximum,RAM / #1,2\n"
                + "2,Later but older,Ram / #1,3\n"
                + "10.00,Last at maximum, ram / #1 ,4\n"
                + "11,Other,SSD,5\n"), RATE);
        assertEquals(5, prepared.sourceRows());
        assertEquals(3, prepared.duplicateRows());
        assertEquals(2, prepared.parts().size());
        assertEquals(new Part(0, "RAM / #1", "Last at maximum", new BigDecimal("2006.72")),
                bySku(prepared.parts()).get("RAM / #1"));
        var database = database();
        assertEquals(new PartDatasetImporter.ImportResult(true, 2, 0), new PartDatasetImporter(database).load(prepared));
        assertEquals(2, new SqlitePartRepository(database).findAll().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"timestamp", "name", "product_number", "price"})
    void rejectsEachMissingRequiredColumn(String missing) throws Exception {
        var columns = new ArrayList<>(List.of("timestamp", "name", "product_number", "price"));
        var values = new ArrayList<>(List.of("1", "Part", "SKU", "1"));
        int removed = columns.indexOf(missing);
        columns.remove(removed);
        values.remove(removed);
        Path source = csv(String.join(",", columns) + "\n" + String.join(",", values) + "\n");
        assertThrows(IllegalArgumentException.class, () -> PartDatasetImporter.prepare(source, RATE));
    }

    static Stream<Arguments> invalidCsv() {
        return Stream.of(
                Arguments.of("unterminated quote", HEADER + "1,\"Part,SKU,1\n"),
                Arguments.of("text after closing quote", HEADER + "1,\"Part\"bad,SKU,1\n"),
                Arguments.of("unescaped quote", HEADER + "1,Pa\"rt,SKU,1\n"),
                Arguments.of("too few cells", HEADER + "1,Part,SKU\n"),
                Arguments.of("too many cells", HEADER + "1,Part,SKU,1,extra\n"),
                Arguments.of("empty timestamp", HEADER + ",Part,SKU,1\n"),
                Arguments.of("nonnumeric timestamp", HEADER + "yesterday,Part,SKU,1\n"),
                Arguments.of("blank name", HEADER + "1,  ,SKU,1\n"),
                Arguments.of("blank sku", HEADER + "1,Part, ,1\n"),
                Arguments.of("newline in sku", HEADER + "1,Part,\"SKU\n01\",1\n"),
                Arguments.of("format character in sku", HEADER + "1,Part,SKU\u200B01,1\n"),
                Arguments.of("sku too long", HEADER + "1,Part," + "A".repeat(81) + ",1\n"),
                Arguments.of("empty price", HEADER + "1,Part,SKU,\n"),
                Arguments.of("negative price", HEADER + "1,Part,SKU,-1\n"),
                Arguments.of("not a price", HEADER + "1,Part,SKU,NaN\n"),
                Arguments.of("converted price overflow", HEADER + "1,Part,SKU,92233720368547758.07\n"),
                Arguments.of("invalid older duplicate must still be checked", HEADER + "1,Part,SKU,-1\n2,Valid,SKU,1\n"),
                Arguments.of("invalid later row after valid data", HEADER + "1,Valid,FIRST,1\n2,Invalid,SECOND,bad\n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidCsv")
    void rejectsInvalidCsvBeforeImportWithoutChangingExistingData(String description, String text) throws Exception {
        var database = database();
        existingData(database);
        var before = snapshot(database);
        Path source = csv(text);
        assertThrows(IllegalArgumentException.class, () -> PartDatasetImporter.prepare(source, RATE), description);
        assertEquals(before, snapshot(database));
    }

    @Test
    void rejectsNonpositiveOrMissingRate() throws Exception {
        Path source = csv(HEADER + "1,Part,SKU,1\n");
        for (BigDecimal rate : new BigDecimal[]{null, BigDecimal.ZERO, new BigDecimal("-0.01")}) {
            assertThrows(IllegalArgumentException.class, () -> PartDatasetImporter.prepare(source, rate));
        }
    }

    @Test
    void skipsExistingSkuWithoutChangingCatalogOrPreviousOrders() throws Exception {
        var database = database();
        var existing = existingData(database);
        var before = snapshot(database);
        var oldOrders = new SqliteRepairOrderRepository(database).findAll();
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,Replacement title, existing / #1 ,999\n"
                + "2,New part,NEW #2,2\n"
                + "3,Latest new part,new #2,3\n"), RATE);
        assertEquals(new PartDatasetImporter.ImportResult(true, 1, 1), new PartDatasetImporter(database).load(prepared));
        var reopened = new Database(directory.resolve("import.db"));
        var after = snapshot(reopened);
        assertPreservedOrderTables(before, after);
        assertEquals(existing, new SqlitePartRepository(reopened).findById(existing.id()).orElseThrow());
        assertEquals(2, after.get("parts").size());
        assertMarker(reopened, prepared.sourceSha256());
        var reopenedOrders = new SqliteRepairOrderRepository(reopened);
        for (var old : oldOrders) {
            var loaded = reopenedOrders.findById(old.getId()).orElseThrow();
            assertEquals(old.getClient(), loaded.getClient());
            assertEquals(old.getTechnician(), loaded.getTechnician());
            assertEquals(old.getItems(), loaded.getItems());
            assertEquals(old.calculateTotal(), loaded.calculateTotal());
        }
    }

    @Test
    void sameContentIsNotImportedAgainAfterSkuEditReopenOrRateChange() throws Exception {
        var database = database();
        Path source = csv(HEADER + "1,Original,ORIGINAL,1\n");
        var prepared = PartDatasetImporter.prepare(source, RATE);
        assertEquals(new PartDatasetImporter.ImportResult(true, 1, 0), new PartDatasetImporter(database).load(prepared));
        var service = new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(database));
        var original = service.getParts().getFirst();
        service.updatePart(original, "RENAMED / #1", "Edited title", new BigDecimal("7.25"));
        var before = snapshot(database);
        var reopened = new Database(directory.resolve("import.db"));
        reopened.initialize();
        Path copy = directory.resolve("same-content-different-name.csv");
        Files.copy(source, copy);
        var sameContent = PartDatasetImporter.prepare(copy, new BigDecimal("1.23"));
        assertEquals(prepared.sourceSha256(), sameContent.sourceSha256());
        var importer = new PartDatasetImporter(reopened);
        assertEquals(new PartDatasetImporter.ImportResult(false, 0, 0), importer.load(sameContent));
        assertEquals(new PartDatasetImporter.ImportResult(false, 0, 0), importer.load(prepared));
        assertEquals(before, snapshot(reopened));
        assertMarker(reopened, prepared.sourceSha256());
    }

    @Test
    void sqlFailureRollsBackEarlierInsertsAndMarkerAndCanBeRetried() throws Exception {
        var database = database();
        existingData(database);
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,First,CSV-A,1\n2,Failure,CSV-B,2\n3,Third,CSV-C,3\n"), RATE);
        var before = snapshot(database);
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER qa_reject_csv BEFORE INSERT ON parts "
                    + "WHEN (SELECT COUNT(*) FROM parts)>1 BEGIN SELECT RAISE(ABORT,'qa_csv_failure'); END");
        }
        var failure = assertThrows(StorageException.class, () -> new PartDatasetImporter(database).load(prepared));
        Throwable cause = failure;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().contains("qa_csv_failure"), cause.getMessage());
        var reopened = new Database(directory.resolve("import.db"));
        assertEquals(before, snapshot(reopened), "Rollback must include the import marker and already inserted parts");
        try (var connection = reopened.connect(); var statement = connection.createStatement()) {
            statement.execute("DROP TRIGGER qa_reject_csv");
        }
        assertEquals(new PartDatasetImporter.ImportResult(true, 3, 0), new PartDatasetImporter(reopened).load(prepared));
        assertPreservedOrderTables(before, snapshot(reopened));
        assertEquals(4, new SqlitePartRepository(reopened).findAll().size());
        assertMarker(reopened, prepared.sourceSha256());
    }

    private static Map<String, Part> bySku(List<Part> parts) {
        return parts.stream().collect(Collectors.toMap(Part::sku, part -> part));
    }

    private static Part existingData(Database database) {
        var part = new PartService(kz.servicecenter.security.TestSessions.admin(), new SqlitePartRepository(database)).addPart("EXISTING / #1", "Keep title", new BigDecimal("17.35"));
        var technicians = new SqliteTechnicianRepository(database);
        var technician = technicians.insert(new Technician(0, "Existing technician", "123", "PC"));
        var service = new RepairOrderService(kz.servicecenter.security.TestSessions.admin(), new SqliteRepairOrderRepository(database), technicians);
        for (boolean closed : List.of(false, true)) {
            var order = service.createOrder(new Client("Existing client", "456"),
                    new Device(DeviceType.LAPTOP, "Brand", "Model", "serial-" + closed), "Existing problem");
            service.assignTechnician(order.getId(), technician.id());
            service.addItem(order.getId(), ItemType.PART, part.name(), 2, part.unitPrice());
            if (closed) service.changeStatus(order.getId(), RepairStatus.CANCELLED);
        }
        return part;
    }

    private static void assertMarker(Database database, String hash) throws SQLException {
        try (var connection = database.connect(); var query = connection.prepareStatement(
                "SELECT batch_key,applied_at FROM demo_data_batches"); var rows = query.executeQuery()) {
            assertTrue(rows.next());
            assertEquals("parts-csv:" + hash, rows.getString(1));
            assertNotNull(rows.getString(2));
            assertFalse(rows.getString(2).isBlank());
            assertFalse(rows.next());
        }
    }

    private static void assertPreservedOrderTables(Map<String, List<List<Object>>> before,
                                                   Map<String, List<List<Object>>> after) {
        for (String table : List.of("clients", "devices", "technicians", "repair_orders", "order_items")) {
            assertEquals(before.get(table), after.get(table), "Existing " + table);
        }
    }

    private static Map<String, List<List<Object>>> snapshot(Database database) throws SQLException {
        Map<String, List<List<Object>>> result = new LinkedHashMap<>();
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items", "parts", "demo_data_batches")) {
                List<List<Object>> contents = new ArrayList<>();
                try (var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY 1")) {
                    while (rows.next()) {
                        List<Object> values = new ArrayList<>();
                        for (int column = 1; column <= rows.getMetaData().getColumnCount(); column++) values.add(rows.getObject(column));
                        contents.add(values);
                    }
                }
                result.put(table, contents);
            }
        }
        return result;
    }
}
