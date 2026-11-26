package variableeconomy.market.pricing;

import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.service.PriceModel;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * What the server prices with. Trades, the market API, diagnostics, commands and the screen's rows go through here,
 * never to a pricing model directly, so the model behind it can change without touching them. Today every item is
 * priced by {@link PriceModel}, unchanged; the client still runs {@link PriceModel} itself to quote totals.
 */
public final class PricingEngine {
    private PricingEngine() {
    }

    /** An entry's pricing inputs, with the server config's defaults filled in. */
    public static PriceModel.Inputs inputs(CatalogEntry entry) {
        return PriceModel.inputs(entry);
    }

    /** The factor an item trades at, given its stored one. */
    public static double effectiveFactor(PriceModel.Inputs in, double stored) {
        return PriceModel.effectiveFactor(in, stored);
    }

    /** A sale of {@code qty} at {@code factor}: its total, rounded down, and where it leaves the factor. */
    public static PriceModel.Order sell(PriceModel.Inputs in, double factor, int qty) {
        return PriceModel.sell(in, factor, qty);
    }

    /** A purchase of {@code qty} at {@code factor}: its total, rounded up, and where it leaves the factor. */
    public static PriceModel.Order buy(PriceModel.Inputs in, double factor, int qty) {
        return PriceModel.buy(in, factor, qty);
    }

    /** What the market pays for one unit now. */
    public static long unitSellPrice(PriceModel.Inputs in, double factor) {
        return PriceModel.unitSellPrice(in, factor);
    }

    /** What the market charges for one unit now. */
    public static long unitBuyPrice(PriceModel.Inputs in, double factor) {
        return PriceModel.unitBuyPrice(in, factor);
    }

    /** What the market pays for the next unit, unrounded. Display only. */
    public static BigDecimal exactUnitSellPrice(PriceModel.Inputs in, double factor) {
        return PriceModel.exactUnitSellPrice(in, factor);
    }

    /** What the market charges for the next unit, unrounded. Display only. */
    public static BigDecimal exactUnitBuyPrice(PriceModel.Inputs in, double factor) {
        return PriceModel.exactUnitBuyPrice(in, factor);
    }

    /** Why a round trip on this item could make a profit, or empty if it can't. */
    public static Optional<String> arbitrageRisk(PriceModel.Inputs in) {
        return PriceModel.arbitrageRisk(in);
    }
}
