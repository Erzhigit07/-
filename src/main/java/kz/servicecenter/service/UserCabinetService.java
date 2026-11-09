package kz.servicecenter.service;

import kz.servicecenter.model.Client;
import kz.servicecenter.model.RepairOrder;
import kz.servicecenter.repository.ClientRepository;
import kz.servicecenter.repository.RepairOrderRepository;
import kz.servicecenter.security.Session;
import java.util.List;
import java.util.Objects;

/** The client id always comes from the authenticated session, never from a form. */
public final class UserCabinetService {
    private final Session session;
    private final ClientRepository clients;
    private final RepairOrderRepository orders;

    public UserCabinetService(Session session, ClientRepository clients, RepairOrderRepository orders) {
        this.session = Objects.requireNonNull(session);
        this.clients = clients;
        this.orders = orders;
    }

    public Client getProfile() {
        return clients.findById(session.requireUser()).orElseThrow(() -> new IllegalStateException("Профиль не найден."));
    }

    public List<RepairOrder> getMyOrders() { return orders.findByClientId(session.requireUser()); }

    public RepairOrder getMyOrder(long orderId) {
        long clientId = session.requireUser();
        return orders.findById(orderId).filter(order -> order.getClient().id() == clientId)
                .orElseThrow(() -> new IllegalArgumentException("Заказ не найден."));
    }
}
