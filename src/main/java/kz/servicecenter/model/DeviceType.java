package kz.servicecenter.model;

public enum DeviceType {
    LAPTOP("Ноутбук"), DESKTOP("Стационарный компьютер");

    private final String label;

    DeviceType(String label) { this.label = label; }

    @Override
    public String toString() { return label; }
}
