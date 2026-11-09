package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.StorageException;
import kz.servicecenter.repository.sqlite.PartDatasetImporter;
import kz.servicecenter.repository.sqlite.PartDatasetImporter.ImportResult;
import kz.servicecenter.repository.sqlserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerDatasetIntegrationTest extends SqlServerIntegrationSupport {
    private static final String HEADER = "timestamp,name,product_number,price\n";
    private static final BigDecimal RATE = new BigDecimal("501.68");
    @TempDir Path directory;

    private Path csv(String text) throws Exception {
        return Files.writeString(directory.resolve("source.csv"), text, StandardCharsets.UTF_8);
    }

    @Test
    void importsPreparedUnicodeCsvWithExactConvertedPricesAndBatchMarker() throws Exception {
        Path source = csv("\uFEFF" + HEADER
                + "9,Older, ram / #1 ,1\n"
                + "10,\"Память, \"\"Pro\"\"\nвторая строка\",RAM / #1,0.0625\n"
                + "11,SSD,SSD / #2,1.2345\n");
        var prepared = PartDatasetImporter.prepare(source, RATE);
        assertEquals(3, prepared.sourceRows());
        assertEquals(1, prepared.duplicateRows());
        assertEquals(2, prepared.parts().size());
        assertEquals(new ImportResult(true, 2, 0), new SqlServerPartDatasetImporter(database).load(prepared));
        var loaded = new SqlServerPartRepository(database).findAll().stream().collect(Collectors.toMap(Part::sku, part -> part));
        assertEquals(2, loaded.size());
        assertEquals("Память, \"Pro\"\nвторая строка", loaded.get("RAM / #1").name());
        assertEquals(new BigDecimal("31.36"), loaded.get("RAM / #1").unitPrice());
        assertEquals(new BigDecimal("619.32"), loaded.get("SSD / #2").unitPrice());
        try (var connection = checkedConnection(); var query = connection.prepareStatement(
                "SELECT unit_price_minor FROM dbo.parts WHERE sku=?")) {
            query.setNString(1, "RAM / #1");
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); assertEquals(3136L, rows.getLong(1)); }
        }
        assertMarker(prepared.sourceSha256());
        assertTrue(clients.findAll().isEmpty());
        assertTrue(technicians.findAll().isEmpty());
        assertTrue(orders.findAll().isEmpty());
    }

    @Test
    void existingSkusAndClosedOrderSnapshotsAreNeverOverwritten() throws Exception {
        var existing = parts.insert(new Part(0, "EXISTING / #1", "Keep user price", new BigDecimal("17.35")));
        var oldOrder = populatedOrder(new Client("Existing", "123"), "KEEP");
        service.addItem(oldOrder.getId(), ItemType.PART, existing.name(), 2, existing.unitPrice());
        closeOrder(oldOrder.getId(), RepairStatus.ISSUED);
        oldOrder = service.getOrder(oldOrder.getId());
        executeChecked("INSERT INTO dbo.demo_data_batches(batch_key,applied_at) VALUES "
                + "(N'repair-center-demo-v1',N'2026-10-15T12:30:00')");
        var before = snapshot();
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,Replacement, existing / #1 ,999\n"
                + "2,New part,NEW #2,2\n3,Latest new part,new #2,3\n"), RATE);
        assertEquals(new ImportResult(true, 1, 1), new SqlServerPartDatasetImporter(database).load(prepared));
        var after = snapshot();
        for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items")) {
            assertEquals(before.get(table), after.get(table), table);
        }
        assertTrue(after.get("demo_data_batches").containsAll(before.get("demo_data_batches")));
        assertEquals(2, after.get("demo_data_batches").size());
        assertEquals(existing, new SqlServerPartRepository(database).findById(existing.id()).orElseThrow());
        assertEquals(2, parts.findAll().size());
        assertOrder(oldOrder, new SqlServerRepairOrderRepository(database).findById(oldOrder.getId()).orElseThrow(), oldOrder.getClient());
        assertMarker(prepared.sourceSha256());
    }

    @Test
    void repeatedContentAfterSkuEditAndRateChangeRemainsNoOpAcrossConnections() throws Exception {
        Path source = csv(HEADER + "1,Original,ORIGINAL,1\n");
        var prepared = PartDatasetImporter.prepare(source, RATE);
        assertEquals(new ImportResult(true, 1, 0), new SqlServerPartDatasetImporter(database).load(prepared));
        var original = parts.findAll().getFirst();
        parts.update(original, new Part(original.id(), "RENAMED / #1", "Edited title", new BigDecimal("7.25")));
        var before = snapshot();
        initializeChecked();
        Path copy = directory.resolve("same-content-new-filename.csv");
        Files.copy(source, copy);
        var sameContent = PartDatasetImporter.prepare(copy, new BigDecimal("1.23"));
        assertEquals(prepared.sourceSha256(), sameContent.sourceSha256());
        assertEquals(new ImportResult(false, 0, 0), new SqlServerPartDatasetImporter(database).load(sameContent));
        assertEquals(new ImportResult(false, 0, 0), new SqlServerPartDatasetImporter(database).load(prepared));
        assertEquals(before, snapshot());
        assertMarker(prepared.sourceSha256());
    }

    @Test
    void allExistingSkusStillRecordBatchAndAreNotImportedAfterSubsequentRename() throws Exception {
        var first = parts.insert(new Part(0, "FIRST", "Keep first", BigDecimal.ONE));
        var second = parts.insert(new Part(0, "SECOND", "Keep second", BigDecimal.TEN));
        var prepared = PartDatasetImporter.prepare(csv(HEADER + "1,CSV first,first,111\n2,CSV second,second,222\n"), RATE);
        assertEquals(new ImportResult(true, 0, 2), new SqlServerPartDatasetImporter(database).load(prepared));
        assertEquals(first, parts.findById(first.id()).orElseThrow());
        assertEquals(second, parts.findById(second.id()).orElseThrow());
        assertMarker(prepared.sourceSha256());
        parts.update(first, new Part(first.id(), "RENAMED", first.name(), first.unitPrice()));
        var before = snapshot();
        assertEquals(new ImportResult(false, 0, 0), new SqlServerPartDatasetImporter(database).load(prepared));
        assertEquals(before, snapshot());
    }

    @Test
    void insertTriggerFailureRollsBackPartsAndMarkerAndAllowsCompleteRetry() throws Exception {
        var existing = parts.insert(new Part(0, "KEEP", "Existing part", new BigDecimal("7.25")));
        populatedOrder(new Client("Existing client", "123"), "KEEP");
        var prepared = PartDatasetImporter.prepare(csv(HEADER
                + "1,First,CSV-A,1\n2,Second,CSV-B,2\n3,Third,CSV-C,3\n"), RATE);
        var before = snapshot();
        executeChecked("CREATE TRIGGER dbo.qa_reject_csv_parts ON dbo.parts AFTER INSERT AS BEGIN "
                + "SET NOCOUNT ON; IF (SELECT COUNT_BIG(*) FROM dbo.parts)>2 "
                + "BEGIN ;THROW 51003, 'qa_csv_part_failure', 1; END; END");
        try {
            var error = assertThrows(StorageException.class, () -> new SqlServerPartDatasetImporter(database).load(prepared));
            var messages = new StringBuilder();
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                messages.append(cause.getMessage()).append('\n');
                if (cause instanceof SQLException sql) {
                    for (var next = sql.getNextException(); next != null; next = next.getNextException()) messages.append(next.getMessage()).append('\n');
                }
            }
            assertTrue(messages.toString().contains("qa_csv_part_failure"), "Expected the injected trigger failure: " + messages);
            assertEquals(before, snapshot(), "Earlier inserts and the batch marker must roll back together");
        } finally {
            executeChecked("DROP TRIGGER dbo.qa_reject_csv_parts");
        }
        assertEquals(new ImportResult(true, 3, 0), new SqlServerPartDatasetImporter(database).load(prepared));
        assertEquals(4, parts.findAll().size());
        assertEquals(existing, parts.findById(existing.id()).orElseThrow());
        var after = snapshot();
        for (String table : List.of("clients", "technicians", "devices", "repair_orders", "order_items")) {
            assertEquals(before.get(table), after.get(table), table);
        }
        assertMarker(prepared.sourceSha256());
    }

    private void assertMarker(String hash) throws SQLException {
        try (var connection = checkedConnection(); var query = connection.prepareStatement(
                "SELECT applied_at FROM dbo.demo_data_batches WHERE batch_key=?")) {
            query.setNString(1, "parts-csv:" + hash);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertNotNull(rows.getString(1));
                assertFalse(rows.getString(1).isBlank());
                assertFalse(rows.next());
            }
        }
    }
}
