package variableeconomy.market.gametest.examples;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.UnitPrices;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * An example pricing provider with settings: the price steps by how much the market holds. Below {@code low} units in
 * stock the item is scarce and costs {@code scarce} times its base price; from {@code high} up it's plentiful, at
 * {@code plenty} times; in between, normal. Unlimited stock is always normal.
 * <p>
 * A catalog entry uses it as {@code "pricing": {"provider": "examplemod:stock_bands", "low": 16, "high": 512}}.
 * <p>
 * Like the market's own providers, it prices a sale at the stock before the unit and a purchase at the stock after it,
 * so buying a batch and selling it straight back walks the same bands and can't profit.
 */
public final class StockBandsProvider implements PricingProvider {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("examplemod", "stock_bands");
    private static final ProviderInfo INFO = ProviderInfo.of(ID, "Stock bands",
                    "the price steps up when stock is low and down when it's high", PricingApi.VERSION)
            .withParams(
                    ProviderParam.number("low", 0, 1_000_000_000, 16, "below this stock the item is scarce"),
                    ProviderParam.number("high", 0, 1_000_000_000, 512, "from this stock up the item is plentiful"),
                    ProviderParam.number("scarce", 1, 100, 1.5, "the price factor when scarce"),
                    ProviderParam.number("plenty", 0.01, 1, 0.75, "the price factor when plentiful"));

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        return UnitPrices.reference(ctx.basePrice().multiply(BigDecimal.valueOf(factor(ctx))));
    }

    /** Never less than the plentiful price, plus the markup the market adds to a reference price. */
    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        double lowest = ctx.stock().isEmpty() ? 1.0 : Math.min(1.0, ctx.number("plenty", 0.75));
        return Optional.of(ctx.basePrice().multiply(BigDecimal.valueOf(lowest))
                .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.markup()))));
    }

    private static double factor(PricingContext ctx) {
        if (ctx.stock().isEmpty()) {
            return 1.0;
        }
        long stock = ctx.stock().getAsLong();
        long at = ctx.side() == PricingContext.Side.BUY ? stock - 1 : stock;
        if (at < ctx.number("low", 16)) {
            return ctx.number("scarce", 1.5);
        }
        return at >= ctx.number("high", 512) ? ctx.number("plenty", 0.75) : 1.0;
    }
}
