package variableeconomy.market.pricing.providers;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.pricing.PricingContext;
import variableeconomy.market.pricing.PricingProvider;
import variableeconomy.market.pricing.ProviderParam;
import variableeconomy.market.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.UnitPrices;
import variableeconomy.market.stock.StockRules;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Prices from the stock: {@code base × clamp((reference_stock / stock)^elasticity, floor, ceiling)}, so an item is dear
 * when the market holds little and cheap when it holds a lot. A sale is priced at the stock before it and a purchase at
 * the stock after it, so a round trip walks the same stock levels and can't pay. Unlimited stock is priced at base.
 */
public final class StockBasedProvider implements PricingProvider {
    private static final ResourceLocation ID = Providers.id("stock_based");
    public static final String ELASTICITY = "elasticity";
    public static final String REFERENCE_STOCK = "reference_stock";
    private static final double DEFAULT_REFERENCE = 64;

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public List<ProviderParam> params() {
        return List.of(
                new ProviderParam(ELASTICITY, 0, 5, 0.5, "how strongly the stock moves the price"),
                new ProviderParam(REFERENCE_STOCK, 1, 1e12, Double.NaN,
                        "the stock at which the price is normal; default target_stock, else half of max_stock, else 64"));
    }

    /** The stock at which the item is priced at base. */
    static double referenceStock(PricingContext ctx) {
        StockRules rules = ctx.entry().stock();
        double fallback = rules.targetStock().isPresent() ? rules.targetStock().getAsLong()
                : rules.maxStock().isPresent() ? rules.maxStock().getAsLong() / 2.0 : DEFAULT_REFERENCE;
        return Math.max(1, ctx.param(REFERENCE_STOCK, fallback));
    }

    /** The price against normal at this stock. */
    static double factor(PricingContext ctx, long stock) {
        double floor = ctx.inputs().floor();
        double ceiling = ctx.inputs().ceiling();
        if (stock <= 0) {
            return ceiling;
        }
        double raw = Math.pow(referenceStock(ctx) / stock, ctx.param(ELASTICITY, 0.5));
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
    public boolean readsStock() {
        return true;
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        double lowest = ctx.stock().isEmpty() ? 1.0 : ctx.inputs().floor();
        return Optional.of(ctx.basePrice().multiply(BigDecimal.valueOf(lowest))
                .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.entry().markup()))));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(ctx.stock().isEmpty() ? 1.0 : factor(ctx, ctx.stock().getAsLong()));
    }
}
