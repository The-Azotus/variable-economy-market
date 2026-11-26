package variableeconomy.market.pricing.providers;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.pricing.PricingContext;
import variableeconomy.market.pricing.PricingProvider;
import variableeconomy.market.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.UnitPrices;

import java.math.BigDecimal;
import java.util.Optional;

/** Prices that never move: the base price, less the sell fee or plus the markup. Also every item with {@code dynamic: false}. */
public final class FixedProvider implements PricingProvider {
    private static final ResourceLocation ID = Providers.id("fixed");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        return UnitPrices.reference(ctx.basePrice());
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return Optional.of(ctx.basePrice().multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.entry().markup()))));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(1.0);
    }
}
