package kz.servicecenter.model;

import java.math.BigDecimal;

public record PartUsage(long id, String name, int quantity, BigDecimal unitPrice) implements OrderItem {
    public PartUsage {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер позиции.");
        name = Validation.required(name, "Название запчасти");
        unitPrice = Money.validatePrice(unitPrice, quantity);
    }

    @Override public ItemType type() { return ItemType.PART; }
}
