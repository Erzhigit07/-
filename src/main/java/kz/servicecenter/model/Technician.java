package kz.servicecenter.model;

public record Technician(long id, String name, String phone, String specialization) {
    public Technician {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер мастера.");
        name = Validation.required(name, "Имя мастера");
        phone = Validation.required(phone, "Телефон мастера");
        specialization = Validation.required(specialization, "Специализация");
    }

    @Override
    public String toString() { return name + " — " + specialization + " (№" + id + ")"; }
}
