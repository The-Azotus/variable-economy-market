package variableeconomy.market.pricing;

import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.MarketModule;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.Fields;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.stock.StockLedger;
import variableeconomy.market.service.PriceModel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * What the server prices with. Every trade, quote, total, diagnosis and command goes through here, never to a
 * provider directly.
 * <p>
 * It picks an item's provider ({@code dynamic: false} always prices with {@code fixed}; a provider that isn't
 * installed falls back to the server's default), restores the item's stored state with recovery up to now, and walks
 * an order one unit at a time: the provider prices the unit, the engine checks the price, and the provider moves its
 * state. Each unit sees the stock and recent activity as the earlier units of the order left them. The exact unit
 * prices are summed and the order rounded once, down for a payout and up for a charge, so splitting an order never
 * earns more or costs less.
 * <p>
 * Every unit price is checked: one that isn't a number or is negative, or a provider that throws, refuses the trade
 * ({@link PricingException}); then it's held within the item's {@code min_price} and {@code max_price}, and the
 * charge is raised to the payout if it was below it, so the market never sells a unit for less than it would pay.
 */
public final class PricingEngine {
    /** The check that raises a charge below the payout to it, as {@link #explain} names it. */
    public static final String CHARGE_RAISED = "charge raised to the payout";
    /** Failures are logged at most this often per item, in milliseconds. */
    private static final long LOG_EVERY_MS = 60_000;
    private static final Map<ResourceLocation, Long> lastLogged = new HashMap<>();

    private PricingEngine() {
    }

    /**
     * An item's pricing right now.
     *
     * @param stored the stored state with recovery applied: what is saved when nothing changes
     * @param state  the state to trade from ({@link PricingProvider#start})
     */
    public record Priced(CatalogEntry entry, PricingProvider provider, EngineContext context, ProviderState stored,
                         ProviderState state, long now) {
    }

    /**
     * An order's rounded total and where it leaves the state. {@code overflow} means the total exceeds a long.
     *
     * @param firstUnit what the first unit paid or cost, rounded the same way
     */
    public record Order(long total, long firstUnit, ProviderState after, boolean overflow) {
    }

    /** An item's supply-and-demand settings with the server config's defaults filled in. */
    public static PriceModel.Inputs inputs(CatalogEntry entry) {
        return PriceModel.inputs(entry);
    }

    /**
     * The provider that prices an entry: {@code fixed} for {@code dynamic: false}, else the one its {@code pricing}
     * names, or the server's default provider when that one isn't installed ({@link #missingProvider}).
     */
    public static PricingProvider providerFor(CatalogEntry entry) {
        if (!entry.dynamic()) {
            return Providers.FIXED;
        }
        return Providers.get(entry.pricing().provider()).orElseGet(PricingEngine::fallbackProvider);
    }

    /** The provider an item falls back to when the one it names isn't installed: the server config's, else price_factor. */
    public static PricingProvider fallbackProvider() {
        return Providers.get(CatalogEntry.defaultPricing().provider()).orElse(Providers.PRICE_FACTOR);
    }

    /** The provider an entry names when no installed mod registers it; empty when it's there. */
    public static Optional<ResourceLocation> missingProvider(CatalogEntry entry) {
        ResourceLocation named = entry.pricing().provider();
        return entry.dynamic() && Providers.get(named).isEmpty() ? Optional.of(named) : Optional.empty();
    }

    private static EngineContext context(CatalogEntry entry, PricingProvider provider, OptionalLong stock, long now,
                                         long lastUpdate, Activity activity) {
        JsonObject settings = provider.id().equals(entry.pricing().provider()) ? entry.pricing().rawParams() : new JsonObject();
        return new EngineContext(entry, inputs(entry), stock, PricingContext.Side.NONE, now, lastUpdate, activity, settings);
    }

    private static OptionalLong stockOf(MarketStockData market, CatalogEntry entry) {
        return entry.unlimitedStock() ? OptionalLong.empty() : OptionalLong.of(market.getStock(entry.itemId()));
    }

    private static Activity activityOf(MarketStockData market, MarketActivity activity, CatalogEntry entry, long now) {
        MarketStockData.History history = market.historyView().get(entry.itemId());
        return new Activity(activity == null ? null : activity.item(entry.itemId()).orElse(null),
                history == null ? new MarketStockData.History(new long[0], new float[0]) : history, now, 0, 0);
    }

