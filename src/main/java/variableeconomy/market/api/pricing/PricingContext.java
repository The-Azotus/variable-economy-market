package variableeconomy.market.api.pricing;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * What a {@link PricingProvider} may read about the item it prices and the market. Read-only: a fresh view for each
 * call, never the market itself. During an order, {@link #stock()} and {@link #history()} already count the units
 * earlier in the same order, so a provider sees the order move the market as it goes.
 * <p>
 * Prices are in bits. The item's settings are its resolved catalog fields, with the server config's defaults filled in.
 */
public interface PricingContext {
    /** Which way a unit trades. */
    enum Side {
        /** The market buys the unit from a player: what it pays counts. */
        SELL,
        /** The market sells the unit to a player: what it charges counts. */
        BUY,
        /** Neither: prices for display or a check; give both. */
        NONE
    }

    /** How the market's stock of an item behaves. */
    enum StockPolicy {
        /** The market keeps a stock that players' sales add to and purchases take from, and may restock. */
        FINITE,
        /** Like {@code FINITE}, but only what players sell is ever there. */
        PLAYER_SUPPLIED,
        /** Never runs out; {@link #stock()} is empty. */
        UNLIMITED
    }

    /**
     * The item's ID.
     *
     * @return the ID
     */
    ResourceLocation itemId();

    /**
     * The item.
     *
     * @return the item
     */
    Item item();

    /**
     * The item class the catalog gives it, such as {@code variable_economy:common_resource}.
     *
     * @return the class; empty if it has none
     */
    Optional<ResourceLocation> itemClass();

    /**
     * The item's base price.
     *
     * @return the base price, in bits
     */
    BigDecimal basePrice();

    /**
     * The markup: a reference price is charged at {@code price × (1 + markup)}.
     *
     * @return the markup, 0.5 for 50%
     */
    double markup();

    /**
     * The sell fee: a reference price is paid at {@code price × (1 − sell_fee)}.
     *
     * @return the fee, 0.1 for 10%
     */
    double sellFee();

    /**
     * The item's {@code floor} field: the least share of normal its price should fall to.
     *
     * @return the floor, such as 0.25
     */
    double floor();

    /**
     * The item's {@code ceiling} field: the most share of normal its price should rise to.
     *
     * @return the ceiling, such as 4.0
     */
    double ceiling();

    /**
     * The item's {@code recovery} field: the share of the way back to normal a price recovers at each step.
     *
     * @return the recovery, such as 0.02
     */
    double recovery();

    /**
     * The item's {@code min_price}. The market applies it after the provider; it's here for providers that want to
     * know it.
     *
     * @return the least one unit may pay or cost; empty if unset
     */
    OptionalDouble minPrice();

    /**
     * The item's {@code max_price}, applied by the market after the provider.
     *
     * @return the most one unit may pay or cost; empty if unset
     */
    OptionalDouble maxPrice();

    /**
     * How the item's stock behaves.
     *
     * @return the policy
     */
    StockPolicy stockPolicy();

    /**
     * The market's stock of the item as it would be at this unit of the order.
     *
     * @return the stock; empty when it's unlimited
     */
    OptionalLong stock();

    /**
     * The stock the item started with.
     *
     * @return {@code start_stock}
     */
    long startStock();

    /**
     * The stock the market keeps back from buyers.
     *
     * @return {@code min_stock}
     */
    long minStock();

    /**
     * The most the market holds.
     *
     * @return {@code max_stock}; empty if there's no maximum
     */
    OptionalLong maxStock();

    /**
     * The stock the market restocks toward.
     *
     * @return {@code target_stock}; empty if unset
     */
    OptionalLong targetStock();

    /**
     * Which way this unit trades.
     *
     * @return the side
     */
    Side side();

    /**
     * The market's clock: overworld game time, which doesn't run while the server is stopped.
     *
     * @return the current tick
     */
    long now();

    /**
     * How long ago the item's state was last written (a trade, or its first price).
     *
     * @return ticks; 0 if it has never been written
     */
    long ticksSinceUpdate();

    /**
     * A number setting from the item's {@code pricing} object.
     *
     * @param name the setting
     * @return its value; empty when the item doesn't set it
     */
    OptionalDouble number(String name);

    /**
     * A number setting, or a fallback.
     *
     * @param name     the setting
     * @param fallback the value when the item doesn't set it
     * @return its value
     */
    default double number(String name, double fallback) {
        return number(name).orElse(fallback);
    }

    /**
     * A text setting from the item's {@code pricing} object.
     *
     * @param name the setting
     * @return its value; empty when the item doesn't set it
     */
    Optional<String> text(String name);

    /**
     * Recent trading and past prices of the item.
     *
     * @return a read-only view
     */
    PriceHistoryView history();
}
