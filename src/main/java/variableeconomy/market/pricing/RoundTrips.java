package variableeconomy.market.pricing;

import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.stock.StockLedger;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * A check by simulation that a round trip can't profit, for providers whose maths isn't proven: buy N then sell them
 * back, and sell N then buy them back, from a rested state and from states pushed far down and up, for a few sizes.
 * Like the market's other round-trip checks it only warns; it doesn't refuse the item.
 */
public final class RoundTrips {
    private static final List<Integer> SIZES = List.of(1, 64, 640);
    private static final int PUSH = 2000;

    private RoundTrips() {
    }

    /** Why a round trip on this item could make a profit, or empty if none of the simulated ones did. */
    public static Optional<String> check(CatalogEntry entry) {
        try {
            for (int size : SIZES) {
                for (ProviderState start : starts(entry, size)) {
                    OptionalLong stock = stock(entry, size);
                    PricingEngine.Priced priced = PricingEngine.simulated(entry, start, stock);
                    // Buy, then sell back.
                    PricingEngine.Order bought = PricingEngine.buy(priced, size);
                    // The second leg sees the first one's units in the recent activity, as a real trade would.
                    PricingEngine.Order resold = PricingEngine.sell(PricingEngine.simulated(entry, bought.after(), shift(stock, -size),
                            size, 0), size);
                    if (resold.total() > bought.total()) {
                        return Optional.of("buying %d for %d and selling them back for %d".formatted(size, bought.total(), resold.total()));
                    }
                    // Sell, then buy back.
                    PricingEngine.Order sold = PricingEngine.sell(priced, size);
                    OptionalLong afterSale = stock.isPresent()
                            ? OptionalLong.of(StockLedger.afterSale(entry, stock.getAsLong(), size)) : stock;
                    PricingEngine.Order boughtBack = PricingEngine.buy(PricingEngine.simulated(entry, sold.after(), afterSale, 0, size), size);
                    if (sold.total() > boughtBack.total()) {
                        return Optional.of("selling %d for %d and buying them back for %d".formatted(size, sold.total(), boughtBack.total()));
                    }
                }
            }
            return Optional.empty();
        } catch (PricingException e) {
            return Optional.of("its pricing fails: " + e.getMessage());
        }
    }

    /** Rest, and the states after many units sold and many bought from rest. */
    private static List<ProviderState> starts(CatalogEntry entry, int size) {
        PricingEngine.Priced rest = PricingEngine.simulated(entry, ProviderState.EMPTY, stock(entry, size));
        ProviderState at = rest.provider().rest(rest.context());
        PricingEngine.Priced fromRest = PricingEngine.simulated(entry, at, stock(entry, PUSH));
        return List.of(at, PricingEngine.sell(fromRest, PUSH).after(), PricingEngine.buy(fromRest, PUSH).after());
    }

    private static OptionalLong stock(CatalogEntry entry, int size) {
        return entry.unlimitedStock() ? OptionalLong.empty() : OptionalLong.of(2L * size + 64);
    }

    private static OptionalLong shift(OptionalLong stock, int by) {
        return stock.isEmpty() ? stock : OptionalLong.of(Math.max(0, stock.getAsLong() + by));
    }
}
