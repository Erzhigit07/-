package kz.servicecenter.model;

import java.math.BigDecimal;

public record ServiceItem(long id, String name, int quantity, BigDecimal unitPrice) implements OrderItem {
    public ServiceItem {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер позиции.");
        name = Validation.required(name, "Название работы");
        unitPrice = Money.validatePrice(unitPrice, quantity);
    }

    @Override public ItemType type() { return ItemType.SERVICE; }
}
