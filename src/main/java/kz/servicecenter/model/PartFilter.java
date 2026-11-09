package kz.servicecenter.model;

import java.util.Locale;
import java.util.function.Predicate;

/** Null category means all categories; text and category conditions apply together. */
public record PartFilter(String query, PartCategory category) implements Predicate<Part> {
    public PartFilter { query = query == null ? "" : query.strip().toLowerCase(Locale.ROOT); }
    @Override public boolean test(Part part) {
        return part != null && (category == null || part.category() == category)
                && (part.sku().toLowerCase(Locale.ROOT).contains(query)
                || part.name().toLowerCase(Locale.ROOT).contains(query));
    }
}
