package variableeconomy.market.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketBackup;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.network.MarketSync;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.RoundTrips;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;
import variableeconomy.market.service.PriceModel;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/** The pricing engine: parity with the old model, each built-in provider, assignment, checks, saved state and quotes. */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PricingProviderTests {
    private PricingProviderTests() {
    }

    private static PricingSpec spec(String provider, String params) {
        return new PricingSpec(Providers.parseId(provider).orElseThrow(), JsonParser.parseString(params).getAsJsonObject());
    }

    /** Iron, finite, priced by {@code spec}. */
    private static CatalogEntry iron(PricingSpec spec, Optional<Double> min, Optional<Double> max) {
        CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        return entry.withStock(new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE))
                .withPricingProvider(spec, min, max);
    }

    // ---- Parity --------------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void priceFactorPricesExactlyAsBefore(GameTestHelper helper) {
        List<CatalogEntry> entries = new ArrayList<>(MarketCatalog.INSTANCE.entries());
        List<CatalogEntry> defaults = new ArrayList<>(defaultPrices().entries().values());
        for (int i = 0; i < defaults.size(); i += 15) {
            entries.add(defaults.get(i));
        }
        for (CatalogEntry entry : entries) {
            if (!entry.dynamic()) {
                continue;
            }
            PriceModel.Inputs in = PriceModel.inputs(entry);
            for (double stored : List.of(in.floor(), 0.37, 1.0, 1.7, in.ceiling())) {
                double s = PriceModel.effectiveFactor(in, stored);
                PricingEngine.Priced priced = PricingEngine.simulated(entry, ProviderState.of("s", stored), OptionalLong.of(1_000_000));
                for (int qty : List.of(1, 2, 7, 64, 640)) {
                    PriceModel.Order sold = PriceModel.sell(in, s, qty);
                    PriceModel.Order bought = PriceModel.buy(in, s, qty);
                    PricingEngine.Order engineSold = PricingEngine.sell(priced, qty);
                    PricingEngine.Order engineBought = PricingEngine.buy(priced, qty);
                    String what = entry.itemId() + " at " + stored + " x" + qty;
                    helper.assertValueEqual(engineSold.total(), sold.total(), "sell " + what);
                    helper.assertValueEqual(engineBought.total(), bought.total(), "buy " + what);
                    helper.assertValueEqual(engineSold.after().get("s", 1.0), sold.factorAfter(), "factor after selling " + what);
                    helper.assertValueEqual(engineBought.after().get("s", 1.0), bought.factorAfter(), "factor after buying " + what);
                }
                helper.assertValueEqual(PricingEngine.lowestUnitCharge(priced), MarketService.lowestUnitBuyPrice(entry, in, s),
                        "lowest charge " + entry.itemId());
                helper.assertValueEqual(PricingEngine.index(priced), s, "the index is the factor");
                long[] sells = PricingEngine.totals(priced, false, 64);
                helper.assertValueEqual(sells[40], PriceModel.sell(in, s, 41).total(), "a quote table's line " + entry.itemId());
            }
        }
        helper.succeed();
    }

    // ---- The built-in providers ------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void fixedPricesNeverMove(GameTestHelper helper) {
        CatalogEntry fixed = iron(spec("fixed", "{}"), Optional.empty(), Optional.empty());
        PricingEngine.Priced priced = PricingEngine.simulated(fixed, ProviderState.EMPTY, OptionalLong.of(100));
        helper.assertValueEqual(PricingEngine.sell(priced, 100).total(), 3200L, "100 × 32");
        helper.assertValueEqual(PricingEngine.buy(priced, 10).total(), 480L, "10 × 48");
        CatalogEntry notDynamic = iron(spec("stock_based", "{}"), Optional.empty(), Optional.empty())
                .withPricing(0.0, false, Optional.empty(), CatalogEntry.Overrides.NONE);
        helper.assertTrue(PricingEngine.providerFor(notDynamic) == Providers.FIXED, "dynamic: false always prices as fixed");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void stockBasedFollowsTheStock(GameTestHelper helper) {
        CatalogEntry entry = iron(spec("stock_based", "{\"elasticity\": 1, \"reference_stock\": 100}"), Optional.empty(), Optional.empty());
        PricingEngine.Priced scarce = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(50));
        PricingEngine.Priced plenty = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(200));
        helper.assertValueEqual(PricingEngine.unitPays(scarce).compareTo(BigDecimal.valueOf(64)), 0, "half the stock pays double");
        helper.assertValueEqual(PricingEngine.unitPays(plenty).compareTo(BigDecimal.valueOf(16)), 0, "double the stock pays half");
        helper.assertValueEqual(PricingEngine.index(scarce), 2.0, "index");
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 100);
            f.deposit(10_000);
            f.give(new ItemStack(Items.IRON_INGOT, 20));
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 20, ANY_PRICE), Result.OK);
            int paid = f.balance() - 10_000;
            helper.assertTrue(paid < 20 * 32, "each unit sold lowers the price: " + paid);
            f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 20, ANY_PRICE), Result.OK);
            helper.assertTrue(f.balance() <= 10_000, "buying them back costs at least what they paid: " + f.balance());
            helper.assertValueEqual(f.market.price(key(Items.IRON_INGOT)), Optional.empty(), "nothing is stored: the stock is the state");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void supplyAndDemandRemembersRecentTrades(GameTestHelper helper) {
        CatalogEntry entry = iron(spec("supply_demand", "{\"depth\": 100}"), Optional.empty(), Optional.empty());
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 500);
            f.deposit(100_000);
            f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 50, ANY_PRICE), Result.OK);
            MarketStockData.StoredPrice stored = f.market.price(key(Items.IRON_INGOT)).orElseThrow();
            helper.assertValueEqual(stored.provider(), Providers.SUPPLY_DEMAND.id(), "its own state");
            helper.assertValueEqual(stored.state().get("v", 0), 50.0, "50 units of demand");
            helper.assertValueEqual(f.quote(Items.IRON_INGOT).factor(), 1.5, "the price is up by half");
            long spent = 100_000L - f.balance();
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 50, ANY_PRICE), Result.OK);
            helper.assertTrue(100_000L - f.balance() >= 0, "selling them back doesn't pay more than they cost: spent " + spent);
            helper.assertValueEqual(f.market.price(key(Items.IRON_INGOT)), Optional.empty(), "back at rest, nothing is stored");
            PricingContext ctx = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.empty()).context();
            helper.assertValueEqual(Providers.SUPPLY_DEMAND.recover(ctx, ProviderState.of("v", 40.0), 1).get("v", 0),
                    40.0 * (1 - ctx.recovery()), "demand fades by recovery each step");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void theNewProvidersCantProfitFromARoundTrip(GameTestHelper helper) {
        Random random = new Random(20261126);
        for (int i = 0; i < 40; i++) {
            String elasticity = String.valueOf(Math.round(random.nextDouble() * 500) / 100.0);
            String depth = String.valueOf(1 + random.nextInt(2000));
            double markup = Math.round(random.nextDouble() * 100) / 100.0;
            double fee = Math.round(random.nextDouble() * 30) / 100.0;
            for (PricingSpec spec : List.of(spec("stock_based", "{\"elasticity\": " + elasticity + ", \"reference_stock\": " + depth + "}"),
                    spec("supply_demand", "{\"depth\": " + depth + "}"))) {
                CatalogEntry entry = iron(spec, Optional.empty(), Optional.empty());
                entry = new CatalogEntry(entry.item(), entry.itemId(), 1 + random.nextInt(5000), markup, true, true, fee, true,
                        Optional.empty(), CatalogEntry.Overrides.NONE, entry.stock(), Optional.empty(), spec, Optional.empty(), Optional.empty());
                helper.assertValueEqual(RoundTrips.check(entry), Optional.empty(), spec + " markup " + markup + " fee " + fee);
            }
        }
        helper.succeed();
    }

    // ---- Checks ----------------------------------------------------------------------------------------------------

    /** A provider for tests that answers whatever {@code price} says. */
    private record TestProvider(ResourceLocation id, java.util.function.Supplier<UnitPrices> price, boolean moves) implements PricingProvider {
        @Override
        public ProviderInfo info() {
            return ProviderInfo.of(id, "Test", "a provider for tests", PricingApi.VERSION);
        }

        @Override
        public UnitPrices price(PricingContext ctx, ProviderState state) {
            return price.get();
        }

        @Override
        public ProviderState afterSale(PricingContext ctx, ProviderState state) {
            return moves ? state.with("n", state.get("n", 0) - 1) : state;
        }

        @Override
        public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
            return moves ? state.with("n", state.get("n", 0) + 1) : state;
        }
    }

    private static void withProvider(PricingProvider provider, Runnable body) {
        Providers.register(provider);
        try {
            body.run();
        } finally {
            Providers.unregister(provider.id());
        }
    }

    @GameTest(template = EMPTY)
    public static void aBrokenPriceRefusesTheTrade(GameTestHelper helper) {
        List<java.util.function.Supplier<UnitPrices>> broken = List.of(
                () -> UnitPrices.reference(Double.NaN),
                () -> UnitPrices.of(BigDecimal.valueOf(-1), BigDecimal.TEN),
                () -> {
                    throw new IllegalStateException("A broken pricing provider (GameTest)");
                });
        for (int i = 0; i < broken.size(); i++) {
            TestProvider provider = new TestProvider(rl("broken_" + i), broken.get(i), false);
            withProvider(provider, () -> withEntry(iron(new PricingSpec(provider.id(), new JsonObject()), Optional.empty(), Optional.empty()), () -> {
                MarketFixture f = new MarketFixture(helper);
                f.setStock(Items.IRON_INGOT, 10);
                f.deposit(10_000);
                f.give(new ItemStack(Items.IRON_INGOT, 3));
                f.assertRejectedUnchanged(Result.PRICING_FAILED, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
                f.assertRejectedUnchanged(Result.PRICING_FAILED, () -> MarketService.trySell(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
                helper.assertTrue(MarketService.quote(f.player.server, Items.IRON_INGOT).isEmpty(), "no quote either");
                helper.assertValueEqual(MarketSync.quoteTable(f.player, key(Items.IRON_INGOT)).sell().length, 0, "nor a quote table");
            }));
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void pricesStayWithinTheirLimits(GameTestHelper helper) {
        CatalogEntry limited = iron(spec("fixed", "{}"), Optional.of(40.0), Optional.of(45.0));
        PricingEngine.Priced priced = PricingEngine.simulated(limited, ProviderState.EMPTY, OptionalLong.of(10));
        helper.assertValueEqual(PricingEngine.sell(priced, 1).total(), 40L, "32 raised to min_price");
        helper.assertValueEqual(PricingEngine.buy(priced, 1).total(), 45L, "48 lowered to max_price");
        helper.assertValueEqual(PricingEngine.lowestUnitCharge(priced).orElseThrow().compareTo(BigDecimal.valueOf(45)), 0,
                "the provider's own bound (48) is held to max_price, as every charge is");
        TestProvider upsideDown = new TestProvider(rl("upside_down"), () -> UnitPrices.of(BigDecimal.TEN, BigDecimal.ONE), false);
        withProvider(upsideDown, () -> {
            PricingEngine.Priced p = PricingEngine.simulated(iron(new PricingSpec(upsideDown.id(), new JsonObject()), Optional.of(3.0),
                    Optional.empty()), ProviderState.EMPTY, OptionalLong.of(10));
            helper.assertValueEqual(PricingEngine.buy(p, 1).total(), 10L, "a charge below the payout is raised to it");
            helper.assertValueEqual(PricingEngine.lowestUnitCharge(p).orElseThrow().compareTo(BigDecimal.valueOf(3)), 0,
                    "with no bound of its own, lowestBuyCost is min_price");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theSimulatorCatchesAProfitableProvider(GameTestHelper helper) {
        // Prices fall as players sell, but a purchase is priced at the state before it rather than after: selling N
        // and buying them back is then cheaper than the sale paid.
        PricingProvider provider = new PricingProvider() {
            @Override
            public ProviderInfo info() {
                return ProviderInfo.of(rl("backwards"), "Backwards", "prices a purchase at the state before it", PricingApi.VERSION);
            }

            @Override
            public UnitPrices price(PricingContext ctx, ProviderState state) {
                double n = state.get("n", 0);
                return UnitPrices.of(BigDecimal.valueOf(Math.max(1, 100 + n)), BigDecimal.valueOf(Math.max(1, 100 + n)));
            }

            @Override
            public ProviderState afterSale(PricingContext ctx, ProviderState state) {
                return state.with("n", state.get("n", 0) - 1);
            }

            @Override
            public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
                return state.with("n", state.get("n", 0) + 1);
            }
        };
        withProvider(provider, () -> {
            CatalogEntry entry = iron(new PricingSpec(provider.id(), new JsonObject()), Optional.empty(), Optional.empty());
            helper.assertTrue(RoundTrips.check(entry).isPresent(), "flagged");
            helper.assertTrue(PricingEngine.arbitrageRisk(entry).isPresent(), "and so in the log and diagnose");
        });
        helper.succeed();
    }

    // ---- Assignment ------------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void pricingIsAssignedAtEveryLevel(GameTestHelper helper) {
        MarketCatalog.Loaded loaded = loadOne("""
                { "defaults": { "pricing": { "provider": "stock_based", "elasticity": 2 } },
                  "entries": [
                    { "item": "minecraft:stone", "base_price": 1 },
                    { "item": "minecraft:dirt", "base_price": 1, "pricing": "supply_demand" },
                    { "item": "minecraft:sand", "base_price": 1, "pricing": { "provider": "nowhere" } },
                    { "item": "minecraft:gravel", "base_price": 1, "pricing": { "provider": "stock_based", "depth": 5 } },
                    { "item": "minecraft:flint", "base_price": 1, "pricing": { "provider": "stock_based", "elasticity": 9 } },
                    { "item": "minecraft:clay_ball", "base_price": 1, "min_price": 5, "max_price": 2 } ] }""");
        helper.assertValueEqual(loaded.entries().get(Items.STONE).pricing(), spec("stock_based", "{\"elasticity\": 2}"), "from the defaults");
        helper.assertValueEqual(loaded.entries().get(Items.DIRT).pricing(), spec("supply_demand", "{}"),
                "a name alone; the object is replaced whole, so the elasticity is gone");
        for (var item : List.of(Items.SAND, Items.GRAVEL, Items.FLINT, Items.CLAY_BALL)) {
            helper.assertTrue(!loaded.entries().containsKey(item), key(item) + " is refused");
        }
        for (String expected : List.of("unknown provider \"nowhere\"", "has no setting \"depth\"", "elasticity must be a number from 0 to 5",
                "min_price (5.0) must be no more than max_price (2.0)")) {
            helper.assertTrue(loaded.problems().stream().anyMatch(p -> p.message().contains(expected)), "says " + expected);
        }
        helper.assertValueEqual(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().pricing().provider(), Providers.PRICE_FACTOR.id(),
                "price_factor by default");
        String iron = "minecraft:iron_ingot";
        try {
            helper.assertTrue(runCommand(helper, "market admin set " + iron + " pricing stock_based").get(0).startsWith("Set "), "set");
            helper.assertValueEqual(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().pricing().provider(), Providers.STOCK_BASED.id(),
                    "an item edit");
            List<String> info = runCommand(helper, "market admin info " + iron);
            helper.assertTrue(info.stream().anyMatch(line -> line.startsWith("  pricing = {\"provider\":\"stock_based\"} [item edit")),
                    "info names it: " + info);
            helper.assertTrue(runCommand(helper, "market price " + iron).get(0).contains("pricing stock_based"), "so does /market price");
        } finally {
            runCommand(helper, "market admin revert " + iron);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theServerConfigNamesTheDefaultProvider(GameTestHelper helper) {
        if (!MarketConfig.SPEC.isLoaded()) {
            helper.succeed();
            return;
        }
        String before = MarketConfig.PRICING_PROVIDER.get();
        try {
            MarketConfig.PRICING_PROVIDER.set("supply_demand");
            MarketModule.configChanged(helper.getLevel().getServer());
            helper.assertValueEqual(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().pricing().provider(), Providers.SUPPLY_DEMAND.id(),
                    "an item naming none follows the config");
            MarketConfig.PRICING_PROVIDER.set("nowhere");
            MarketModule.configChanged(helper.getLevel().getServer());
            helper.assertValueEqual(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().pricing().provider(), Providers.PRICE_FACTOR.id(),
                    "an unknown one falls back to price_factor");
        } finally {
            MarketConfig.PRICING_PROVIDER.set(before);
            MarketModule.configChanged(helper.getLevel().getServer());
        }
        helper.succeed();
    }

    // ---- Saved state and quotes -------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void oldFactorsBecomePriceFactorStates(GameTestHelper helper) {
        var registries = helper.getLevel().registryAccess();
        CompoundTag old = new CompoundTag();
        old.putInt("version", 4);
        CompoundTag factors = new CompoundTag();
        CompoundTag iron = new CompoundTag();
        iron.putDouble("s", 0.8);
        iron.putLong("t", 1234);
        factors.put("minecraft:iron_ingot", iron);
        old.put("factors", factors);
        MarketStockData read = MarketStockData.fromTag(old, registries);
        helper.assertValueEqual(read.price(key(Items.IRON_INGOT)),
                Optional.of(new MarketStockData.StoredPrice(Providers.PRICE_FACTOR.id(), ProviderState.of("s", 0.8), 1234)), "format 4");
        read.setPrice(key(Items.DIRT), new MarketStockData.StoredPrice(Providers.SUPPLY_DEMAND.id(), ProviderState.of("v", -3.5), 99));
        MarketStockData again = MarketStockData.fromTag(read.save(new CompoundTag(), registries), registries);
        helper.assertValueEqual(again.pricesView(), read.pricesView(), "format 5 reads back");

        JsonObject backup = JsonParser.parseString("""
                { "format": 2, "stock": {}, "factors": { "minecraft:iron_ingot": { "s": 0.8, "t": 5 } },
                  "edits": { "items": {}, "tags": [] } }""").getAsJsonObject();
        MarketBackup.Contents contents = MarketBackup.parse(backup).contents().orElseThrow();
        helper.assertValueEqual(contents.prices().get(key(Items.IRON_INGOT)),
                new MarketStockData.StoredPrice(Providers.PRICE_FACTOR.id(), ProviderState.of("s", 0.8), 5), "an older backup's factor");
        MarketBackup.Contents written = MarketBackup.parse(MarketBackup.toJson(again, contents.edits(), 0)).contents().orElseThrow();
        helper.assertValueEqual(written.prices(), again.pricesView(), "a new backup holds every provider's state");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void anotherProviderStartsAtRestAndTheOldStateWaits(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        long now = MarketStockData.now(f.player.server);
        f.market.setFactor(key(Items.IRON_INGOT), 0.6, now);
        withEntry(iron(spec("supply_demand", "{}"), Optional.empty(), Optional.empty()), () ->
                helper.assertValueEqual(f.quote(Items.IRON_INGOT).factor(), 1.0, "supply_demand starts at rest"));
        helper.assertTrue(Math.abs(f.factor(Items.IRON_INGOT) - 0.6) < 1e-9, "price_factor's state was kept");
        f.market.resetFactor(key(Items.IRON_INGOT));
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void quotesAreWhatTheTradeCharges(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.setStock(Items.IRON_INGOT, 1_000);
        f.deposit(1_000_000);
        f.give(new ItemStack(Items.IRON_INGOT, 64));
        f.market.setFactor(key(Items.IRON_INGOT), 1.4, MarketStockData.now(f.player.server));
        MarketPayloads.QuoteTable table = MarketSync.quoteTable(f.player, key(Items.IRON_INGOT));
        helper.assertValueEqual(table.sell().length, Math.min(MarketConfig.maxQuantityPerRequest(), MarketPayloads.MAX_QUOTED_QUANTITY),
                "every quantity a trade can have");
        MarketService.TradeResult sold = MarketService.trySell(f.player, Items.IRON_INGOT, 10, MarketService.Expected.orBetter(table.sellTotal(10).getAsLong()));
        f.assertResult(sold, Result.OK);
        helper.assertValueEqual(sold.total(), table.sellTotal(10).getAsLong(), "the sale paid what was quoted");
        MarketPayloads.QuoteTable after = MarketSync.quoteTable(f.player, key(Items.IRON_INGOT));
        MarketService.TradeResult bought = MarketService.tryBuy(f.player, Items.IRON_INGOT, 25, MarketService.Expected.orBetter(after.buyTotal(25).getAsLong()));
        f.assertResult(bought, Result.OK);
        helper.assertValueEqual(bought.total(), after.buyTotal(25).getAsLong(), "the purchase cost what was quoted");
        f.market.resetFactor(key(Items.IRON_INGOT));
        helper.succeed();
    }
}
