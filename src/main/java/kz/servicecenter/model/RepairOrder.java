package kz.servicecenter.model;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.List;
import java.util.ArrayList;
import java.math.BigDecimal;

public final class RepairOrder {
    private final long id;
    private final Client client;
    private final Device device;
    private final String problem;
    private final LocalDateTime createdAt;
    private RepairStatus status;
    private Technician technician;
    private final List<OrderItem> items;

    public RepairOrder(long id, Client client, Device device, String problem,
                       LocalDateTime createdAt, RepairStatus status) {
        this(id, client, device, problem, createdAt, status, null);
    }

    public RepairOrder(long id, Client client, Device device, String problem,
                       LocalDateTime createdAt, RepairStatus status, Technician technician) {
        this(id, client, device, problem, createdAt, status, technician, List.of());
    }

    public RepairOrder(long id, Client client, Device device, String problem,
                       LocalDateTime createdAt, RepairStatus status, Technician technician, List<OrderItem> items) {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер заказа.");
        this.id = id;
        this.client = Objects.requireNonNull(client);
        this.device = Objects.requireNonNull(device);
        this.problem = Validation.required(problem, "Неисправность");
        this.createdAt = Objects.requireNonNull(createdAt);
        this.status = Objects.requireNonNull(status);
        if (technician != null && technician.id() == 0) {
            throw new IllegalArgumentException("Сначала сохраните мастера в справочнике.");
        }
        this.technician = technician;
        this.items = new ArrayList<>(List.copyOf(items));
    }

    public static RepairOrder create(Client client, Device device, String problem) {
        return new RepairOrder(0, client, device, problem, LocalDateTime.now(), RepairStatus.ACCEPTED);
    }

    public void changeStatus(RepairStatus next) {
        if (!status.allowedNext().contains(next)) {
            throw new IllegalArgumentException("Переход «" + status + " → " + next + "» запрещён.");
        }
        status = next;
    }

    public long getId() { return id; }
    public boolean canAssignTechnician() {
        return status != RepairStatus.ISSUED && status != RepairStatus.CANCELLED;
    }

    public void assignTechnician(Technician technician) {
        if (!canAssignTechnician()) throw new IllegalStateException("Нельзя назначить мастера закрытому заказу.");
        if (technician == null || technician.id() <= 0) {
            throw new IllegalArgumentException("Выберите мастера из справочника.");
        }
        this.technician = technician;
    }

    public Optional<Technician> getTechnician() { return Optional.ofNullable(technician); }
    public boolean canEditItems() { return status != RepairStatus.ISSUED && status != RepairStatus.CANCELLED; }

    public void addItem(OrderItem item) {
        requireEditableItems();
        if (item == null || item.id() != 0) throw new IllegalArgumentException("Добавьте новую позицию.");
        items.add(item);
    }

    public void removeItem(long itemId) {
        requireEditableItems();
        if (itemId <= 0 || !items.removeIf(item -> item.id() == itemId)) {
            throw new IllegalArgumentException("Позиция не найдена в заказе.");
        }
    }

    private void requireEditableItems() {
        if (!canEditItems()) throw new IllegalStateException("Нельзя менять стоимость закрытого заказа.");
    }

    public List<OrderItem> getItems() { return List.copyOf(items); }
    public BigDecimal calculateServicesTotal() { return totalFor(ItemType.SERVICE); }
    public BigDecimal calculatePartsTotal() { return totalFor(ItemType.PART); }
    public BigDecimal calculateTotal() { return calculateServicesTotal().add(calculatePartsTotal()); }

    private BigDecimal totalFor(ItemType type) {
        return items.stream().filter(item -> item.type() == type).map(OrderItem::calculateTotal)
                .reduce(new BigDecimal("0.00"), BigDecimal::add);
    }
    public Client getClient() { return client; }
    public Device getDevice() { return device; }
    public String getProblem() { return problem; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public RepairStatus getStatus() { return status; }
}
