package variableeconomy.market.pricing.providers;

import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.api.pricing.UnitPrices;

import java.math.BigDecimal;
import java.util.Optional;

/** Prices that never move: the base price, less the sell fee or plus the markup. Also every item with {@code dynamic: false}. */
public final class FixedProvider implements PricingProvider {
    private static final ProviderInfo INFO = ProviderInfo.of(Providers.id("fixed"), "Fixed",
            "the base price, less the sell fee or plus the markup", PricingApi.VERSION);

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        return UnitPrices.reference(ctx.basePrice());
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return Optional.of(ctx.basePrice().multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.markup()))));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(1.0);
    }
}
