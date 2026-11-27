package variableeconomy.market.pricing.providers;

import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.api.pricing.UnitPrices;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Prices from the stock: {@code base × clamp((reference_stock / stock)^elasticity, floor, ceiling)}, so an item is dear
 * when the market holds little and cheap when it holds a lot. A sale is priced at the stock before it and a purchase at
 * the stock after it, so a round trip walks the same stock levels and can't pay. Unlimited stock is priced at base.
 */
public final class StockBasedProvider implements PricingProvider {
    public static final String ELASTICITY = "elasticity";
    public static final String REFERENCE_STOCK = "reference_stock";
    private static final double DEFAULT_REFERENCE = 64;
    private static final ProviderInfo INFO = ProviderInfo.of(Providers.id("stock_based"), "Stock-based",
            "dear when the market holds little, cheap when it holds a lot", PricingApi.VERSION).withParams(
            ProviderParam.number(ELASTICITY, 0, 5, 0.5, "how strongly the stock moves the price"),
            ProviderParam.number(REFERENCE_STOCK, 1, 1e12, Double.NaN,
                    "the stock at which the price is normal; default target_stock, else half of max_stock, else 64")).readingStock();

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    /** The stock at which the item is priced at base. */
    static double referenceStock(PricingContext ctx) {
        double fallback = ctx.targetStock().isPresent() ? ctx.targetStock().getAsLong()
                : ctx.maxStock().isPresent() ? ctx.maxStock().getAsLong() / 2.0 : DEFAULT_REFERENCE;
        return Math.max(1, ctx.number(REFERENCE_STOCK, fallback));
    }

    /** The price against normal at this stock. */
    static double factor(PricingContext ctx, long stock) {
        double floor = ctx.floor();
        double ceiling = ctx.ceiling();
        if (stock <= 0) {
            return ceiling;
        }
        double raw = Math.pow(referenceStock(ctx) / stock, ctx.number(ELASTICITY, 0.5));
        return Math.max(floor, Math.min(ceiling, raw));
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        if (ctx.stock().isEmpty()) {
            return UnitPrices.reference(ctx.basePrice());
        }
        long stock = ctx.stock().getAsLong();
        long at = ctx.side() == PricingContext.Side.BUY ? stock - 1 : stock;
        return UnitPrices.reference(ctx.basePrice().multiply(BigDecimal.valueOf(factor(ctx, at))));
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        double lowest = ctx.stock().isEmpty() ? 1.0 : ctx.floor();
        return Optional.of(ctx.basePrice().multiply(BigDecimal.valueOf(lowest))
                .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.markup()))));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(ctx.stock().isEmpty() ? 1.0 : factor(ctx, ctx.stock().getAsLong()));
    }
}
