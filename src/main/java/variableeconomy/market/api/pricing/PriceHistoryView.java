package variableeconomy.market.api.pricing;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Recent trading and past prices of one item, read-only. The market counts the units players buy and sell per minute
 * (1,200 ticks) for the last {@link #MAX_WINDOW_TICKS} ticks; during an order the units earlier in the same order are
 * counted too.
 */
public interface PriceHistoryView {
    /** The longest window the market keeps: four hours of game time. */
    long MAX_WINDOW_TICKS = 4 * 60 * 1200;

    /**
     * Units players bought from the market in the last {@code ticks} ticks, counted by whole minutes.
     *
     * @param ticks the window, up to {@link #MAX_WINDOW_TICKS}
     * @return the units
     */
    long bought(long ticks);

    /**
     * Units players sold to the market in the last {@code ticks} ticks, counted by whole minutes.
     *
     * @param ticks the window, up to {@link #MAX_WINDOW_TICKS}
     * @return the units
     */
    long sold(long ticks);

    /**
     * How the item's price stood against normal at each recovery step, oldest first, at most 64 points.
     *
     * @return the points, 1.0 being normal
     */
    List<Double> indexPoints();

    /**
     * What a unit paid, on average, in the last sale to the market.
     *
     * @return bits per unit; empty if nobody has sold the item since the market started keeping it
     */
    Optional<BigDecimal> lastSellPrice();

    /**
     * What a unit cost, on average, in the last purchase from the market.
     *
     * @return bits per unit; empty if nobody has bought the item since the market started keeping it
     */
    Optional<BigDecimal> lastBuyPrice();
}
