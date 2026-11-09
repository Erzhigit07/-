package kz.servicecenter.repository;

import kz.servicecenter.model.Client;
import java.util.List;
import java.util.Optional;

public interface ClientRepository {
    Client insert(Client client);
    Client update(Client expected, Client updated);
    List<Client> findAll();
    Optional<Client> findById(long id);
}
