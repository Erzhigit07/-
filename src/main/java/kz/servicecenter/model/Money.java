package kz.servicecenter.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class Money {
    private Money() { }

    public static BigDecimal validatePrice(BigDecimal value, int quantity) {
        if (quantity <= 0) throw new IllegalArgumentException("Количество должно быть целым числом больше нуля.");
        if (value == null || value.signum() < 0) throw new IllegalArgumentException("Цена не может быть отрицательной.");
        try {
            BigDecimal price = value.setScale(2, RoundingMode.UNNECESSARY);
            // Каждая сумма позиции должна точно помещаться в INTEGER SQLite.
            price.multiply(BigDecimal.valueOf(quantity)).movePointRight(2).longValueExact();
            return price;
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Цена должна содержать не более двух знаков после запятой; сумма позиции слишком велика либо имеет лишние дробные знаки.");
        }
    }

    public static long toMinorUnits(BigDecimal value) { return value.movePointRight(2).longValueExact(); }
    public static BigDecimal fromMinorUnits(long value) { return BigDecimal.valueOf(value, 2); }
    public static String format(BigDecimal value) { return value.setScale(2).toPlainString().replace('.', ','); }
}
