package variableeconomy.market.api.pricing;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a pricing provider remembers about one item between trades: a few named numbers, such as the price factor
 * {@code s}. Immutable; equal when the numbers are equal. The engine saves it with the world, with the tick it was
 * written, and hands it back to the provider; providers never save anything themselves.
 */
public record ProviderState(Map<String, Double> values) {
    /** No numbers: the state of a provider that remembers nothing. */
    public static final ProviderState EMPTY = new ProviderState(Map.of());

    public ProviderState {
        values = Collections.unmodifiableMap(new TreeMap<>(values));
    }

    public static ProviderState of(String name, double value) {
        return new ProviderState(Map.of(name, value));
    }

    /** A number, or {@code fallback} when it isn't set. */
    public double get(String name, double fallback) {
        Double value = values.get(name);
        return value == null ? fallback : value;
    }

    /** A copy with one number set. */
    public ProviderState with(String name, double value) {
        TreeMap<String, Double> copy = new TreeMap<>(values);
        copy.put(name, value);
        return new ProviderState(copy);
    }
}
