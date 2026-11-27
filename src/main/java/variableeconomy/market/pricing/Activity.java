package variableeconomy.market.pricing;

import variableeconomy.market.api.pricing.PriceHistoryView;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The engine's {@link PriceHistoryView}: an item's saved activity, its price history, and the units of the order
 * being priced so far ({@code orderBought}, {@code orderSold}), which count as if already traded.
 *
 * @param saved   the item's saved activity; null if it has none
 * @param history its price index points
 * @param now     the current tick
 */
public record Activity(MarketActivity.Item saved, MarketStockData.History history, long now, long orderBought,
                       long orderSold) implements PriceHistoryView {
    /** No trading and no history: for simulations and checks. */
    public static Activity none(long now) {
        return new Activity(null, new MarketStockData.History(new long[0], new float[0]), now, 0, 0);
    }

    /** The same view with one more unit of the order bought ({@code buy}) or sold. */
    public Activity plusOne(boolean buy) {
        return buy ? new Activity(saved, history, now, orderBought + 1, orderSold)
                : new Activity(saved, history, now, orderBought, orderSold + 1);
    }

    private long count(boolean buy, long ticks) {
        long window = Math.max(0, Math.min(ticks, MAX_WINDOW_TICKS));
        long stored = saved == null ? 0 : saved.count(buy, MarketActivity.minute(now - window));
        long sum = stored + (buy ? orderBought : orderSold);
        return sum < 0 ? Long.MAX_VALUE : sum;
    }

    @Override
    public long bought(long ticks) {
        return count(true, ticks);
    }

    @Override
    public long sold(long ticks) {
        return count(false, ticks);
    }

    @Override
    public List<Double> indexPoints() {
        List<Double> points = new ArrayList<>(history.factors().length);
        for (float value : history.factors()) {
            points.add((double) value);
        }
        return List.copyOf(points);
    }

    @Override
    public Optional<BigDecimal> lastSellPrice() {
        return saved == null ? Optional.empty() : saved.lastSell();
    }

    @Override
    public Optional<BigDecimal> lastBuyPrice() {
        return saved == null ? Optional.empty() : saved.lastBuy();
    }
}
