package kz.servicecenter.service;

import kz.servicecenter.model.*;
import kz.servicecenter.repository.RepairOrderRepository;
import kz.servicecenter.repository.TechnicianRepository;
import java.util.List;
import java.math.BigDecimal;
import kz.servicecenter.security.Session;

public final class RepairOrderService {
    private final RepairOrderRepository repository;
    private final TechnicianRepository technicians;
    private final Session session;

    public RepairOrderService(Session session, RepairOrderRepository repository, TechnicianRepository technicians) {
        this.session = java.util.Objects.requireNonNull(session);
        this.repository = repository;
        this.technicians = technicians;
    }

    public void assignTechnician(long orderId, long technicianId) {
        session.requireAdmin();
        RepairOrder order = repository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Заказ не найден."));
        Technician technician = technicians.findById(technicianId)
                .orElseThrow(() -> new IllegalArgumentException("Мастер не найден. Обновите справочник."));
        Long previousId = order.getTechnician().map(Technician::id).orElse(null);
        order.assignTechnician(technician);
        repository.updateTechnician(orderId, order.getStatus(), previousId, technicianId);
    }

    public RepairOrder createOrder(Client client, Device device, String problem) {
        session.requireAdmin();
        return repository.insert(RepairOrder.create(client, device, problem));
    }

    public List<RepairOrder> getOrders() { session.requireAdmin(); return repository.findAll(); }

    public RepairOrder getOrder(long id) {
        session.requireAdmin();
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Заказ не найден."));
    }

    public void addItem(long orderId, ItemType type, String name, int quantity, BigDecimal unitPrice) {
        RepairOrder order = getOrder(orderId);
        OrderItem item = OrderItem.create(type, 0, name, quantity, unitPrice);
        order.addItem(item);
        repository.addItem(orderId, order.getStatus(), item);
    }

    public void removeItem(long orderId, long itemId) {
        RepairOrder order = getOrder(orderId);
        order.removeItem(itemId);
        repository.removeItem(orderId, order.getStatus(), itemId);
    }

    public void changeStatus(long id, RepairStatus next) {
        session.requireAdmin();
        RepairOrder order = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Заказ не найден."));
        RepairStatus previous = order.getStatus();
        order.changeStatus(next);
        repository.updateStatus(id, previous, next);
    }
}
