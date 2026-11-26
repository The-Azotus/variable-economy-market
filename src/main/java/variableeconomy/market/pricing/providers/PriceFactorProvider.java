package variableeconomy.market.pricing.providers;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.pricing.PricingContext;
import variableeconomy.market.pricing.PricingProvider;
import variableeconomy.market.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.UnitPrices;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.PriceModel;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The market's supply-and-demand factor, {@link PriceModel}, unchanged: each item has a factor {@code s}, 1.0 at rest;
 * each unit sold multiplies it by {@code 1 − sell_impact} down to {@code floor}, each unit bought by
 * {@code 1 + buy_impact} up to {@code ceiling}, and it recovers toward 1.0 at each step. Its settings are the catalog
 * fields {@code sell_impact}, {@code buy_impact}, {@code recovery}, {@code floor}, {@code ceiling} and
 * {@code min_buy_markup}.
 */
public final class PriceFactorProvider implements PricingProvider {
    private static final ResourceLocation ID = Providers.id("price_factor");
    /** The state's one number. */
    public static final String S = "s";
    private static final ProviderState REST = ProviderState.of(S, 1.0);

    @Override
    public ResourceLocation id() {
        return ID;
    }

    private static double s(ProviderState state) {
        return state.get(S, 1.0);
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        double factor = s(state);
        return UnitPrices.of(PriceModel.exactUnitSellPrice(ctx.inputs(), factor), PriceModel.exactUnitBuyPrice(ctx.inputs(), factor));
    }

    @Override
    public ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return ProviderState.of(S, PriceModel.afterSale(ctx.inputs(), s(state)));
    }

    @Override
    public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return ProviderState.of(S, PriceModel.afterPurchase(ctx.inputs(), s(state)));
    }

    @Override
    public ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        return ProviderState.of(S, PriceModel.recoveredSteps(s(state), steps, ctx.inputs().recovery()));
    }

    @Override
    public ProviderState rest(PricingContext ctx) {
        return REST;
    }

    /** Unlimited items never trade above 1.0, and fixed ones always at it. */
    @Override
    public ProviderState start(PricingContext ctx, ProviderState stored) {
        return ProviderState.of(S, PriceModel.effectiveFactor(ctx.inputs(), s(stored)));
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return MarketService.lowestUnitBuyPrice(ctx.entry(), ctx.inputs(), s(state));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(s(state));
    }
}
