package kz.servicecenter.service;

import kz.servicecenter.model.Client;
import kz.servicecenter.model.RepairOrder;
import kz.servicecenter.repository.ClientRepository;
import kz.servicecenter.repository.RepairOrderRepository;
import java.util.List;
import kz.servicecenter.security.Session;

public final class ClientService {
    private final ClientRepository clients;
    private final RepairOrderRepository orders;
    private final Session session;

    public ClientService(Session session, ClientRepository clients, RepairOrderRepository orders) {
        this.session = java.util.Objects.requireNonNull(session);
        this.clients = clients;
        this.orders = orders;
    }

    public List<Client> getClients() { session.requireAdmin(); return clients.findAll(); }

    public Client addClient(String name, String phone) { session.requireAdmin(); return clients.insert(new Client(name, phone)); }

    public Client updateClient(Client expected, String name, String phone) {
        session.requireAdmin();
        if (expected == null) throw new IllegalArgumentException("Выберите клиента.");
        return clients.update(expected, new Client(expected.id(), name, phone));
    }

    public List<RepairOrder> getHistory(long clientId) {
        session.requireAdmin();
        clients.findById(clientId).orElseThrow(() -> new IllegalArgumentException("Клиент не найден."));
        return orders.findByClientId(clientId);
    }
}
