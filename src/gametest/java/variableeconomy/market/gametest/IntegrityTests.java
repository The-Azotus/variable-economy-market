package variableeconomy.market.gametest;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.NonNullList;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.MarketApi;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.RegisterPricingProvidersEvent;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.CatalogOverlay;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.gametest.examples.RecentDemandProvider;
import variableeconomy.market.gametest.examples.StockBandsProvider;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.expr.Formula;
import variableeconomy.market.pricing.expr.FormulaException;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;
import variableeconomy.market.service.MarketService.TradeResult;
import variableeconomy.market.service.ShipmentService;
import variableeconomy.market.service.admin.MarketAdmin;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockLedger;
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

/**
 * The market as a whole: every stock policy with every pricing provider (the built-in ones, a formula and the two
 * example providers), random trading that must always add up, formulas that can't crash, a provider that runs away,
 * one field through every configuration layer, and the edges of overflow and inventory space.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class IntegrityTests {
    private IntegrityTests() {
    }

    private static PricingSpec spec(ResourceLocation provider, String settings) {
        return new PricingSpec(provider, JsonParser.parseString(settings).getAsJsonObject());
    }

    private static PricingSpec spec(String provider, String settings) {
        return spec(Providers.parseId(provider).orElseThrow(), settings);
    }

    /** Every provider to try, with settings that make it move. */
    private static List<PricingSpec> everyProvider() {
        return List.of(spec("fixed", "{}"), spec("price_factor", "{}"),
                spec("stock_based", "{\"elasticity\": 0.8, \"reference_stock\": 100}"), spec("supply_demand", "{\"depth\": 64}"),
                spec("expression", "{\"formula\": \"base_price * price_factor * clamp(100 / max(stock, 1), 0.5, 2)\"}"),
                spec(StockBandsProvider.ID, "{\"low\": 80, \"high\": 130}"), spec(RecentDemandProvider.ID, "{\"depth\": 50}"));
    }

    private static CatalogEntry iron(PricingSpec spec, StockRules stock) {
        CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        return entry.withStock(stock).withPricingProvider(spec, Optional.empty(), Optional.empty());
    }

    private static StockRules rules(StockPolicy policy, OptionalLong max, Overflow overflow) {
        return new StockRules(policy, 0, 0, max, OptionalLong.empty(), 0, overflow);
    }

    /** Runs {@code body} with the two example providers registered, as another mod would register them. */
    private static void withExamples(Runnable body) {
        RegisterPricingProvidersEvent event = new RegisterPricingProvidersEvent(Providers::accept);
        List<ResourceLocation> registered = new ArrayList<>();
        for (PricingProvider provider : List.<PricingProvider>of(new RecentDemandProvider(), new StockBandsProvider())) {
            if (event.register(provider)) {
                registered.add(provider.info().id());
            }
        }
        try {
            body.run();
        } finally {
            registered.forEach(Providers::unregister);
        }
    }

    // ---- Every policy with every provider ------------------------------------------------------------------------

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void everyStockPolicyTradesWithEveryProvider(GameTestHelper helper) {
        withExamples(() -> {
            for (StockPolicy policy : StockPolicy.values()) {
                for (PricingSpec spec : everyProvider()) {
                    String what = policy + " / " + spec.provider();
                    withEntry(iron(spec, rules(policy, OptionalLong.empty(), Overflow.REFUSE)), () -> {
                        MarketFixture f = new MarketFixture(helper);
                        f.setStock(Items.IRON_INGOT, 100);
                        f.deposit(1_000_000);
                        f.give(new ItemStack(Items.IRON_INGOT, 64));
                        int balance = f.balance();

                        // Sell 40, then buy them back: never a profit.
                        TradeResult sold = MarketService.trySell(f.player, Items.IRON_INGOT, 40, ANY_PRICE);
                        helper.assertValueEqual(sold.result(), Result.OK, "sell " + what);
                        long stockAfterSale = f.stock(Items.IRON_INGOT);
                        helper.assertValueEqual(stockAfterSale, policy == StockPolicy.UNLIMITED ? 100L : 140L, "stock after selling " + what);
                        TradeResult boughtBack = MarketService.tryBuy(f.player, Items.IRON_INGOT, 40, ANY_PRICE);
                        helper.assertValueEqual(boughtBack.result(), Result.OK, "buy back " + what);
                        helper.assertTrue(sold.total() <= boughtBack.total(),
                                "selling and buying back can't profit, " + what + ": " + sold.total() + " / " + boughtBack.total());

                        // Buy 40, then sell them back: never a profit.
                        TradeResult bought = MarketService.tryBuy(f.player, Items.IRON_INGOT, 40, ANY_PRICE);
                        helper.assertValueEqual(bought.result(), Result.OK, "buy " + what);
                        TradeResult resold = MarketService.trySell(f.player, Items.IRON_INGOT, 40, ANY_PRICE);
                        helper.assertValueEqual(resold.result(), Result.OK, "resell " + what);
                        helper.assertTrue(resold.total() <= bought.total(),
                                "buying and selling back can't profit, " + what + ": " + bought.total() + " / " + resold.total());

                        helper.assertValueEqual((long) f.balance(), balance + sold.total() - boughtBack.total() - bought.total() + resold.total(),
                                "the account adds up, " + what);
                        helper.assertValueEqual(f.count(Items.IRON_INGOT), 64L, "the player has their iron back, " + what);
                        helper.assertValueEqual(f.stock(Items.IRON_INGOT), 100L, "the stock is back, " + what);
                    });
                }
            }
        });
        helper.succeed();
    }

    // ---- Random trading always adds up ---------------------------------------------------------------------------

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void randomTradingAlwaysAddsUp(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        CommandSourceStack console = server.createCommandSourceStack();
        Random random = new Random(7);
        List<StockRules> stockRules = List.of(rules(StockPolicy.FINITE, OptionalLong.empty(), Overflow.REFUSE),
                rules(StockPolicy.FINITE, OptionalLong.of(150), Overflow.DESTROY),
                rules(StockPolicy.PLAYER_SUPPLIED, OptionalLong.of(150), Overflow.REFUSE),
                rules(StockPolicy.UNLIMITED, OptionalLong.empty(), Overflow.REFUSE));
        withExamples(() -> {
            int succeeded = 0;
            for (PricingSpec spec : everyProvider()) {
                for (StockRules stock : stockRules) {
                    String what = stock.policy() + " max " + stock.maxStock() + " / " + spec.provider();
                    CatalogEntry entry = iron(spec, stock);
                    int[] ok = new int[1];
                    withEntry(entry, () -> {
                        MarketFixture f = new MarketFixture(helper);
                        f.setStock(Items.IRON_INGOT, 100);
                        f.deposit(1_000_000);
                        f.give(new ItemStack(Items.IRON_INGOT, 64));
                        long balance = f.balance();
                        long held = f.count(Items.IRON_INGOT);
                        long expectedStock = f.stock(Items.IRON_INGOT);
                        MarketStockData.Totals totals = f.market.totals();
                        long paidOut = 0;
                        long collected = 0;
                        for (int i = 0; i < 40; i++) {
                            int roll = random.nextInt(100);
                            int qty = 1 + random.nextInt(30);
                            long stockBefore = f.stock(Items.IRON_INGOT);
                            if (roll < 40) {
                                TradeResult r = MarketService.tryBuy(f.player, Items.IRON_INGOT, qty, ANY_PRICE);
                                if (r.ok()) {
                                    ok[0]++;
                                    balance -= r.total();
                                    collected += r.total();
                                    held += r.quantity();
                                    if (!stock.unlimited()) {
                                        expectedStock -= r.quantity();
                                    }
                                }
                            } else if (roll < 75) {
                                TradeResult r = MarketService.trySell(f.player, Items.IRON_INGOT, qty, ANY_PRICE);
                                if (r.ok()) {
                                    ok[0]++;
                                    balance += r.total();
                                    paidOut += r.total();
                                    held -= qty;
                                    expectedStock = stock.unlimited() ? expectedStock : StockLedger.afterSale(entry, expectedStock, qty);
                                }
                            } else if (roll < 90) {
                                ShipmentService.Outcome r = ShipmentService.sell(f.player,
                                        List.of(new ShipmentService.Line(key(Items.IRON_INGOT), qty, 0)));
                                if (r.result() == Result.OK && r.paid() >= 0 && r.lines().stream().anyMatch(l -> l.result() == Result.OK)) {
                                    ok[0]++;
                                    balance += r.paid();
                                    paidOut += r.paid();
                                    held -= qty;
                                    expectedStock = stock.unlimited() ? expectedStock : StockLedger.afterSale(entry, expectedStock, qty);
                                }
                            } else if (roll < 97) {
                                long delta = random.nextBoolean() ? qty : -qty;
                                if (MarketAdmin.addStock(console, Items.IRON_INGOT, delta).ok()) {
                                    expectedStock += delta;
                                }
                            } else {
                                StockLedger.restockStep(server);
                                helper.assertValueEqual(f.stock(Items.IRON_INGOT), stockBefore, "iron doesn't restock, " + what);
                            }
                            helper.assertValueEqual((long) f.balance(), balance, "the account, step " + i + ", " + what);
                            helper.assertValueEqual(f.count(Items.IRON_INGOT), held, "the player's iron, step " + i + ", " + what);
                            helper.assertValueEqual(f.stock(Items.IRON_INGOT), expectedStock, "the stock, step " + i + ", " + what);
                            helper.assertTrue(f.stock(Items.IRON_INGOT) >= 0, "never below 0, " + what);
                        }
                        MarketStockData.Totals after = f.market.totals();
                        helper.assertValueEqual(after.paidOut() - totals.paidOut(), paidOut, "money created is counted, " + what);
                        helper.assertValueEqual(after.collected() - totals.collected(), collected, "money removed is counted, " + what);
                    });
                    succeeded += ok[0];
                }
            }
            helper.assertTrue(succeeded > 300, "too few trades went through to prove anything: " + succeeded);
        });
        helper.succeed();
    }

    // ---- A restart keeps everything ------------------------------------------------------------------------------

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void aRestartKeepsEveryPrice(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        net.minecraft.core.HolderLookup.Provider registries = helper.getLevel().registryAccess();
        // A copy of the world's market (the tests have traded plenty), with a switched-away state added.
        MarketStockData market = MarketStockData.fromTag(MarketStockData.get(server).save(new net.minecraft.nbt.CompoundTag(), registries), registries);
        variableeconomy.market.data.MarketActivity activity = variableeconomy.market.data.MarketActivity.fromTag(
                variableeconomy.market.data.MarketActivity.get(server).save(new net.minecraft.nbt.CompoundTag(), registries), registries);
        long now = MarketStockData.now(server);
        ResourceLocation diamond = key(Items.DIAMOND);
        market.setPrice(diamond, new MarketStockData.StoredPrice(Providers.PRICE_FACTOR.info().id(), ProviderState.of("s", 1.3), now));
        market.setPrice(diamond, new MarketStockData.StoredPrice(Providers.SUPPLY_DEMAND.info().id(), ProviderState.of("net", 12), now));
        market.recordHistory(diamond, 1.3, 600, 900, now, 1200);
        market.recordTrade(diamond, true, 3, 2700);

        MarketStockData loaded = MarketStockData.fromTag(market.save(new net.minecraft.nbt.CompoundTag(), registries), registries);
        variableeconomy.market.data.MarketActivity loadedActivity = variableeconomy.market.data.MarketActivity.fromTag(
                activity.save(new net.minecraft.nbt.CompoundTag(), registries), registries);

        helper.assertValueEqual(java.util.Map.copyOf(loaded.view()), java.util.Map.copyOf(market.view()), "stock");
        helper.assertValueEqual(java.util.Map.copyOf(loaded.pricesView()), java.util.Map.copyOf(market.pricesView()), "prices");
        helper.assertValueEqual(loaded.price(diamond, Providers.PRICE_FACTOR.info().id()).map(MarketStockData.StoredPrice::state),
                Optional.of(ProviderState.of("s", 1.3)), "the switched-away state");
        helper.assertValueEqual(java.util.Map.copyOf(loaded.itemTotalsView()), java.util.Map.copyOf(market.itemTotalsView()), "money counts");
        helper.assertValueEqual(loaded.totals(), market.totals(), "the market's totals");
        helper.assertValueEqual(loaded.history(diamond).size(), market.history(diamond).size(), "price history");

        int compared = 0;
        for (CatalogEntry entry : MarketCatalog.INSTANCE.entries()) {
            try {
                PricingEngine.Priced before = PricingEngine.at(market, activity, entry, now);
                PricingEngine.Priced after = PricingEngine.at(loaded, loadedActivity, entry, now);
                for (int qty : new int[]{1, 64, 640}) {
                    helper.assertValueEqual(PricingEngine.sell(after, qty).total(), PricingEngine.sell(before, qty).total(),
                            entry.itemId() + " sells " + qty);
                    helper.assertValueEqual(PricingEngine.buy(after, qty).total(), PricingEngine.buy(before, qty).total(),
                            entry.itemId() + " buys " + qty);
                }
                helper.assertValueEqual(after.context().stock(), before.context().stock(), entry.itemId() + "'s stock");
                compared++;
            } catch (PricingException e) {
                // An item another test left unpriceable: the same either way.
            }
        }
        helper.assertTrue(compared > 3, "items compared: " + compared);
        helper.succeed();
    }

    // ---- Modded items --------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void createItemsTradeLikeAnyOther(GameTestHelper helper) {
        if (!net.neoforged.fml.ModList.get().isLoaded("create")) {
            helper.succeed();
            return;
        }
        java.util.Map<net.minecraft.world.item.Item, CatalogEntry> builtIn = defaultPrices().entries();
        long createItems = builtIn.keySet().stream().filter(i -> key(i).getNamespace().equals("create")).count();
        helper.assertTrue(createItems > 100, "Create's built-in prices load: " + createItems);
        net.minecraft.world.item.Item brass = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                ResourceLocation.fromNamespaceAndPath("create", "brass_ingot"));
        CatalogEntry entry = builtIn.get(brass);
        helper.assertTrue(entry != null, "brass is priced");
        // Sorted into a category by the common tags it carries.
        helper.assertTrue(new ItemStack(brass).is(net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
                variableeconomy.market.MarketSettings.categoryTag("ores_and_minerals").orElseThrow())), "brass is an ore or mineral");
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(brass, 50);
            f.deposit(1_000_000);
            f.give(new ItemStack(brass, 20));
            TradeResult sold = MarketService.trySell(f.player, brass, 10, ANY_PRICE);
            f.assertResult(sold, Result.OK);
            TradeResult bought = MarketService.tryBuy(f.player, brass, 5, ANY_PRICE);
            f.assertResult(bought, Result.OK);
            ShipmentService.Outcome shipped = ShipmentService.sell(f.player, List.of(new ShipmentService.Line(key(brass), 15, 0)));
            helper.assertValueEqual(shipped.result(), Result.OK, "the Shipping Bin takes it");
            helper.assertValueEqual(f.count(brass), 0L, "all sold");
            helper.assertValueEqual(f.stock(brass), 50L + 10 - 5 + 15, "the stock follows");
            helper.assertValueEqual((long) f.balance(), 1_000_000L + sold.total() - bought.total() + shipped.paid(), "and the money");
        });
        helper.succeed();
    }

    // ---- Formulas can't crash --------------------------------------------------------------------------------------

    @GameTest(template = EMPTY, timeoutTicks = 400)
    public static void randomFormulasNeverCrash(GameTestHelper helper) {
        List<String> pieces = new ArrayList<>(List.of("1", "0", "2.5", "1e9", "-", "+", "*", "/", "^", "(", ")", ",", "?", ":",
                "<", ">=", "==", "!=", "&&", "||", "!", "max(", "min(", "clamp(", "sqrt(", "log(", "exp(", "pow(", "if(",
                "bought(", "sold(", "nope(", "foo", "$", " ", "..", "1.2.3"));
        pieces.addAll(Formula.VARIABLES.keySet());
        Random random = new Random(11);
        int parsed = 0;
        for (int i = 0; i < 3000; i++) {
            StringBuilder text = new StringBuilder();
            int length = 1 + random.nextInt(14);
            for (int p = 0; p < length; p++) {
                text.append(pieces.get(random.nextInt(pieces.size())));
            }
            if (i % 10 == 0) {
                // Plain junk too.
                text.setLength(0);
                for (int c = 0; c < 1 + random.nextInt(30); c++) {
                    text.append((char) (32 + random.nextInt(95)));
                }
            }
            String formula = text.toString();
            try {
                Formula.parse(formula);
            } catch (FormulaException e) {
                continue;
            } catch (RuntimeException e) {
                helper.fail("parsing \"" + formula + "\" threw " + e);
                return;
            }
            parsed++;
            com.google.gson.JsonObject settings = new com.google.gson.JsonObject();
            settings.addProperty("formula", formula);
            CatalogEntry entry = FormulaTests.iron(FormulaTests.formula(settings.toString()), Optional.empty(), Optional.empty());
            for (long stock : new long[]{0, 1, 100}) {
                try {
                    PricingEngine.Priced priced = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(stock));
                    PricingEngine.Order sold = PricingEngine.sell(priced, 7);
                    PricingEngine.Order bought = PricingEngine.buy(priced, 7);
                    helper.assertTrue(sold.total() >= 0 && bought.total() >= 0, "never a negative total: " + formula);
                } catch (PricingException e) {
                    // Refused, as a trade would be.
                } catch (RuntimeException e) {
                    helper.fail("pricing \"" + formula + "\" threw " + e);
                    return;
                }
            }
        }
        helper.assertTrue(parsed > 100, "enough formulas parsed to prove anything: " + parsed);
        helper.succeed();
    }

    // ---- A provider that runs away -------------------------------------------------------------------------------

    /** Each unit bought makes the next a million times dearer. */
    private record Runaway(ProviderInfo info) implements PricingProvider {
        @Override
        public UnitPrices price(PricingContext ctx, ProviderState state) {
            return UnitPrices.reference(ctx.basePrice().multiply(BigDecimal.TEN.pow(6 * (int) state.get("n", 0))));
        }

        @Override
        public ProviderState afterPurchase(PricingContext ctx, ProviderState state) {
            return state.with("n", state.get("n", 0) + 1);
        }
    }

    @GameTest(template = EMPTY)
    public static void aRunawayProviderIsHeldOrRefusedNeverFree(GameTestHelper helper) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("testmod", "runaway");
        RegisterPricingProvidersEvent event = new RegisterPricingProvidersEvent(Providers::accept);
        helper.assertTrue(event.register(new Runaway(ProviderInfo.of(id, "Runaway", "a provider for tests", PricingApi.VERSION))),
                "registered");
        try {
            CatalogEntry base = iron(spec(id, "{}"), rules(StockPolicy.FINITE, OptionalLong.empty(), Overflow.REFUSE));
            // Unbounded, the order's total passes what a long holds: refused, nothing changes.
            withEntry(base, () -> {
                MarketFixture f = new MarketFixture(helper);
                f.setStock(Items.IRON_INGOT, 100);
                f.deposit(1_000_000);
                f.assertRejectedUnchanged(Result.TOO_LARGE, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE));
            });
            // With max_price, every unit is held to it: 48 for the first (32 plus the markup), then 1,000 each.
            withEntry(base.withPricingProvider(spec(id, "{}"), Optional.empty(), Optional.of(1000.0)), () -> {
                MarketFixture f = new MarketFixture(helper);
                f.setStock(Items.IRON_INGOT, 100);
                f.deposit(1_000_000);
                TradeResult r = MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE);
                f.assertResult(r, Result.OK);
                helper.assertValueEqual(r.total(), 48L + 9 * 1000, "held to max_price");
                f.market.clearPrice(key(Items.IRON_INGOT), id);
            });
        } finally {
            Providers.unregister(id);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void addOnsNeverValueAnItemAboveWhatItCosts(GameTestHelper helper) {
        // Fixed iron charges 48, but max_price holds it to 40: what add-ons are told it could cost must follow.
        CatalogEntry entry = iron(spec("fixed", "{}"), rules(StockPolicy.FINITE, OptionalLong.empty(), Overflow.REFUSE))
                .withPricingProvider(spec("fixed", "{}"), Optional.empty(), Optional.of(40.0));
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 100);
            f.deposit(10_000);
            TradeResult r = MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE);
            f.assertResult(r, Result.OK);
            helper.assertValueEqual(r.total(), 400L, "40 each");
            OptionalLong lowest = MarketApi.prices().lowestBuyCost(helper.getLevel().getServer(), Items.IRON_INGOT, 10);
            helper.assertTrue(lowest.isPresent() && lowest.getAsLong() <= r.total(),
                    "lowestBuyCost is no more than buying really costs: " + lowest);
        });
        helper.succeed();
    }

    // ---- Overflow and space --------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void aSalePastTheMaximumPaysAsMuchInOneOrderAsInMany(GameTestHelper helper) {
        // Stock-based iron at its maximum with overflow destroy: the stock can't rise, so neither can the price fall.
        CatalogEntry entry = iron(spec("stock_based", "{\"elasticity\": 0.5, \"reference_stock\": 64}"),
                rules(StockPolicy.FINITE, OptionalLong.of(128), Overflow.DESTROY));
        PricingEngine.Priced priced = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(128));
        long one = PricingEngine.sell(priced, 64).total();
        long single = PricingEngine.sell(priced, 1).total();
        helper.assertTrue(one >= 64 * single, "one order of 64 (" + one + ") pays at least 64 orders of 1 (" + 64 * single + ")");

        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 120);
            f.give(new ItemStack(Items.IRON_INGOT, 20));
            f.give(new ItemStack(Items.DIAMOND, 1));
            ShipmentService.Outcome outcome = ShipmentService.sell(f.player, List.of(
                    new ShipmentService.Line(key(Items.IRON_INGOT), 20, 0), new ShipmentService.Line(key(Items.DIAMOND), 1, 0)));
            helper.assertValueEqual(outcome.result(), Result.OK, "the shipment sells");
            helper.assertValueEqual(f.count(Items.IRON_INGOT) + f.count(Items.DIAMOND), 0L, "everything taken");
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 128L, "iron stops at its maximum; the rest is destroyed");
            helper.assertValueEqual((long) f.balance(), outcome.paid(), "and every unit is paid");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aPartialPurchaseThatDoesntFitIsRefused(GameTestHelper helper) {
        if (!MarketConfig.SPEC.isLoaded()) {
            helper.succeed();
            return;
        }
        withEntry(iron(spec("fixed", "{}"), rules(StockPolicy.FINITE, OptionalLong.empty(), Overflow.REFUSE)), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.deposit(10_000);
            NonNullList<ItemStack> items = f.player.getInventory().items;
            for (int slot = 0; slot < items.size(); slot++) {
                items.set(slot, new ItemStack(Items.DIRT, 64));
            }
            items.set(0, new ItemStack(Items.IRON_INGOT, 60));
            boolean before = MarketConfig.PARTIAL_PURCHASES.get();
            MarketConfig.PARTIAL_PURCHASES.set(true);
            try {
                // Only 10 in stock and room for 4: the purchase shrinks to the stock, which still doesn't fit.
                f.assertRejectedUnchanged(Result.NO_SPACE, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 20, ANY_PRICE));
                f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 4, ANY_PRICE), Result.OK);
            } finally {
                MarketConfig.PARTIAL_PURCHASES.set(before);
            }
        });
        helper.succeed();
    }

    // ---- One field through every layer ---------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void aFieldGoesThroughEveryLayer(GameTestHelper helper) {
        String entry = "{ \"item\": \"minecraft:gold_ingot\", \"base_price\": 32%s }";
        // Server config: nothing sets sell_impact.
        CatalogEntry gold = loadOne("{ \"entries\": [" + entry.formatted("") + "] }").entries().get(Items.GOLD_INGOT);
        helper.assertValueEqual(gold.overrides().sellImpact(), Optional.empty(), "the server config's");
        // A class.
        String classed = ", \"class\": \"rare_resource\"";
        gold = loadOne("{ \"entries\": [" + entry.formatted(classed) + "] }").entries().get(Items.GOLD_INGOT);
        double classValue = gold.overrides().sellImpact().orElseThrow();
        // The file's defaults beat the class.
        gold = loadOne("{ \"defaults\": { \"sell_impact\": 0.004 }, \"entries\": [" + entry.formatted(classed) + "] }")
                .entries().get(Items.GOLD_INGOT);
        helper.assertValueEqual(gold.overrides().sellImpact(), Optional.of(0.004), "the file's defaults, over the class's " + classValue);
        // The entry beats the defaults.
        MarketCatalog.Loaded loaded = loadOne("{ \"defaults\": { \"sell_impact\": 0.004 }, \"entries\": ["
                + entry.formatted(classed + ", \"sell_impact\": 0.003") + "] }");
        helper.assertValueEqual(loaded.entries().get(Items.GOLD_INGOT).overrides().sellImpact(), Optional.of(0.003), "the entry");
        // A tag rule beats the entry, and an item edit beats the tag rule.
        MarketOverrides edits = new MarketOverrides();
        ResourceLocation tag = ResourceLocation.fromNamespaceAndPath("c", "ingots/gold");
        edits.setTagField(tag, "sell_impact", new JsonPrimitive(0.002));
        helper.assertValueEqual(overlay(loaded, edits).overrides().sellImpact(), Optional.of(0.002), "the tag rule");
        edits.setItemField(key(Items.GOLD_INGOT), "sell_impact", new JsonPrimitive(0.001));
        helper.assertValueEqual(overlay(loaded, edits).overrides().sellImpact(), Optional.of(0.001), "the item edit");
        // Undoing them goes back down the layers.
        edits.unsetItemField(key(Items.GOLD_INGOT), "sell_impact");
        helper.assertValueEqual(overlay(loaded, edits).overrides().sellImpact(), Optional.of(0.002), "back to the tag rule");
        edits.revertTag(tag);
        helper.assertValueEqual(overlay(loaded, edits).overrides().sellImpact(), Optional.of(0.003), "back to the entry");
        helper.succeed();
    }

    private static CatalogEntry overlay(MarketCatalog.Loaded loaded, MarketOverrides edits) {
        return CatalogOverlay.apply(loaded.entries(), edits.snapshot(), CatalogOverlay::registryTag).entries().get(Items.GOLD_INGOT);
    }
}
