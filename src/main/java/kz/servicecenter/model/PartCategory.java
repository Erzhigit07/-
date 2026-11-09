package kz.servicecenter.model;

import java.text.Normalizer;
import java.util.Locale;

/** Stable storage codes are independent of the Russian UI labels. */
public enum PartCategory {
    PROCESSOR("Процессоры"), GRAPHICS_CARD("Видеокарты"), MOTHERBOARD("Материнские платы"),
    MEMORY("Оперативная память"), STORAGE("Накопители (HDD и SSD)"), POWER_SUPPLY("Блоки питания"),
    COOLING("Охлаждение и термоинтерфейсы"), CASE("Корпуса"), SOUND_CARD("Звуковые карты"),
    ACCESSORY("Аксессуары"), OTHER("Прочее");

    private final String label;
    PartCategory(String label) { this.label = label; }
    @Override public String toString() { return label; }

    /** Supplied CSV categories are Spanish. Unknown/missing values remain editable. */
    public static PartCategory fromDataset(String value) {
        if (value == null) return OTHER;
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return switch (normalized) {
            case "procesadores" -> PROCESSOR;
            case "tarjetas graficas" -> GRAPHICS_CARD;
            case "placas base" -> MOTHERBOARD;
            case "memoria ram" -> MEMORY;
            case "discos duros" -> STORAGE;
            case "fuentes alimentacion" -> POWER_SUPPLY;
            case "torres" -> CASE;
            case "tarjetas de sonido" -> SOUND_CARD;
            default -> OTHER;
        };
    }
}
