package variableeconomy.market.pricing.providers;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.pricing.EngineContext;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.expr.Formula;
import variableeconomy.market.pricing.expr.FormulaException;
import variableeconomy.market.service.PriceModel;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prices from an admin's formulas: either {@code formula}, a price before fees (the market applies {@code sell_fee} and
 * {@code markup}), or both {@code buy_formula} (what a player pays per unit to buy) and {@code sell_formula} (what a
 * player gets per unit for selling). The state is a price factor that moves exactly as {@code price_factor}'s does,
 * readable as {@code price_factor}.
 * <p>
 * A sale is priced at the market as it is before the unit, and a purchase as it is after it (the factor raised, one
 * unit less in stock, one more bought), so a formula that only reads those walks the same values both ways round.
 * Formulas can't be proven safe, so the market simulates round trips on them and warns.
 */
public final class ExpressionProvider implements PricingProvider {
    public static final String FORMULA = "formula";
    public static final String BUY_FORMULA = "buy_formula";
    public static final String SELL_FORMULA = "sell_formula";
    public static final String WINDOW = "window";
    private static final double DEFAULT_WINDOW = 60;
    private static final ProviderState REST = ProviderState.of(PriceFactorProvider.S, 1.0);
    private static final ProviderInfo INFO = new ProviderInfo(Providers.id("expression"), "Formula",
            "prices from the admin's formulas", PricingApi.VERSION, List.of(
            ProviderParam.text(FORMULA, "a price before fees; or give buy_formula and sell_formula"),
            ProviderParam.text(BUY_FORMULA, "what a player pays per unit to buy"),
            ProviderParam.text(SELL_FORMULA, "what a player gets per unit for selling"),
            ProviderParam.number(WINDOW, 1, MarketActivity.KEPT_MINUTES, DEFAULT_WINDOW,
                    "the minutes recent_bought, recent_sold and net_volume count")),
            true, true);

    private static final int CACHE_LIMIT = 1024;
    private static final Map<String, Formula> CACHE = new ConcurrentHashMap<>();

    @Override
    public ProviderInfo info() {
        return INFO;
    }

    /** A formula, parsed once and cached. Throws {@link FormulaException}. */
    public static Formula compile(String text) {
        Formula cached = CACHE.get(text);
        if (cached != null) {
            return cached;
        }
        Formula parsed = Formula.parse(text);
        if (CACHE.size() >= CACHE_LIMIT) {
            CACHE.clear();
        }
        CACHE.put(text, parsed);
        return parsed;
    }

    @Override
    public List<String> validate(JsonObject settings) {
        boolean one = settings.has(FORMULA);
        boolean buy = settings.has(BUY_FORMULA);
        boolean sell = settings.has(SELL_FORMULA);
        List<String> problems = new ArrayList<>();
        if (one && (buy || sell)) {
            problems.add("give either formula, or buy_formula and sell_formula, not both");
        } else if (!one && !(buy && sell)) {
            problems.add(buy || sell ? "buy_formula and sell_formula go together: give both" : "a formula is missing: give formula, or buy_formula and sell_formula");
        }
        for (String key : List.of(FORMULA, BUY_FORMULA, SELL_FORMULA)) {
            JsonElement text = settings.get(key);
            if (text != null) {
                try {
                    compile(text.getAsString());
                } catch (FormulaException e) {
                    problems.add(key + ": " + e.getMessage());
                }
            }
        }
        return problems;
    }

    private static double s(ProviderState state) {
        return state.get(PriceFactorProvider.S, 1.0);
    }

    @Override
    public UnitPrices price(PricingContext ctx, ProviderState state) {
        EngineContext engine = EngineContext.of(ctx);
        boolean buy = ctx.side() == PricingContext.Side.BUY;
        // A purchase is priced as the market will be after it; a sale or a display price as it is.
        double factor = buy ? PriceModel.afterPurchase(engine.inputs(), s(state)) : s(state);
        Env env = new Env(ctx, factor, buy);
        if (ctx.text(FORMULA).isPresent()) {
            return UnitPrices.reference(evaluate(ctx.text(FORMULA).get(), env));
        }
        String buyText = ctx.text(BUY_FORMULA).orElseThrow(() -> new PricingException("no formula is set"));
        String sellText = ctx.text(SELL_FORMULA).orElseThrow(() -> new PricingException("no formula is set"));
        return UnitPrices.of(evaluate(sellText, env.side(false)), evaluate(buyText, env.side(true)));
    }

