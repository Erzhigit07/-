package kz.servicecenter.model;

// id = 0 — новый клиент; сохранённый клиент всегда имеет постоянный номер.
public record Client(long id, String name, String phone) {
    public Client {
        if (id < 0) throw new IllegalArgumentException("Некорректный номер клиента.");
        name = Validation.required(name, "Имя клиента");
        phone = Validation.required(phone, "Телефон");
    }

    public Client(String name, String phone) { this(0, name, phone); }

    @Override
    public String toString() { return name + " — " + phone + " (№" + id + ")"; }
}
