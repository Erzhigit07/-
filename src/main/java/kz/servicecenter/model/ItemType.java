package kz.servicecenter.model;

public enum ItemType {
    SERVICE("Работа"), PART("Комплектующее");

    private final String label;
    ItemType(String label) { this.label = label; }
    @Override public String toString() { return label; }
}
