package variableeconomy.market.gametest;

import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.pricing.Activity;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.expr.Formula;
import variableeconomy.market.pricing.expr.FormulaException;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;
import variableeconomy.market.service.PriceModel;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/** Pricing formulas (the {@code expression} provider), the parser, and the recent activity formulas can read. */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FormulaTests {
    private FormulaTests() {
    }

    /** No variables set: every one reads 0. */
    private static final Formula.Env ZERO = new Formula.Env() {
        @Override
        public double variable(String name) {
            return 0;
        }

        @Override
        public double bought(double minutes) {
            return 0;
        }

        @Override
        public double sold(double minutes) {
            return 0;
        }
    };

    static PricingSpec formula(String settings) {
        return new PricingSpec(Providers.EXPRESSION.id(), JsonParser.parseString(settings).getAsJsonObject());
    }

    /** Iron (base 32, markup 0.5, no sell fee), finite stock, priced by {@code spec}. */
    static CatalogEntry iron(PricingSpec spec, Optional<Double> min, Optional<Double> max) {
        CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        return entry.withStock(new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE))
                .withPricingProvider(spec, min, max);
    }

    // ---- The parser ------------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void formulasFollowTheUsualRules(GameTestHelper helper) {
        Map<String, Double> cases = Map.ofEntries(
                Map.entry("1 + 2 * 3", 7.0), Map.entry("(1 + 2) * 3", 9.0), Map.entry("2 ^ 3 ^ 2", 512.0),
                Map.entry("-2 ^ 2", -4.0), Map.entry("2 ^ -1", 0.5), Map.entry("10 - 4 - 3", 3.0), Map.entry("8 / 4 / 2", 1.0),
                Map.entry("1 < 2", 1.0), Map.entry("2 <= 1", 0.0), Map.entry("3 >= 3", 1.0), Map.entry("1 == 1 && 2 != 3", 1.0),
                Map.entry("0 || 0", 0.0), Map.entry("!0", 1.0), Map.entry("1 > 2 ? 5 : 6", 6.0), Map.entry("1 ? 2 : 0 ? 3 : 4", 2.0),
                Map.entry("min(3, 1, 2)", 1.0), Map.entry("max(1, 5)", 5.0), Map.entry("clamp(7, 0, 5)", 5.0),
                Map.entry("abs(-3)", 3.0), Map.entry("sqrt(16)", 4.0), Map.entry("log(exp(2))", 2.0), Map.entry("log10(1000)", 3.0),
                Map.entry("pow(2, 10)", 1024.0), Map.entry("floor(1.7) + ceil(1.2) + round(2.5)", 6.0), Map.entry("if(0, 1, 2)", 2.0),
                Map.entry("1e3 + .5", 1000.5), Map.entry("  base_price * 2 + stock ", 0.0));
        cases.forEach((text, expected) -> helper.assertTrue(Math.abs(Formula.parse(text).evaluate(ZERO) - expected) < 1e-9,
                text + " = " + expected + ", got " + Formula.parse(text).evaluate(ZERO)));
        helper.assertTrue(Double.isInfinite(Formula.parse("1 / 0").evaluate(ZERO)), "division by zero isn't a number the engine accepts");
        helper.assertValueEqual(Formula.parse("base_price * price_factor + bought(5)").names(),
                java.util.Set.of("base_price", "bought", "price_factor"), "the names it uses");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aBadFormulaSaysWhatAndWhere(GameTestHelper helper) {
        List<List<Object>> cases = List.of(
                List.of("", "is empty", 0), List.of("1 +", "ends too soon", 3), List.of("foo * 2", "unknown variable \"foo\"", 0),
                List.of("2 * nope(1)", "unknown function \"nope\"", 4), List.of("min(1)", "takes 2 or more arguments", 0),
                List.of("clamp(1, 2)", "takes 3 arguments", 0), List.of("(1 + 2", "expected \")\"", 6),
                List.of("1 = 2", "unexpected \"=\"", 2), List.of("1 < 2 < 3", "can't be chained", 6), List.of("1 ? 2", "expected \":\"", 5),
                List.of("1.2.3", "isn't a number", 0), List.of("base_price $", "unexpected \"$\"", 11),
                List.of("1".repeat(1001), "longer than 1000", 1000),
                List.of("(".repeat(70) + "1" + ")".repeat(70), "nested more than 64", -1));
        for (List<Object> c : cases) {
            String text = (String) c.get(0);
            try {
                Formula.parse(text);
                helper.fail(text + " should not parse");
            } catch (FormulaException e) {
                helper.assertTrue(e.getMessage().contains((String) c.get(1)), text + ": " + e.getMessage());
                if ((Integer) c.get(2) >= 0) {
                    helper.assertValueEqual(e.position(), (Integer) c.get(2), "position in " + text);
                }
            }
        }
        // In the catalog, a bad formula refuses the entry with the reason.
        MarketCatalog.Loaded loaded = loadOne("""
                { "entries": [
                    { "item": "minecraft:stone", "base_price": 1, "pricing": { "provider": "expression", "formula": "base_price *" } },
                    { "item": "minecraft:dirt", "base_price": 1, "pricing": { "provider": "expression", "buy_formula": "base_price" } },
                    { "item": "minecraft:sand", "base_price": 1, "pricing": { "provider": "expression", "formula": "1", "sell_formula": "1" } },
                    { "item": "minecraft:gravel", "base_price": 1, "pricing": { "provider": "expression", "formula": 5 } },
                    { "item": "minecraft:flint", "base_price": 1, "pricing": { "provider": "expression", "formula": "base_price", "window": 9999 } },
                    { "item": "minecraft:clay_ball", "base_price": 1, "pricing": { "provider": "expression", "formula": "base_price * stock_ratio", "window": 30 } } ] }""");
        for (var item : List.of(Items.STONE, Items.DIRT, Items.SAND, Items.GRAVEL, Items.FLINT)) {
            helper.assertTrue(!loaded.entries().containsKey(item), key(item) + " is refused");
        }
        helper.assertTrue(loaded.entries().containsKey(Items.CLAY_BALL), "a good formula loads");
        for (String expected : List.of("formula: the formula ends too soon", "buy_formula and sell_formula go together",
                "either formula, or buy_formula and sell_formula", "formula must be a text", "window must be a number from 1 to 240")) {
            helper.assertTrue(loaded.problems().stream().anyMatch(p -> p.message().contains(expected)), "says " + expected + ": " + loaded.problems());
        }
        helper.succeed();
    }

    // ---- The expression provider -----------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void aFormulaPricesWithFeesAndAFactor(GameTestHelper helper) {
        CatalogEntry entry = iron(formula("{\"formula\": \"base_price * price_factor\"}"), Optional.empty(), Optional.empty());
        PricingEngine.Priced rest = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(100));
        helper.assertValueEqual(PricingEngine.sell(rest, 1).total(), 32L, "a sale at rest pays base, no fee");
        double after = PriceModel.afterPurchase(PricingEngine.inputs(entry), 1.0);
        long expected = BigDecimal.valueOf(32 * after).multiply(BigDecimal.valueOf(1.5)).setScale(0, RoundingMode.CEILING).longValueExact();
        helper.assertValueEqual(PricingEngine.buy(rest, 1).total(), expected, "a purchase is priced at the factor after it, plus markup");
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 100);
            f.deposit(10_000);
            f.give(new ItemStack(Items.IRON_INGOT, 10));
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 10, ANY_PRICE), Result.OK);
            MarketStockData.StoredPrice stored = f.market.price(key(Items.IRON_INGOT)).orElseThrow();
            helper.assertValueEqual(stored.provider(), Providers.EXPRESSION.id(), "the formula's own state");
            helper.assertTrue(stored.state().get("s", 1) < 1, "selling lowered its factor: " + stored.state());
            f.market.resetFactor(key(Items.IRON_INGOT));
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void buyAndSellFormulasAreThePlayers(GameTestHelper helper) {
        CatalogEntry split = iron(formula("{\"buy_formula\": \"base_price * 2\", \"sell_formula\": \"base_price / 2\"}"),
                Optional.empty(), Optional.empty());
        PricingEngine.Priced priced = PricingEngine.simulated(split, ProviderState.EMPTY, OptionalLong.of(100));
        helper.assertValueEqual(PricingEngine.sell(priced, 1).total(), 16L, "sell_formula is what a player gets, no fee added");
        helper.assertValueEqual(PricingEngine.buy(priced, 1).total(), 64L, "buy_formula is what a player pays, no markup added");
        CatalogEntry upsideDown = iron(formula("{\"buy_formula\": \"base_price\", \"sell_formula\": \"base_price * 1.5\"}"),
                Optional.empty(), Optional.empty());
        PricingEngine.Priced p = PricingEngine.simulated(upsideDown, ProviderState.EMPTY, OptionalLong.of(100));
        helper.assertValueEqual(PricingEngine.buy(p, 1).total(), 48L, "a charge below the payout is raised to it");
        helper.assertValueEqual(PricingEngine.sell(p, 1).total(), 48L, "the payout stands");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void formulasSeeTheStockAndTheOrderSoFar(GameTestHelper helper) {
        CatalogEntry demand = iron(formula("{\"formula\": \"base_price * (1 + recent_bought / 10)\"}"), Optional.empty(), Optional.empty());
        PricingEngine.Priced priced = PricingEngine.simulated(demand, ProviderState.EMPTY, OptionalLong.of(100));
        // Each unit bought counts itself and the units before it: 1.1, 1.2, 1.3 × 32 × 1.5.
        helper.assertValueEqual(PricingEngine.buy(priced, 3).total(), 173L, "52.8 + 57.6 + 62.4, rounded up once");
        helper.assertValueEqual(PricingEngine.sell(priced, 3).total(), 96L, "selling doesn't count as bought");
        long[] table = PricingEngine.totals(priced, true, 3);
        helper.assertValueEqual(table[2], 173L, "the screen's quote table walks the same way");

        CatalogEntry stock = iron(formula("{\"formula\": \"base_price * 100 / stock\"}"), Optional.empty(), Optional.empty());
        PricingEngine.Priced at50 = PricingEngine.simulated(stock, ProviderState.EMPTY, OptionalLong.of(50));
        helper.assertValueEqual(PricingEngine.sell(at50, 1).total(), 64L, "a sale sees the stock before it");
        helper.assertValueEqual(PricingEngine.buy(at50, 1).total(), 98L, "a purchase sees the stock after it: 32 × 100/49 × 1.5");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aFormulaThatBreaksRefusesTheTrade(GameTestHelper helper) {
        withEntry(iron(formula("{\"formula\": \"base_price / (stock - stock)\"}"), Optional.empty(), Optional.empty()), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.deposit(10_000);
            f.give(new ItemStack(Items.IRON_INGOT, 3));
            f.assertRejectedUnchanged(Result.PRICING_FAILED, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
            f.assertRejectedUnchanged(Result.PRICING_FAILED, () -> MarketService.trySell(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
        });
        withEntry(iron(formula("{\"formula\": \"0 - base_price\"}"), Optional.empty(), Optional.empty()), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.deposit(10_000);
            f.assertRejectedUnchanged(Result.PRICING_FAILED, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
        });
        helper.succeed();
    }

    // ---- Recent activity -------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void activityIsCountedByTheMinute(GameTestHelper helper) {
        ResourceLocation iron = key(Items.IRON_INGOT);
        MarketActivity activity = new MarketActivity();
        long start = 1_200_000;
        activity.record(iron, true, 5, 100, start);
        activity.record(iron, false, 3, 30, start + 10 * MarketActivity.MINUTE);
        long now = start + 20 * MarketActivity.MINUTE;
        Activity view = new Activity(activity.item(iron).orElseThrow(), new MarketStockData.History(new long[0], new float[0]), now, 0, 0);
        helper.assertValueEqual(view.bought(5 * MarketActivity.MINUTE), 0L, "nothing bought in the last 5 minutes");
        helper.assertValueEqual(view.sold(15 * MarketActivity.MINUTE), 3L, "3 sold 10 minutes ago");
        helper.assertValueEqual(view.bought(20 * MarketActivity.MINUTE), 5L, "5 bought 20 minutes ago");
        helper.assertValueEqual(view.plusOne(true).plusOne(true).bought(MarketActivity.MINUTE), 2L, "an order's own units count");
        helper.assertValueEqual(view.lastBuyPrice().map(v -> v.compareTo(BigDecimal.valueOf(20))), Optional.of(0), "100 for 5");
        helper.assertValueEqual(view.lastSellPrice().map(v -> v.compareTo(BigDecimal.valueOf(10))), Optional.of(0), "30 for 3");

        var registries = helper.getLevel().registryAccess();
        MarketActivity read = MarketActivity.fromTag(activity.save(new CompoundTag(), registries), registries);
        helper.assertValueEqual(read.item(iron).orElseThrow().count(true, 0), 5L, "saved and read back");
        helper.assertValueEqual(read.item(iron).orElseThrow().lastSell().map(v -> v.compareTo(BigDecimal.valueOf(10))), Optional.of(0),
                "with its last prices");
        read.prune(now + (MarketActivity.KEPT_MINUTES + 1) * MarketActivity.MINUTE);
        helper.assertValueEqual(read.item(iron).orElseThrow().count(true, 0) + read.item(iron).orElseThrow().count(false, 0), 0L,
                "four hours later the counts are gone");
        helper.assertTrue(read.item(iron).orElseThrow().lastBuy().isPresent(), "the last prices stay");

        // A real trade is counted.
        MarketFixture f = new MarketFixture(helper);
        f.setStock(Items.IRON_INGOT, 100);
        f.deposit(10_000);
        MarketActivity live = MarketActivity.get(f.player.server);
        long minute = MarketActivity.minute(MarketStockData.now(f.player.server));
        long before = live.item(iron).map(item -> item.count(true, minute)).orElse(0L);
        f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 4, ANY_PRICE), Result.OK);
        helper.assertValueEqual(live.item(iron).orElseThrow().count(true, minute) - before, 4L, "4 more bought this minute");
        helper.succeed();
    }
}