    private static BigDecimal evaluate(String text, Env env) {
        Formula formula;
        try {
            formula = compile(text);
        } catch (FormulaException e) {
            throw new PricingException("the formula \"" + text + "\" doesn't parse: " + e.getMessage());
        }
        double value = formula.evaluate(env);
        if (!Double.isFinite(value)) {
            throw new PricingException("the formula \"" + text + "\" gave " + value);
        }
        return BigDecimal.valueOf(value);
    }

    /** Evaluates any formula against an item as it is now, for {@code /market admin pricing test}. */
    public static double test(Formula formula, PricingContext ctx, ProviderState state) {
        return formula.evaluate(new Env(ctx, s(state), false));
    }

    @Override
    public ProviderState afterSale(PricingContext ctx, ProviderState state) {
        return ProviderState.of(PriceFactorProvider.S, PriceModel.afterSale(EngineContext.of(ctx).inputs(), s(state)));
    }

    @Override
    public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
        return ProviderState.of(PriceFactorProvider.S, PriceModel.afterPurchase(EngineContext.of(ctx).inputs(), s(state)));
    }

    @Override
    public ProviderState recover(PricingContext ctx, ProviderState state, long steps) {
        return ProviderState.of(PriceFactorProvider.S, PriceModel.recoveredSteps(s(state), steps, ctx.recovery()));
    }

    @Override
    public ProviderState rest(PricingContext ctx) {
        return REST;
    }

    /**
     * The variables, as a sale (or display) sees them, or as a purchase does: one unit less in stock and one more
     * bought.
     */
    private record Env(PricingContext ctx, double factor, boolean buy) implements Formula.Env {
        Env side(boolean asBuy) {
            return new Env(ctx, factor, asBuy);
        }

        private double stock() {
            if (ctx.stock().isEmpty()) {
                return ctx.targetStock().isPresent() ? ctx.targetStock().getAsLong()
                        : ctx.maxStock().isPresent() ? ctx.maxStock().getAsLong() : 64;
            }
            return Math.max(0, ctx.stock().getAsLong() - (buy ? 1 : 0));
        }

        private double window() {
            return ctx.number(WINDOW, DEFAULT_WINDOW);
        }

        @Override
        public double bought(double minutes) {
            double clamped = Double.isNaN(minutes) ? 0 : Math.max(0, Math.min(MarketActivity.KEPT_MINUTES, minutes));
            return ctx.history().bought((long) (clamped * MarketActivity.MINUTE)) + (buy ? 1 : 0);
        }

        @Override
        public double sold(double minutes) {
            double clamped = Double.isNaN(minutes) ? 0 : Math.max(0, Math.min(MarketActivity.KEPT_MINUTES, minutes));
            return ctx.history().sold((long) (clamped * MarketActivity.MINUTE));
        }

        private static double or0(OptionalDouble value) {
            return value.orElse(0);
        }

        @Override
        public double variable(String name) {
            return switch (name) {
                case "base_price" -> ctx.basePrice().doubleValue();
                case "price_factor" -> factor;
                case "markup" -> ctx.markup();
                case "sell_fee" -> ctx.sellFee();
                case "floor" -> ctx.floor();
                case "ceiling" -> ctx.ceiling();
                case "min_price" -> or0(ctx.minPrice());
                case "max_price" -> or0(ctx.maxPrice());
                case "stock" -> stock();
                case "start_stock" -> ctx.startStock();
                case "min_stock" -> ctx.minStock();
                case "max_stock" -> ctx.maxStock().isPresent() ? ctx.maxStock().getAsLong() : 0;
                case "target_stock" -> ctx.targetStock().isPresent() ? ctx.targetStock().getAsLong() : 0;
                case "stock_ratio" -> ctx.stock().isEmpty() ? 1
                        : ctx.maxStock().isPresent() && ctx.maxStock().getAsLong() > 0 ? stock() / ctx.maxStock().getAsLong()
                        : ctx.targetStock().isPresent() && ctx.targetStock().getAsLong() > 0 ? stock() / ctx.targetStock().getAsLong()
                        : 1;
                case "unlimited" -> ctx.stock().isEmpty() ? 1 : 0;
                case "recent_bought" -> bought(window());
                case "recent_sold" -> sold(window());
                case "net_volume" -> bought(window()) - sold(window());
                case "last_buy_price" -> ctx.history().lastBuyPrice().orElse(ctx.basePrice()).doubleValue();
                case "last_sell_price" -> ctx.history().lastSellPrice().orElse(ctx.basePrice()).doubleValue();
                case "ticks_since_trade" -> ctx.ticksSinceUpdate();
                case "is_buy" -> buy ? 1 : 0;
                default -> throw new PricingException("unknown variable " + name);
            };
        }
    }
}
