package variableeconomy.market.api.pricing;

import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * A way of pricing items, which admins assign to items, classes or the whole market through the catalog's
 * {@code pricing} field. Register one with {@link RegisterPricingProvidersEvent}.
 * <p>
 * <b>How the market uses it.</b> A provider prices one unit at a time from a {@link ProviderState} the market keeps
 * per item. For an order of N units the market asks for the next unit's prices ({@link #price}), then moves the state
 * ({@link #afterSale} or {@link #afterPurchase}), N times; it sums the exact prices and rounds the order once (down for
 * what it pays, up for what it charges). Between trades it calls {@link #recover} for the recovery steps that passed,
 * which is the provider's periodic update. The same walk gives the screen's totals for every quantity.
 * <p>
 * <b>Rules.</b> A provider is pure: it reads the read-only {@link PricingContext} and its state and returns values; it
 * never changes the world, an inventory, money or saved data, and keeps nothing between calls that changes its answers.
 * It is called on the server thread only. Every price it gives is checked: one that isn't a number or is negative, or
 * an exception, refuses the trade and changes nothing ({@link PricingException} lets it say why); then the item's
 * {@code min_price} and {@code max_price} hold it within limits, and a charge below the payout is raised to it.
 * <p>
 * <b>Round trips.</b> Buying N and selling them straight back (or the reverse) should never pay. A provider whose
 * prices depend on its state should price a sale at the state before the unit and a purchase at the state after it,
 * so both directions walk the same states. The market simulates round trips on items priced by providers other than
 * its own at start and reload, and warns about any that profit, but it doesn't refuse them: that is the admin's and
 * the provider's responsibility.
 * <p>
 * Providers are trusted server code, not sandboxed.
 */
public interface PricingProvider {
    /**
     * What it is: ID, name, the settings it takes, the {@link PricingApi#VERSION} it was built against.
     *
     * @return its description; the same every call
     */
    ProviderInfo info();

    /**
     * Its ID, from {@link #info()}.
     *
     * @return the ID
     */
    default ResourceLocation id() {
        return info().id();
    }

    /**
     * Checks across an item's settings that each {@link ProviderParam} can't check alone, when the catalog loads.
     * Settings it doesn't take and values out of range are already refused before this is called.
     *
     * @param settings the item's {@code pricing} object, without {@code provider}
     * @return why the settings are wrong, one message each; empty when they're fine
     */
    default List<String> validate(JsonObject settings) {
        return List.of();
    }

    /**
     * The next unit's prices. {@link PricingContext#side()} says which way it trades; prices for display are asked
     * with {@link PricingContext.Side#NONE}, and must then give both.
     *
     * @param ctx   the item and market now
     * @param state the item's state before this unit
     * @return both prices, or one reference price the market applies its fees to
     * @throws PricingException if no price can be given; the trade is refused
     */
    UnitPrices price(PricingContext ctx, ProviderState state);

    /**
     * The state after one unit is sold to the market.
     *
     * @param ctx   the item and market as the unit sells
     * @param state the state before
     * @return the state after; the same state if selling doesn't move it
     */
    default ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return state;
    }

    /**
     * The state after one unit is bought from the market.
     *
     * @param ctx   the item and market as the unit is bought
     * @param state the state before
     * @return the state after; the same state if buying doesn't move it
     */
    default ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return state;
    }

    /**
     * The state after {@code steps} recovery steps without trades: the periodic update. The market calls it when it
     * next prices the item, for all the steps since the state was written (the server config's {@code interval_ticks}
     * each), so a provider needs no tick of its own.
     *
     * @param ctx   the item and market now
     * @param state the stored state
     * @param steps how many steps passed; may be 0
     * @return the recovered state
     */
    default ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        return state;
    }

    /**
     * The state of an item nobody has traded lately, where a new item starts, and what a price reset restores. A
     * state equal to it isn't saved.
     *
     * @param ctx the item and market now
     * @return the rest state
     */
    default ProviderState rest(PricingContext ctx) {
        return ProviderState.EMPTY;
    }

    /**
     * The state to trade from, given the stored one: lets a provider apply limits that depend on the item's settings
     * now, which may have changed since the state was saved.
     *
     * @param ctx    the item and market now
     * @param stored the stored state, recovered
     * @return the state to trade from
     */
    default ProviderState start(PricingContext ctx, ProviderState stored) {
        return stored;
    }

    /**
     * The least one unit of the item could ever cost to buy, before its {@code min_price}. Add-ons that pay players
     * for items (such as contracts) stay below it, so they can never pay more for an item than the market would charge
     * for it. Empty when the provider can't say: add-ons then use the item's {@code min_price}, or 0.
     *
     * @param ctx   the item and market now
     * @param state the item's state now
     * @return the bound, in bits
     */
    default Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return Optional.empty();
    }

    /**
     * How the item's price stands against normal, 1.0 being normal: for price charts and the ▲▼ trend. Empty to let
     * the market compare the payout now with the payout at {@link #rest}.
     *
     * @param ctx   the item and market now
     * @param state the item's state now
     * @return the index
     */
    default Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.empty();
    }
}
