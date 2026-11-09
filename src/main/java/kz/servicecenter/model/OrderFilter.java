package kz.servicecenter.model;

import java.util.Locale;
import java.util.function.Predicate;

/** Условия объединяются через И. technicianId: null — все, 0 — без мастера. */
public record OrderFilter(String orderNumber, String clientName, RepairStatus status,
                          Long technicianId) implements Predicate<RepairOrder> {
    public OrderFilter {
        orderNumber = orderNumber == null ? "" : orderNumber.strip();
        if (!orderNumber.isEmpty()) {
            try {
                if (!orderNumber.matches("[0-9]+")) throw new NumberFormatException();
                long id = Long.parseLong(orderNumber);
                if (id <= 0) throw new NumberFormatException();
                orderNumber = Long.toString(id);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Номер заказа должен быть целым числом от 1 до " + Long.MAX_VALUE + ".");
            }
        }
        clientName = clientName == null ? "" : clientName.strip().toLowerCase(Locale.ROOT);
        if (technicianId != null && technicianId < 0) throw new IllegalArgumentException("Некорректный номер мастера.");
    }

    @Override
    public boolean test(RepairOrder order) {
        return (orderNumber.isEmpty() || orderNumber.equals(Long.toString(order.getId())))
                && order.getClient().name().toLowerCase(Locale.ROOT).contains(clientName)
                && (status == null || order.getStatus() == status)
                && (technicianId == null || technicianId.equals(order.getTechnician().map(Technician::id).orElse(0L)));
    }
}
