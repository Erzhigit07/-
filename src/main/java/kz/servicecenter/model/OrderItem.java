package kz.servicecenter.model;

import java.math.BigDecimal;

/** Неизменяемая позиция заказа. Цена фиксируется на момент добавления. */
public sealed interface OrderItem permits ServiceItem, PartUsage {
    long id();
    String name();
    int quantity();
    BigDecimal unitPrice();
    ItemType type();

    default BigDecimal calculateTotal() { return unitPrice().multiply(BigDecimal.valueOf(quantity())); }

    static OrderItem create(ItemType type, long id, String name, int quantity, BigDecimal unitPrice) {
        if (type == null) throw new IllegalArgumentException("Выберите тип позиции.");
        return switch (type) {
            case SERVICE -> new ServiceItem(id, name, quantity, unitPrice);
            case PART -> new PartUsage(id, name, quantity, unitPrice);
        };
    }
}
