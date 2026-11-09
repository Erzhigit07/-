package kz.servicecenter;

import kz.servicecenter.model.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OrderCostTest {
    private RepairOrder order() {
        return RepairOrder.create(new Client("Клиент", "123"), new Device(DeviceType.LAPTOP, "Lenovo", "T14", ""), "Ремонт");
    }

    @Test
    void calculatesSeparateAndCombinedTotalsExactly() {
        var order = order();
        assertEquals(new BigDecimal("0.00"), order.calculateTotal());
        order.addItem(new ServiceItem(0, "Диагностика", 3, new BigDecimal("0.10")));
        order.addItem(new ServiceItem(0, "Чистка", 1, new BigDecimal("1500.50")));
        order.addItem(new PartUsage(0, "Винт", 2, new BigDecimal("0.20")));
        order.addItem(new PartUsage(0, "Гарантийная деталь", 1, BigDecimal.ZERO));
        assertEquals(new BigDecimal("1500.80"), order.calculateServicesTotal());
        assertEquals(new BigDecimal("0.40"), order.calculatePartsTotal());
        assertEquals(new BigDecimal("1501.20"), order.calculateTotal());
        assertThrows(UnsupportedOperationException.class, () -> order.getItems().clear());
    }

    @Test
    void validatesQuantityNamePriceAndStorageRange() {
        assertThrows(IllegalArgumentException.class, () -> new ServiceItem(0, " ", 1, BigDecimal.ONE));
        for (int count : new int[]{0, -1}) {
            assertThrows(IllegalArgumentException.class, () -> new PartUsage(0, "SSD", count, BigDecimal.ONE));
        }
        for (BigDecimal price : new BigDecimal[]{new BigDecimal("-0.01"), new BigDecimal("0.001"),
                new BigDecimal("92233720368547758.08")}) {
            assertThrows(IllegalArgumentException.class, () -> new PartUsage(0, "SSD", 1, price));
        }
        assertThrows(IllegalArgumentException.class, () -> new ServiceItem(0, "Работа", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new PartUsage(0, "SSD", 2, new BigDecimal("92233720368547758.07")));
        assertEquals(Long.MAX_VALUE, Money.toMinorUnits(new ServiceItem(0, "Работа", 1,
                new BigDecimal("92233720368547758.07")).calculateTotal()));
    }

    @Test
    void totalCanExceedSingleSqliteIntegerWithoutOverflow() {
        var order = order();
        order.addItem(new ServiceItem(0, "Работа", 1, new BigDecimal("92233720368547758.07")));
        order.addItem(new PartUsage(0, "Деталь", 1, new BigDecimal("92233720368547758.07")));
        assertEquals(new BigDecimal("184467440737095516.14"), order.calculateTotal());
    }

    @Test
    void closedOrdersKeepTotalsButRejectChanges() {
        for (RepairStatus status : new RepairStatus[]{RepairStatus.ISSUED, RepairStatus.CANCELLED}) {
            var original = order();
            var closed = new RepairOrder(1, original.getClient(), original.getDevice(), original.getProblem(),
                    LocalDateTime.now(), status, null, List.of(new ServiceItem(7, "Диагностика", 1, BigDecimal.TEN)));
            assertEquals(new BigDecimal("10.00"), closed.calculateTotal());
            assertThrows(IllegalStateException.class, () -> closed.addItem(new PartUsage(0, "SSD", 1, BigDecimal.ONE)));
            assertThrows(IllegalStateException.class, () -> closed.removeItem(7));
        }
    }
}
