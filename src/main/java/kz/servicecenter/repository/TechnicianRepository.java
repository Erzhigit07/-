package kz.servicecenter.repository;

import kz.servicecenter.model.Technician;
import java.util.List;
import java.util.Optional;

public interface TechnicianRepository {
    Technician insert(Technician technician);
    Technician update(Technician expected, Technician updated);
    List<Technician> findAll();
    Optional<Technician> findById(long id);
}
