package kz.servicecenter.service;

import kz.servicecenter.model.Part;
import kz.servicecenter.model.PartCategory;
import kz.servicecenter.repository.PartRepository;
import java.math.BigDecimal;
import java.util.List;
import kz.servicecenter.security.Session;

public final class PartService {
    private final PartRepository repository;
    private final Session session;

    public PartService(Session session, PartRepository repository) {
        this.session = java.util.Objects.requireNonNull(session);
        this.repository = repository;
    }

    public List<Part> getParts() { session.requireAdmin(); return repository.findAll(); }

    public Part addPart(String sku, String name, BigDecimal price) {
        return addPart(sku, name, price, PartCategory.OTHER);
    }

    public Part addPart(String sku, String name, BigDecimal price, PartCategory category) {
        session.requireAdmin();
        return repository.insert(new Part(0, sku, name, price, category));
    }

    public Part updatePart(Part expected, String sku, String name, BigDecimal price) {
        return updatePart(expected, sku, name, price, expected == null ? null : expected.category());
    }

    public Part updatePart(Part expected, String sku, String name, BigDecimal price, PartCategory category) {
        session.requireAdmin();
        if (expected == null) throw new IllegalArgumentException("Выберите комплектующее.");
        return repository.update(expected, new Part(expected.id(), sku, name, price, category));
    }
}
