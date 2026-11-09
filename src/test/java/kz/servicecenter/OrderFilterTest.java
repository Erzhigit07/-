package kz.servicecenter;

import kz.servicecenter.model.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OrderFilterTest {
    private final Technician first = new Technician(1, "Айдар", "123", "Ноутбуки");
    private final Technician second = new Technician(2, "Айдар", "456", "Ноутбуки");

    private RepairOrder order(long id, String client, RepairStatus status, Technician technician) {
        return new RepairOrder(id, new Client(client, "123"), new Device(DeviceType.LAPTOP, "Lenovo", "T14", ""),
                "Не включается", LocalDateTime.of(2026, 10, 14, 10, 0), status, technician);
    }

    private List<RepairOrder> orders() {
        return List.of(order(1, "Айдар Нурлан", RepairStatus.ACCEPTED, first),
                order(12, "АЙДАР Петров", RepairStatus.DIAGNOSTICS, second),
                order(21, "Алия", RepairStatus.ACCEPTED, null),
                order(31, "Айдар Садыков", RepairStatus.DIAGNOSTICS, first));
    }

    private List<Long> matches(OrderFilter filter) {
        return orders().stream().filter(filter).map(RepairOrder::getId).toList();
    }

    @Test
    void emptyCriteriaIncludeAllOrders() {
        assertEquals(List.of(1L, 12L, 21L, 31L), matches(new OrderFilter(null, "  ", null, null)));
    }

    @Test
    void orderNumberIsExactAndAllowsLeadingZerosAndSurroundingSpaces() {
        assertEquals(List.of(1L), matches(new OrderFilter(" 001 ", "", null, null)));
        assertEquals(List.of(12L), matches(new OrderFilter("12", "", null, null)));
        assertTrue(matches(new OrderFilter("2", "", null, null)).isEmpty());
    }

    @Test
    void invalidOrOverflowingNumberIsReportedInsteadOfShowingAllOrders() {
        for (String number : List.of("0", "-1", "1.5", "abc", "1e2", "9223372036854775808")) {
            assertThrows(IllegalArgumentException.class, () -> new OrderFilter(number, "", null, null), number);
        }
        var maximum = order(Long.MAX_VALUE, "Клиент", RepairStatus.ACCEPTED, null);
        assertTrue(new OrderFilter(Long.toString(Long.MAX_VALUE), "", null, null).test(maximum));
    }

    @Test
    void clientSearchMatchesSubstringIgnoringCyrillicCaseAndOuterSpaces() {
        assertEquals(List.of(1L, 12L, 31L), matches(new OrderFilter("", "  аЙдАр  ", null, null)));
        assertEquals(List.of(12L), matches(new OrderFilter("", "ЕТРО", null, null)));
        assertTrue(matches(new OrderFilter("", "123", null, null)).isEmpty()); // Телефон не заменяет поиск имени.
        var kazakh = order(99, "Әлібек Өмір", RepairStatus.ACCEPTED, null);
        assertTrue(new OrderFilter("", "ӘЛІБЕК", null, null).test(kazakh));
    }

    @Test
    void statusAndTechnicianFiltersUseIdentityAndIncludeUnassignedOption() {
        assertEquals(List.of(12L, 31L), matches(new OrderFilter("", "", RepairStatus.DIAGNOSTICS, null)));
        assertEquals(List.of(1L, 31L), matches(new OrderFilter("", "", null, first.id())));
        assertEquals(List.of(12L), matches(new OrderFilter("", "", null, second.id())));
        assertEquals(List.of(21L), matches(new OrderFilter("", "", null, 0L)));
        assertTrue(matches(new OrderFilter("", "", null, 999L)).isEmpty());
    }

    @Test
    void allCriteriaMustMatchTogether() {
        assertEquals(List.of(31L), matches(new OrderFilter("31", "айдар", RepairStatus.DIAGNOSTICS, first.id())));
        assertTrue(matches(new OrderFilter("31", "айдар", RepairStatus.ACCEPTED, first.id())).isEmpty());
        assertTrue(matches(new OrderFilter("31", "айдар", RepairStatus.DIAGNOSTICS, second.id())).isEmpty());
        assertTrue(matches(new OrderFilter("31", "Алия", RepairStatus.DIAGNOSTICS, first.id())).isEmpty());
    }

    @Test
    void specialCharactersAreLiteralRatherThanWildcards() {
        var order = order(99, "О'Коннор 100%_", RepairStatus.ACCEPTED, null);
        assertTrue(new OrderFilter("", "О'КОННОР", null, null).test(order));
        assertTrue(new OrderFilter("", "%_", null, null).test(order));
        assertFalse(new OrderFilter("", "%", null, null).test(orders().getFirst()));
    }
}