    /** The item's pricing now, from its stored state. Throws {@link PricingException} if its provider fails. */
    public static Priced at(MarketStockData market, MarketActivity activity, CatalogEntry entry, long now) {
        PricingProvider provider = providerFor(entry);
        Optional<MarketStockData.StoredPrice> saved = market.price(entry.itemId(), provider.id());
        EngineContext ctx = context(entry, provider, stockOf(market, entry), now,
                saved.map(MarketStockData.StoredPrice::tick).orElse(-1L), activityOf(market, activity, entry, now));
        return guard(entry, () -> {
            ProviderState stored = saved
                    .map(price -> provider.recover(ctx, price.state(),
                            PriceModel.steps(price.tick(), now, MarketSettings.intervalTicks())))
                    .orElseGet(() -> provider.rest(ctx));
            return new Priced(entry, provider, ctx, stored, provider.start(ctx, stored), now);
        });
    }

    /** The item's pricing at rest, as if nobody had traded it lately. */
    public static Priced atRest(MarketStockData market, MarketActivity activity, CatalogEntry entry, long now) {
        PricingProvider provider = providerFor(entry);
        EngineContext ctx = context(entry, provider, stockOf(market, entry), now, -1, activityOf(market, activity, entry, now));
        return guard(entry, () -> {
            ProviderState rest = provider.rest(ctx);
            return new Priced(entry, provider, ctx, rest, provider.start(ctx, rest), now);
        });
    }

    /** The checked prices of the next unit traded {@code side}. */
    public static UnitPrices unit(Priced priced, PricingContext.Side side) {
        return checked(priced.provider(), priced.context().withSide(side), priced.state());
    }

    /** What the market pays for the next unit, exact. */
    public static BigDecimal unitPays(Priced priced) {
        return unit(priced, PricingContext.Side.SELL).pays();
    }

    /** What the market charges for the next unit, exact. */
    public static BigDecimal unitCharges(Priced priced) {
        return unit(priced, PricingContext.Side.BUY).charges();
    }

    /** Pricing for a simulation or a check: the given state and stock, no saved data and no recent activity. */
    public static Priced simulated(CatalogEntry entry, ProviderState state, OptionalLong stock) {
        return simulated(entry, state, stock, 0, 0);
    }

    /** As {@link #simulated(CatalogEntry, ProviderState, OptionalLong)}, with {@code bought} and {@code sold} units of recent trading. */
    public static Priced simulated(CatalogEntry entry, ProviderState state, OptionalLong stock, long bought, long sold) {
        PricingProvider provider = providerFor(entry);
        Activity none = Activity.none(0);
        Activity activity = new Activity(none.saved(), none.history(), 0, bought, sold);
        EngineContext ctx = context(entry, provider, stock, 0, -1, activity);
        return guard(entry, () -> new Priced(entry, provider, ctx, state, provider.start(ctx, state), 0));
    }

    /** A sale of {@code qty} units to the market. */
    public static Order sell(Priced priced, int qty) {
        return walk(priced, false, qty, null);
    }

    /** A purchase of {@code qty} units from the market. */
    public static Order buy(Priced priced, int qty) {
        return walk(priced, true, qty, null);
    }

    /** What selling (or buying) 1, 2, … {@code n} units now would total: element {@code i} is the total for {@code i + 1}. */
    public static long[] totals(Priced priced, boolean buy, int n) {
        long[] totals = new long[Math.max(0, n)];
        if (n > 0) {
            walk(priced, buy, n, totals);
        }
        return totals;
    }

    /**
     * The least one unit could ever cost to buy: the provider's bound, held between the item's {@code min_price} and
     * {@code max_price} as every charge is.
     */
    public static Optional<BigDecimal> lowestUnitCharge(Priced priced) {
        if (!priced.entry().canBuy()) {
            return Optional.empty();
        }
        BigDecimal floor = priced.entry().minPrice().map(BigDecimal::valueOf).orElse(BigDecimal.ZERO);
        BigDecimal lowest = providerBound(priced).map(b -> b.max(floor)).orElse(floor);
        if (priced.entry().maxPrice().isPresent()) {
            lowest = lowest.min(BigDecimal.valueOf(priced.entry().maxPrice().get()));
        }
        return Optional.of(lowest);
    }

    /** The provider's own lower bound on a unit's charge, before {@code min_price}; empty if it can't say. */
    public static Optional<BigDecimal> providerBound(Priced priced) {
        return guard(priced.entry(), () -> priced.provider().lowestCharge(priced.context(), priced.state()));
    }

    /** How the item's price stands against normal, 1.0 being normal. */
    public static double index(Priced priced) {
        Optional<Double> own = guard(priced.entry(), () -> priced.provider().index(priced.context(), priced.state()));
        if (own.isPresent()) {
            return own.get();
        }
        BigDecimal now = unitPays(priced);
        ProviderState rest = guard(priced.entry(), () -> priced.provider().rest(priced.context()));
        ProviderState start = guard(priced.entry(), () -> priced.provider().start(priced.context(), rest));
        BigDecimal normal = checked(priced.provider(), priced.context().withSide(PricingContext.Side.SELL), start).pays();
        return normal.signum() == 0 ? 1.0 : now.doubleValue() / normal.doubleValue();
    }

