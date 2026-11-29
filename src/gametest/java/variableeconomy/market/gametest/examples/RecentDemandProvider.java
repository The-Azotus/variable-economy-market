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
 * The example provider from the add-on guide ({@code docs/api.md}), word for word apart from the package: the price
 * follows the last hour's net buying. The tests register it the way another mod would, through the registration event.
 */
public final class RecentDemandProvider implements PricingProvider {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("examplemod", "recent_demand");
    private static final long HOUR = 60 * 60 * 20;
    private static final ProviderInfo INFO = ProviderInfo.of(ID, "Recent demand",
                    "the price follows the last hour's net buying", PricingApi.VERSION)
            .withParams(ProviderParam.number("depth", 1, 1_000_000, 100, "net units bought in an hour that double the price"))
            .readingActivity();

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        long net = ctx.history().bought(HOUR) - ctx.history().sold(HOUR);
        if (ctx.side() == PricingContext.Side.BUY) {
            net++; // A purchase is priced as the market will be after it, so a round trip can't pay.
        }
        double depth = ctx.number("depth", 100);
        double factor = net >= 0 ? 1 + net / depth : depth / (depth - net);
        factor = Math.max(ctx.floor(), Math.min(ctx.ceiling(), factor));
        return UnitPrices.reference(ctx.basePrice().multiply(BigDecimal.valueOf(factor)));
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        // Never below the floor, plus the markup the market adds to a reference price.
        return Optional.of(ctx.basePrice().multiply(BigDecimal.valueOf(ctx.floor()))
                .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.markup()))));
    }
}
