package variableeconomy.market.pricing.providers;

import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.pricing.EngineContext;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.api.pricing.UnitPrices;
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
    private static final ProviderInfo INFO = ProviderInfo.of(Providers.id("price_factor"), "Price factor",
            "supply and demand: sales lower a factor, purchases raise it, and it recovers toward normal", PricingApi.VERSION);
    /** The state's one number. */
    public static final String S = "s";
    private static final ProviderState REST = ProviderState.of(S, 1.0);

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    private static PriceModel.Inputs in(PricingContext ctx) {
        return EngineContext.of(ctx).inputs();
    }

    private static double s(ProviderState state) {
        return state.get(S, 1.0);
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        double factor = s(state);
        return UnitPrices.of(PriceModel.exactUnitSellPrice(in(ctx), factor), PriceModel.exactUnitBuyPrice(in(ctx), factor));
    }

    @Override
    public ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return ProviderState.of(S, PriceModel.afterSale(in(ctx), s(state)));
    }

    @Override
    public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return ProviderState.of(S, PriceModel.afterPurchase(in(ctx), s(state)));
    }

    @Override
    public ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        return ProviderState.of(S, PriceModel.recoveredSteps(s(state), steps, ctx.recovery()));
    }

    @Override
    public ProviderState rest(PricingContext ctx) {
        return REST;
    }

    /** Unlimited items never trade above 1.0, and fixed ones always at it. */
    @Override
    public ProviderState start(PricingContext ctx, ProviderState stored) {
        return ProviderState.of(S, PriceModel.effectiveFactor(in(ctx), s(stored)));
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return MarketService.lowestUnitBuyPrice(EngineContext.of(ctx).entry(), in(ctx), s(state));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(s(state));
    }
}