    /**
     * Saves the state an order left behind. An unchanged state isn't rewritten, so its recovery isn't reset; a state
     * back at rest is stored as nothing. Another provider's state of the item is kept aside, in case it's switched back.
     */
    public static boolean commit(MarketStockData market, Priced priced, Order order) {
        if (order.after().equals(priced.state())) {
            return false;
        }
        // Runs after the trade's money and items have moved, so nothing here may fail: a provider that can't say what
        // rest is gets its state stored as it is.
        ProviderState rest;
        try {
            rest = guard(priced.entry(), () -> priced.provider().rest(priced.context()));
        } catch (PricingException e) {
            rest = null;
        }
        if (order.after().equals(rest)) {
            market.clearPrice(priced.entry().itemId(), priced.provider().id());
        } else {
            market.setPrice(priced.entry().itemId(), new MarketStockData.StoredPrice(priced.provider().id(), order.after(), priced.now()));
        }
        return true;
    }

    /**
     * Walks an order unit by unit. With {@code totals}, fills in the running total after each unit. Each unit sees the
     * stock and activity as the earlier units left them. Once the state stops moving (and the provider reads neither
     * the stock nor the activity), the remaining units all trade at the same price.
     */
    private static Order walk(Priced priced, boolean buy, int qty, long[] totals) {
        PricingProvider provider = priced.provider();
        EngineContext ctx = priced.context().withSide(buy ? PricingContext.Side.BUY : PricingContext.Side.SELL);
        boolean moves = provider.info().readsStock() || provider.info().readsActivity();
        RoundingMode rounding = buy ? RoundingMode.CEILING : RoundingMode.FLOOR;
        ProviderState state = priced.state();
        OptionalLong stock = ctx.stock();
        Activity activity = ctx.activity();
        BigDecimal sum = BigDecimal.ZERO;
        BigDecimal first = null;
        BigDecimal steady = null;
        for (int i = 0; i < qty; i++) {
            BigDecimal unit;
            if (steady != null) {
                unit = steady;
            } else {
                EngineContext at = ctx.withStock(stock).withActivity(activity);
                ProviderState current = state;
                UnitPrices prices = checked(provider, at, current);
                unit = buy ? prices.charges() : prices.pays();
                ProviderState next = guard(priced.entry(), () -> buy ? provider.afterPurchase(at, current) : provider.afterSale(at, current));
                if (next == null) {
                    throw failed(priced.entry(), "the provider gave no state");
                }
                if (next.equals(state) && !moves) {
                    steady = unit;
                    if (totals == null) {
                        // Nothing moves any more: the rest of the order trades at this price.
                        if (first == null) {
                            first = unit;
                        }
                        sum = sum.add(unit.multiply(BigDecimal.valueOf(qty - i)));
                        return order(sum, first, rounding, state);
                    }
                }
                state = next;
                if (stock.isPresent()) {
                    // As the stock really moves: a sale past max_stock with overflow destroy leaves it at the maximum.
                    long now = stock.getAsLong();
                    stock = OptionalLong.of(buy ? Math.max(0, now - 1) : StockLedger.afterOneSale(priced.entry(), now));
                }
                activity = activity.plusOne(buy);
            }
            if (first == null) {
                first = unit;
            }
            sum = sum.add(unit);
            if (totals != null) {
                totals[i] = rounded(sum, rounding);
            }
        }
        return order(sum, first == null ? BigDecimal.ZERO : first, rounding, state);
    }

    private static Order order(BigDecimal sum, BigDecimal first, RoundingMode rounding, ProviderState after) {
        BigDecimal total = sum.setScale(0, rounding);
        boolean overflow = total.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0;
        return new Order(overflow ? Long.MAX_VALUE : total.longValueExact(), rounded(first, rounding), after, overflow);
    }

    private static long rounded(BigDecimal value, RoundingMode rounding) {
        BigDecimal whole = value.setScale(0, rounding);
        return whole.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0 ? Long.MAX_VALUE : whole.longValueExact();
    }

    /**
     * What happens when the engine prices one unit, for {@code /market admin pricing}.
     *
     * @param raw     the provider's own answer
     * @param pays    what the market would pay, fees applied, before limits
     * @param charges what it would charge, fees applied, before limits
     * @param applied the checks that changed a price, in order
     * @param checked the final prices
     */
    public record Explained(UnitPrices raw, BigDecimal pays, BigDecimal charges, List<String> applied, UnitPrices checked) {
    }

