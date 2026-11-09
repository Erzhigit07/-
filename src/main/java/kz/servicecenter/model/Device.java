package kz.servicecenter.model;

import java.util.Objects;

public record Device(DeviceType type, String manufacturer, String model, String serialNumber) {
    public Device {
        Objects.requireNonNull(type, "Выберите тип устройства.");
        manufacturer = Validation.required(manufacturer, "Производитель");
        model = Validation.required(model, "Модель");
        serialNumber = serialNumber == null ? "" : serialNumber.strip();
    }

    @Override
    public String toString() { return type + ": " + manufacturer + " " + model; }
}
