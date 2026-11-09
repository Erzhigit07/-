package kz.servicecenter.repository;

import kz.servicecenter.model.Part;
import java.util.List;
import java.util.Optional;

public interface PartRepository {
    Part insert(Part value);
    Part update(Part expected, Part updated);
    List<Part> findAll();
    Optional<Part> findById(long id);
}
