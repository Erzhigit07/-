package kz.servicecenter.repository;

import kz.servicecenter.model.RepairOrder;
import kz.servicecenter.model.RepairStatus;
import kz.servicecenter.model.OrderItem;
import java.util.List;
import java.util.Optional;

public interface RepairOrderRepository {
    RepairOrder insert(RepairOrder order);
    List<RepairOrder> findAll();
    List<RepairOrder> findByClientId(long clientId);
    Optional<RepairOrder> findById(long id);
    void updateStatus(long id, RepairStatus expected, RepairStatus next);
    void updateTechnician(long id, RepairStatus expectedStatus, Long expectedTechnicianId, long technicianId);
    void addItem(long orderId, RepairStatus expectedStatus, OrderItem item);
    void removeItem(long orderId, RepairStatus expectedStatus, long itemId);
}
