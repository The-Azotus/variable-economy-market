package variableeconomy.market.pricing;

import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * A way of pricing items. A provider prices one unit at a time from a state it keeps per item; the engine walks an
 * order unit by unit, moving the state after each, sums the exact prices and rounds the order once. Providers are pure:
 * they read the {@link PricingContext} and their state, and change nothing. The engine checks every price they give
 * ({@link PricingEngine}): one that isn't a number, is negative, or throws refuses the trade.
 * <p>
 * To keep round trips from paying, a provider whose prices depend on its state should price a sale at the state before
 * the unit and a purchase at the state after it, so buying N and selling them back walks the same states.
 */
public interface PricingProvider {
    ResourceLocation id();

    /** The settings it takes in an item's {@code pricing} object; any other setting is refused when the catalog loads. */
    default List<ProviderParam> params() {
        return List.of();
    }

    /** The next unit's prices; {@code ctx.side()} says which way it trades. */
    UnitPrices price(PricingContext ctx, ProviderState state);

    /** The state after one unit is sold to the market. */
    default ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return state;
    }

    /** The state after one unit is bought from the market. */
    default ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return state;
    }

    /** The state after {@code steps} recovery steps without trades. */
    default ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        return state;
    }

    /** The state of an item nobody has traded lately; also where a new item starts. */
    default ProviderState rest(PricingContext ctx) {
        return ProviderState.EMPTY;
    }

    /** The state to trade from, given the stored one: lets a provider apply limits that depend on the item now. */
    default ProviderState start(PricingContext ctx, ProviderState stored) {
        return stored;
    }

    /** Whether its prices depend on the stock, so the engine can't stop pricing an order early when the state holds still. */
    default boolean readsStock() {
        return false;
    }

    /**
     * The least one unit could ever cost to buy, before the item's {@code min_price}; empty if the provider can't say.
     * Add-ons that pay for items stay below it ({@code lowestBuyCost}).
     */
    default Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return Optional.empty();
    }

    /**
     * How the item's price stands against normal, 1.0 being normal: for charts and the ▲▼ trend. Empty to let the
     * engine compare the payout now with the payout at {@link #rest}.
     */
    default Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.empty();
    }
}