    /** The next unit's pricing, step by step. Throws {@link PricingException} if the provider fails. */
    public static Explained explain(Priced priced) {
        CatalogEntry entry = priced.entry();
        EngineContext ctx = priced.context();
        UnitPrices raw = guard(entry, () -> priced.provider().price(ctx, priced.state()));
        UnitPrices checked = checked(priced.provider(), ctx, priced.state());
        BigDecimal pays = raw.isReference() ? raw.reference().multiply(BigDecimal.ONE.subtract(BigDecimal.valueOf(entry.sellFee()))) : raw.pays();
        BigDecimal charges = raw.isReference() ? raw.reference().multiply(BigDecimal.ONE.add(BigDecimal.valueOf(entry.markup()))) : raw.charges();
        List<String> applied = new ArrayList<>();
        BigDecimal p = pays;
        BigDecimal c = charges;
        if (entry.minPrice().isPresent()) {
            BigDecimal min = BigDecimal.valueOf(entry.minPrice().get());
            if (p.compareTo(min) < 0 || c.compareTo(min) < 0) {
                applied.add("raised to min_price " + Fields.plain(entry.minPrice().get()));
            }
            p = p.max(min);
            c = c.max(min);
        }
        if (entry.maxPrice().isPresent()) {
            BigDecimal max = BigDecimal.valueOf(entry.maxPrice().get());
            if (p.compareTo(max) > 0 || c.compareTo(max) > 0) {
                applied.add("lowered to max_price " + Fields.plain(entry.maxPrice().get()));
            }
            p = p.min(max);
            c = c.min(max);
        }
        if (c.compareTo(p) < 0) {
            applied.add(CHARGE_RAISED);
        }
        return new Explained(raw, pays, charges, List.copyOf(applied), checked);
    }

    /** A provider's prices for one unit, checked, fees applied to a reference price, limits applied. */
    static UnitPrices checked(PricingProvider provider, EngineContext ctx, ProviderState state) {
        CatalogEntry entry = ctx.entry();
        UnitPrices raw = guard(entry, () -> provider.price(ctx, state));
        if (raw == null) {
            throw failed(entry, "the provider gave no price");
        }
        BigDecimal pays;
        BigDecimal charges;
        if (raw.isReference()) {
            pays = raw.reference().multiply(BigDecimal.ONE.subtract(BigDecimal.valueOf(entry.sellFee())));
            charges = raw.reference().multiply(BigDecimal.ONE.add(BigDecimal.valueOf(entry.markup())));
        } else {
            pays = raw.pays();
            charges = raw.charges();
        }
        if (pays.signum() < 0 || charges.signum() < 0) {
            throw failed(entry, "the provider gave a negative price (" + pays + " / " + charges + ")");
        }
        if (entry.minPrice().isPresent()) {
            BigDecimal min = BigDecimal.valueOf(entry.minPrice().get());
            pays = pays.max(min);
            charges = charges.max(min);
        }
        if (entry.maxPrice().isPresent()) {
            BigDecimal max = BigDecimal.valueOf(entry.maxPrice().get());
            pays = pays.min(max);
            charges = charges.min(max);
        }
        // The market never sells a unit for less than it would pay for it.
        return UnitPrices.of(pays, charges.max(pays));
    }

    /** Runs a provider call, turning anything it throws into a {@link PricingException} that names the item. */
    private static <T> T guard(CatalogEntry entry, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (PricingException e) {
            throw failed(entry, e.getMessage());
        } catch (RuntimeException | StackOverflowError e) {
            PricingException failure = failed(entry, "the provider failed: " + e);
            failure.initCause(e);
            throw failure;
        }
    }

    private static PricingException failed(CatalogEntry entry, String why) {
        String message = "Pricing " + entry.itemId() + " with " + Providers.shortName(providerFor(entry).id()) + " failed: " + why;
        long now = System.currentTimeMillis();
        synchronized (lastLogged) {
            Long last = lastLogged.get(entry.itemId());
            if (last == null || now - last >= LOG_EVERY_MS) {
                lastLogged.put(entry.itemId(), now);
                MarketModule.LOGGER.error("{}; the trade was refused", message);
            }
        }
        return new PricingException(message);
    }

    /** Why a round trip on this item could make a profit, or empty: the exact check for {@code price_factor}. */
    public static Optional<String> arbitrageRisk(CatalogEntry entry) {
        PricingProvider provider = providerFor(entry);
        if (provider == Providers.PRICE_FACTOR) {
            return PriceModel.arbitrageRisk(inputs(entry));
        }
        if (Providers.isProven(provider)) {
            return Optional.empty(); // The others can't profit by design; see their javadoc.
        }
        return RoundTrips.check(entry);
    }
}
