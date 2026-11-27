package variableeconomy.market.api.pricing;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * What a provider says one unit costs, in bits, before the engine's checks. Either both prices ({@link #of}), or one
 * reference price ({@link #reference}) to which the engine applies the item's {@code sell_fee} and {@code markup}, so
 * fees are never applied twice.
 *
 * @param pays      what the market pays for the unit; null when {@code reference} is set
 * @param charges   what the market charges for it; null when {@code reference} is set
 * @param reference a price before fees; null when both prices are given
 */
public record UnitPrices(BigDecimal pays, BigDecimal charges, BigDecimal reference) {
    public static UnitPrices of(BigDecimal pays, BigDecimal charges) {
        return new UnitPrices(Objects.requireNonNull(pays, "pays"), Objects.requireNonNull(charges, "charges"), null);
    }

    public static UnitPrices reference(BigDecimal price) {
        return new UnitPrices(null, null, Objects.requireNonNull(price, "price"));
    }

    /** A reference price from a {@code double}: refused (as a failed calculation) when it's NaN or infinite. */
    public static UnitPrices reference(double price) {
        if (!Double.isFinite(price)) {
            throw new PricingException("the price " + price + " is not a number");
        }
        return reference(BigDecimal.valueOf(price));
    }

    public boolean isReference() {
        return reference != null;
    }
}
