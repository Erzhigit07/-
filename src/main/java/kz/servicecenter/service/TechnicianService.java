package kz.servicecenter.service;

import kz.servicecenter.model.Technician;
import kz.servicecenter.repository.TechnicianRepository;
import java.util.List;
import kz.servicecenter.security.Session;

public final class TechnicianService {
    private final TechnicianRepository repository;
    private final Session session;

    public TechnicianService(Session session, TechnicianRepository repository) {
        this.session = java.util.Objects.requireNonNull(session);
        this.repository = repository;
    }

    public Technician addTechnician(String name, String phone, String specialization) {
        session.requireAdmin();
        return repository.insert(new Technician(0, name, phone, specialization));
    }

    public Technician updateTechnician(Technician expected, String name, String phone, String specialization) {
        session.requireAdmin();
        if (expected == null) throw new IllegalArgumentException("Выберите мастера.");
        return repository.update(expected, new Technician(expected.id(), name, phone, specialization));
    }

    public List<Technician> getTechnicians() { session.requireAdmin(); return repository.findAll(); }
}
