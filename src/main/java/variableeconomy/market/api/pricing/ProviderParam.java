package variableeconomy.market.api.pricing;

import java.util.Objects;

/**
 * One setting a {@link PricingProvider} takes in an item's {@code pricing} object, checked when the catalog loads: a
 * number within a range, or a text. Make one with {@link #number} or {@link #text}.
 *
 * @param name        the setting's name in the {@code pricing} object
 * @param kind        a number or a text
 * @param min         the least a number may be
 * @param max         the most a number may be
 * @param fallback    a number's value when the item doesn't set it; NaN when the provider works one out itself
 * @param description one line for admins
 */
public record ProviderParam(String name, Kind kind, double min, double max, double fallback, String description) {
    /** What kind of value a setting holds. */
    public enum Kind {
        /** A number. */
        NUMBER,
        /** A text, such as a formula. */
        TEXT
    }

    /**
     * Checks nothing is missing.
     *
     * @param name        its name
     * @param kind        its kind
     * @param min         the least a number may be
     * @param max         the most a number may be
     * @param fallback    a number's value when unset
     * @param description one line for admins
     */
    public ProviderParam {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(description, "description");
    }

    /**
     * A number setting.
     *
     * @param name        its name
     * @param min         the least it may be
     * @param max         the most it may be
     * @param fallback    its value when unset; NaN when the provider works one out itself
     * @param description one line for admins
     * @return the setting
     */
    public static ProviderParam number(String name, double min, double max, double fallback, String description) {
        return new ProviderParam(name, Kind.NUMBER, min, max, fallback, description);
    }

    /**
     * A text setting.
     *
     * @param name        its name
     * @param description one line for admins
     * @return the setting
     */
    public static ProviderParam text(String name, String description) {
        return new ProviderParam(name, Kind.TEXT, 0, 0, Double.NaN, description);
    }
}
