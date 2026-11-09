package kz.servicecenter.sqlserver;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.sqlserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlServerCatalogIntegrationTest extends SqlServerIntegrationSupport {
    @Test
    void clientPairsAreCaseSensitiveAndExactDuplicatesAreRejected() {
        var upper = clients.insert(new Client("Әлібек О'Коннор", "123"));
        var lower = clients.insert(new Client("әлібек о'коннор", "123"));
        var differentPhone = clients.insert(new Client(upper.name(), "456"));
        assertNotEquals(upper.id(), lower.id());
        assertNotEquals(upper.id(), differentPhone.id());
        assertThrows(IllegalArgumentException.class, () -> clients.insert(new Client(upper.name(), upper.phone())));
        assertThrows(IllegalArgumentException.class, () -> clients.update(lower, new Client(lower.id(), upper.name(), upper.phone())));
        assertEquals(upper, clients.findById(upper.id()).orElseThrow());
        assertEquals(lower, clients.findById(lower.id()).orElseThrow());
        assertEquals(3, clients.findAll().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "phone"})
    void clientEditsPersistAndRejectStaleState(String field) {
        var original = clients.insert(new Client("Клиент", "123"));
        assertEquals(original, clients.update(original, original));
        var updated = new Client(original.id(), field.equals("name") ? "клиент" : original.name(),
                field.equals("phone") ? "456" : original.phone());
        new SqlServerClientRepository(database).update(original, updated);
        assertThrows(IllegalStateException.class, () -> clients.update(original, original));
        assertEquals(updated, new SqlServerClientRepository(database).findById(original.id()).orElseThrow());
        assertEquals(updated, clients.update(updated, updated));
        assertTrue(clients.findById(Long.MAX_VALUE).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "phone", "specialization"})
    void technicianEditsPreserveIdentityAndRejectEveryKindOfStaleField(String field) {
        var original = technicians.insert(new Technician(0, "Мастер", "123", "Ноутбуки"));
        var updated = new Technician(original.id(), field.equals("name") ? "мастер" : original.name(),
                field.equals("phone") ? "456" : original.phone(), field.equals("specialization") ? "ПК" : original.specialization());
        assertEquals(original, technicians.update(original, original));
        assertEquals(updated, new SqlServerTechnicianRepository(database).update(original, updated));
        assertThrows(IllegalStateException.class, () -> technicians.update(original, original));
        assertEquals(updated, new SqlServerTechnicianRepository(database).findById(original.id()).orElseThrow());
        assertEquals(List.of(updated), technicians.findAll());
        assertEquals(updated, technicians.update(updated, updated));
        assertTrue(technicians.findById(Long.MAX_VALUE).isEmpty());
    }

    @Test
    void unicodePunctuationSkusAreNormalizedUniqueAndStoredWithExactMoney() throws Exception {
        var first = parts.insert(new Part(0, " память / #1 (rev.2) ", "Память 'Pro'", new BigDecimal("2500.10")));
        var second = parts.insert(new Part(0, "SSD / #2", "SSD", BigDecimal.ZERO));
        assertEquals("ПАМЯТЬ / #1 (REV.2)", first.sku());
        assertThrows(IllegalArgumentException.class, () -> parts.insert(new Part(0, "память / #1 (rev.2)", "Duplicate", BigDecimal.ONE)));
        assertThrows(IllegalArgumentException.class, () -> parts.update(second, new Part(second.id(), first.sku(), "Duplicate", BigDecimal.ONE)));
        assertEquals(first, new SqlServerPartRepository(database).findById(first.id()).orElseThrow());
        assertEquals(second, parts.findById(second.id()).orElseThrow());
        try (var connection = checkedConnection(); var query = connection.prepareStatement("SELECT unit_price_minor FROM dbo.parts WHERE id=?")) {
            query.setLong(1, first.id());
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); assertEquals(250010L, rows.getLong(1)); }
        }
        assertEquals(2, parts.findAll().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"sku", "name", "price"})
    void partEditsRejectStaleSnapshotsAndPermitUnchangedSaves(String field) {
        var original = parts.insert(new Part(0, "SKU", "Деталь", new BigDecimal("7.25")));
        assertEquals(original, parts.update(original, original));
        var updated = new Part(original.id(), field.equals("sku") ? "NEW / #1" : original.sku(),
                field.equals("name") ? "деталь" : original.name(), field.equals("price") ? new BigDecimal("8.50") : original.unitPrice());
        assertEquals(updated, new SqlServerPartRepository(database).update(original, updated));
        assertThrows(IllegalStateException.class, () -> parts.update(original, original));
        assertEquals(List.of(updated), new SqlServerPartRepository(database).findAll());
        assertEquals(updated, parts.update(updated, updated));
        assertTrue(parts.findById(Long.MAX_VALUE).isEmpty());
    }

    @Test
    void missingUpdatesAndCrossIdentityUpdatesDoNotInsertOrRewriteRecords() throws Exception {
        var client = clients.insert(new Client("Клиент", "123"));
        var technician = technicians.insert(new Technician(0, "Мастер", "123", "ПК"));
        var part = parts.insert(new Part(0, "SKU", "Деталь", BigDecimal.ONE));
        var missingClient = new Client(Long.MAX_VALUE, "Нет", "999");
        var missingTechnician = new Technician(Long.MAX_VALUE, "Нет", "999", "ПК");
        var missingPart = new Part(Long.MAX_VALUE, "MISSING", "Нет", BigDecimal.ONE);
        var before = snapshot();
        assertThrows(IllegalStateException.class, () -> clients.update(missingClient, missingClient));
        assertThrows(IllegalStateException.class, () -> technicians.update(missingTechnician, missingTechnician));
        assertThrows(IllegalStateException.class, () -> parts.update(missingPart, missingPart));
        assertThrows(IllegalArgumentException.class, () -> clients.update(client, missingClient));
        assertThrows(IllegalArgumentException.class, () -> technicians.update(technician, missingTechnician));
        assertThrows(IllegalArgumentException.class, () -> parts.update(part, missingPart));
        assertEquals(before, snapshot());
    }
}
