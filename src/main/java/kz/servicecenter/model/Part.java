package kz.servicecenter.model;

import java.math.BigDecimal;
import java.util.Locale;

public record Part(long id, String sku, String name, BigDecimal unitPrice, PartCategory category) {
    public Part {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер комплектующего.");
        if (sku != null && sku.codePoints().anyMatch(Part::isInvisible)) {
            throw new IllegalArgumentException("Артикул не должен содержать управляющие символы, переносы строк или невидимые символы форматирования.");
        }
        sku = Validation.required(sku, "Артикул").toUpperCase(Locale.ROOT);
        if (sku.codePointCount(0, sku.length()) > 80) {
            throw new IllegalArgumentException("Артикул должен содержать от 1 до 80 символов после удаления пробелов по краям и перевода в верхний регистр.");
        }
        name = Validation.required(name, "Название комплектующего");
        unitPrice = Money.validatePrice(unitPrice, 1);
        if (category == null) throw new IllegalArgumentException("Выберите категорию комплектующего.");
    }

    public Part(long id, String sku, String name, BigDecimal unitPrice) {
        this(id, sku, name, unitPrice, PartCategory.OTHER);
    }

    private static boolean isInvisible(int codePoint) {
        int type = Character.getType(codePoint);
        return Character.isISOControl(codePoint) || type == Character.FORMAT
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.SURROGATE;
    }

    @Override
    public String toString() { return sku + " — " + name + " — " + Money.format(unitPrice); }
}
