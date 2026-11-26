package variableeconomy.market.pricing;

/**
 * One setting a provider takes in an item's {@code pricing} object, checked when the catalog loads.
 *
 * @param fallback the value when the item doesn't set it; NaN when the provider works one out itself
 */
public record ProviderParam(String name, double min, double max, double fallback, String description) {
}
