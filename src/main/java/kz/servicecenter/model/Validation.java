package kz.servicecenter.model;

final class Validation {
    private Validation() { }

    static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Заполните поле «" + field + "».");
        }
        return value.strip();
    }
}
