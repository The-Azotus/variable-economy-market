package variableeconomy.market.pricing.providers;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.pricing.PricingContext;
import variableeconomy.market.pricing.PricingProvider;
import variableeconomy.market.pricing.ProviderParam;
import variableeconomy.market.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.UnitPrices;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * Prices from recent demand: {@code v} counts units bought minus units sold, and fades toward 0 by {@code recovery} at
 * each step. The price is {@code base × f(v)}, clamped to the floor and ceiling, with {@code f(v) = 1 + v/depth} for
 * net buying and {@code depth/(depth − v)} for net selling: {@code depth} more units bought doubles it, and as many
 * sold halves it. A sale is priced at the state before it and a purchase at the state after it, so a round trip walks
 * the same states and can't pay.
 */
public final class SupplyDemandProvider implements PricingProvider {
    private static final ResourceLocation ID = Providers.id("supply_demand");
    public static final String V = "v";
    public static final String DEPTH = "depth";
    private static final ProviderState REST = ProviderState.of(V, 0.0);

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public List<ProviderParam> params() {
        return List.of(new ProviderParam(DEPTH, 1, 1e9, 256, "units of net demand that double the price (or halve it, for net supply)"));
    }

    static double factor(PricingContext ctx, double v) {
        double depth = ctx.param(DEPTH, 256);
        double raw = v >= 0 ? 1 + v / depth : depth / (depth - v);
        return Math.max(ctx.inputs().floor(), Math.min(ctx.inputs().ceiling(), raw));
    }

    private static double v(ProviderState state) {
        return state.get(V, 0.0);
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        double at = ctx.side() == PricingContext.Side.BUY ? v(state) + 1 : v(state);
        return UnitPrices.reference(ctx.basePrice().multiply(BigDecimal.valueOf(factor(ctx, at))));
    }

    @Override
    public ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return ProviderState.of(V, v(state) - 1);
    }

    @Override
    public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return ProviderState.of(V, v(state) + 1);
    }

    @Override
    public ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        if (steps <= 0 || v(state) == 0) {
            return state;
        }
        double faded = v(state) * Math.pow(1 - ctx.inputs().recovery(), steps);
        return ProviderState.of(V, Math.abs(faded) < 1e-6 ? 0.0 : faded);
    }

    @Override
    public ProviderState rest(PricingContext ctx) {
        return REST;
    }

    @Override
    public Optional<BigDecimal> lowestCharge(PricingContext ctx, ProviderState state) {
        return Optional.of(ctx.basePrice().multiply(BigDecimal.valueOf(ctx.inputs().floor()))
                .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(ctx.entry().markup()))));
    }

    @Override
    public Optional<Double> index(PricingContext ctx, ProviderState state) {
        return Optional.of(factor(ctx, v(state)));
    }
}
