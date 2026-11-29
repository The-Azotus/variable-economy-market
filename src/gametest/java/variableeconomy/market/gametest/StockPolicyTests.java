package variableeconomy.market.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.MarketApi;
import variableeconomy.market.api.MarketResult;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.CatalogJson;
import variableeconomy.market.catalog.Fields;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.network.MarketSync;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockLedger;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/** The three stock policies, their limits, restocking, the server config's defaults and the field table. */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StockPolicyTests {
    private StockPolicyTests() {
    }

    /** One of this mod's built-in classes. */
    static net.minecraft.resources.ResourceLocation builtIn(String name) {
        return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(MarketModule.DATA_NAMESPACE, name);
    }

    /** Iron at fixed prices with these stock rules. */
    private static CatalogEntry iron(StockPolicy policy, long min, OptionalLong max, OptionalLong target, long restock, Overflow overflow) {
        CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        return entry.withPricing(entry.sellFee(), false, entry.minBuyMarkup(), entry.overrides())
                .withStock(new StockRules(policy, 0, min, max, target, restock, overflow));
    }

    // ---- Finite and player-supplied ----------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void minStockKeepsStockBack(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 5, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.deposit(10_000);
            helper.assertValueEqual(f.quote(Items.IRON_INGOT).stock(), OptionalLong.of(5), "players see what's above min_stock");
            f.assertRejectedUnchanged(Result.NO_STOCK, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 6, ANY_PRICE));
            f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 5, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 5L, "the minimum stays");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void playerSuppliedIgnoresMinStockAndRestock(GameTestHelper helper) {
        withEntry(iron(StockPolicy.PLAYER_SUPPLIED, 5, OptionalLong.empty(), OptionalLong.of(50), 10, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 5);
            f.deposit(10_000);
            StockLedger.restockStep(helper.getLevel().getServer());
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 5L, "never restocks");
            f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 5, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 0L, "all of it can be bought");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aFullStockRefusesTheSale(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 0, OptionalLong.of(12), OptionalLong.empty(), 0, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.give(new ItemStack(Items.IRON_INGOT, 5));
            f.assertRejectedUnchanged(Result.STOCK_FULL, () -> MarketService.trySell(f.player, Items.IRON_INGOT, 3, ANY_PRICE));
            helper.assertValueEqual(MarketApi.trading().sell(f.player, Items.IRON_INGOT, 3).result(), MarketResult.STOCK_FULL,
                    "the API says why too");
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 2, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 12L, "filled to the maximum");
            helper.assertValueEqual(f.balance(), 64, "paid for 2");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aDestroyingOverflowPaysForEverything(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 0, OptionalLong.of(12), OptionalLong.empty(), 0, Overflow.DESTROY), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.give(new ItemStack(Items.IRON_INGOT, 5));
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 5, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 12L, "the stock stops at the maximum");
            helper.assertValueEqual(f.balance(), 160, "all 5 paid");
            helper.assertValueEqual(f.count(Items.IRON_INGOT), 0L, "all 5 taken");
            // An admin's stock above the maximum is never lowered by a sale.
            f.setStock(Items.IRON_INGOT, 20);
            f.give(new ItemStack(Items.IRON_INGOT, 1));
            f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 1, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 20L, "left as it was");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void restockingStopsAtTheTarget(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 0, OptionalLong.of(30), OptionalLong.of(20), 7, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            var server = helper.getLevel().getServer();
            helper.assertTrue(StockLedger.restockStep(server).contains(Items.IRON_INGOT), "iron restocked");
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 17L, "one step");
            StockLedger.restockStep(server);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 20L, "stops at the target");
            helper.assertTrue(!StockLedger.restockStep(server).contains(Items.IRON_INGOT), "nothing more");
            f.setStock(Items.IRON_INGOT, 25);
            StockLedger.restockStep(server);
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), 25L, "never lowered");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theScreenKnowsTheRoomLeft(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 2, OptionalLong.of(12), OptionalLong.empty(), 0, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
            helper.assertValueEqual(StockLedger.room(entry, f.market), OptionalLong.of(2), "room under the maximum");
            helper.assertValueEqual(StockLedger.available(entry, f.market), OptionalLong.of(8), "available above the minimum");
        });
        CatalogEntry cobble = MarketCatalog.INSTANCE.get(Items.COBBLESTONE).orElseThrow();
        helper.assertTrue(StockLedger.room(cobble, 0).isEmpty() && StockLedger.available(cobble, 0).isEmpty(), "unlimited has no limits");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void partialPurchasesBuyWhatThereIs(GameTestHelper helper) {
        if (!MarketConfig.SPEC.isLoaded()) {
            helper.succeed();
            return;
        }
        withEntry(iron(StockPolicy.FINITE, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 4);
            f.deposit(10_000);
            f.assertRejectedUnchanged(Result.NO_STOCK, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE));
            boolean before = MarketConfig.PARTIAL_PURCHASES.get();
            MarketConfig.PARTIAL_PURCHASES.set(true);
            try {
                MarketService.TradeResult result = MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE);
                f.assertResult(result, Result.OK);
                helper.assertValueEqual(result.quantity(), 4, "bought what there was");
                helper.assertValueEqual(f.count(Items.IRON_INGOT), 4L, "received 4");
                helper.assertValueEqual(f.balance(), 10_000 - 4 * 48, "paid for 4");
                f.assertRejectedUnchanged(Result.NO_STOCK, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 10, ANY_PRICE));
            } finally {
                MarketConfig.PARTIAL_PURCHASES.set(before);
            }
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void bulkSellingOffRefusesTheShippingBin(GameTestHelper helper) {
        if (!MarketConfig.SPEC.isLoaded()) {
            helper.succeed();
            return;
        }
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 2));
        MarketPayloads.ShipmentRequest request = new MarketPayloads.ShipmentRequest(
                List.of(new MarketPayloads.ShipmentLine(key(Items.IRON_INGOT), 2, 0)));
        boolean before = MarketConfig.BULK_SELLING.get();
        MarketConfig.BULK_SELLING.set(false);
        try {
            helper.assertValueEqual(MarketSync.shipment(f.player, request).result(), Result.SELL_DISABLED, "refused whole");
            helper.assertValueEqual(f.count(Items.IRON_INGOT), 2L, "nothing sold");
            helper.assertFalse(MarketSync.catalogFor(f.player).bulkSelling(), "the screen is told, and greys out Sell all");
            // The screen sells only through the bin, so a single sale from it is refused too.
            helper.assertValueEqual(MarketSync.trade(f.player, new MarketPayloads.TradeRequest(false, key(Items.IRON_INGOT), 2, 0)).result(),
                    Result.SELL_DISABLED, "a sale from the screen");
            helper.assertValueEqual(f.count(Items.IRON_INGOT), 2L, "nothing sold from the screen either");
        } finally {
            MarketConfig.BULK_SELLING.set(before);
        }
        helper.succeed();
    }

    // ---- Loading the stock fields ------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void unlimitedStockIsTheOldNameOfStockPolicy(GameTestHelper helper) {
        MarketCatalog.Loaded loaded = loadOne("""
                { "defaults": { "unlimited_stock": true },
                  "entries": [
                    { "item": "minecraft:stone", "base_price": 1 },
                    { "item": "minecraft:dirt", "base_price": 1, "unlimited_stock": false },
                    { "item": "minecraft:sand", "base_price": 1, "stock_policy": "player_supplied" },
                    { "item": "minecraft:gravel", "base_price": 1, "stock_policy": "player_supplied", "unlimited_stock": true } ] }""");
        helper.assertValueEqual(loaded.entries().get(Items.STONE).stock().policy(), StockPolicy.UNLIMITED, "true from the defaults");
        helper.assertValueEqual(loaded.entries().get(Items.DIRT).stock().policy(), StockPolicy.FINITE, "false in the entry wins");
        helper.assertValueEqual(loaded.entries().get(Items.SAND).stock().policy(), StockPolicy.PLAYER_SUPPLIED,
                "the new name in the entry beats the old in the defaults");
        helper.assertValueEqual(loaded.entries().get(Items.GRAVEL).stock().policy(), StockPolicy.PLAYER_SUPPLIED, "both set: stock_policy wins");
        helper.assertTrue(loaded.problems().stream().anyMatch(p -> !p.skipped() && p.message().contains("unlimited_stock is ignored")),
                "and that's warned about: " + loaded.problems());
        helper.assertTrue(loaded.sources().get(Items.STONE).containsKey("stock_policy")
                && !loaded.sources().get(Items.STONE).containsKey("unlimited_stock"), "recorded under the new name");
        ItemClasses.Loaded classes = ItemClasses.parse(Map.of(rl("old_style"), JsonParser.parseString("{ \"unlimited_stock\": true }")));
        helper.assertTrue(classes.classes().get(rl("old_style")).values().get("stock_policy").getAsString().equals("unlimited"),
                "a class may use the old name");
        helper.assertTrue(ItemClasses.get(builtIn("common_resource")).orElseThrow().sets("stock_policy"), "the built-in classes use the new one");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void stockFieldsAreCheckedTogether(GameTestHelper helper) {
        MarketCatalog.Loaded loaded = loadOne("""
                { "entries": [
                    { "item": "minecraft:stone", "base_price": 1, "max_stock": 5, "start_stock": 10 },
                    { "item": "minecraft:dirt", "base_price": 1, "max_stock": 5, "min_stock": 6 },
                    { "item": "minecraft:sand", "base_price": 1, "max_stock": 5, "target_stock": 6, "restock": 1 },
                    { "item": "minecraft:gravel", "base_price": 1, "max_stock": 5, "min_stock": 6, "stock_policy": "player_supplied" },
                    { "item": "minecraft:clay_ball", "base_price": 1, "max_stock": 5, "start_stock": 10, "stock_policy": "unlimited" },
                    { "item": "minecraft:flint", "base_price": 1, "stock_policy": "everywhere" },
                    { "item": "minecraft:glass", "base_price": 1, "overflow": "destroy", "max_stock": -1 } ] }""");
        for (var item : List.of(Items.STONE, Items.DIRT, Items.SAND, Items.FLINT)) {
            helper.assertTrue(!loaded.entries().containsKey(item), key(item) + " is refused");
        }
        for (String expected : List.of("start_stock (10) must be no more than max_stock (5)", "min_stock (6)", "target_stock (6)",
                "stock_policy must be one of finite, player_supplied, unlimited")) {
            helper.assertTrue(loaded.problems().stream().anyMatch(p -> p.message().contains(expected)), "says " + expected);
        }
        helper.assertTrue(loaded.entries().containsKey(Items.GRAVEL), "min_stock doesn't apply to player-supplied stock");
        helper.assertTrue(loaded.entries().containsKey(Items.CLAY_BALL), "nor any limit to unlimited stock");
        helper.assertTrue(loaded.entries().get(Items.GLASS).stock().maxStock().isEmpty(), "-1 is no limit");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void everyFieldRoundTripsThroughJson(GameTestHelper helper) {
        JsonObject json = JsonParser.parseString("""
                { "item": "minecraft:emerald", "class": "rare_resource", "base_price": 77, "markup": 0.9, "sell_fee": 0.1,
                  "can_sell": false, "can_buy": true, "stock_policy": "finite", "start_stock": 3, "min_stock": 2, "max_stock": 40,
                  "overflow": "destroy", "target_stock": 30, "restock": 4, "dynamic": false, "min_buy_markup": 0.2,
                  "pricing": { "provider": "stock_based", "elasticity": 0.8 }, "min_price": 1, "max_price": 500,
                  "sell_impact": 0.01, "buy_impact": 0.01, "recovery": 0.3, "floor": 0.5, "ceiling": 2 }""").getAsJsonObject();
        for (Fields.Field field : Fields.ALL) {
            helper.assertTrue(json.has(field.name()), "the test sets " + field.name());
        }
        CatalogEntry entry = MarketCatalog.decode(json).result().orElseThrow();
        helper.assertValueEqual(MarketCatalog.decode(CatalogJson.toJson(entry)).result(), Optional.of(entry), "JSON round trip");
        helper.assertValueEqual(entry.stock(), new StockRules(StockPolicy.FINITE, 3, 2, OptionalLong.of(40), OptionalLong.of(30), 4,
                Overflow.DESTROY), "the stock fields");
        for (String field : Fields.classFields()) {
            helper.assertTrue(!field.equals("base_price") && !field.equals("class"), field + " is set per item, not by a class");
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theStockFieldsCanBeSetInGame(GameTestHelper helper) {
        String iron = "minecraft:iron_ingot";
        try {
            for (String command : List.of("stock_policy player_supplied", "max_stock 99", "overflow destroy", "restock 3",
                    "target_stock 50", "min_stock 1")) {
                List<String> output = runCommand(helper, "market admin set " + iron + " " + command);
                helper.assertTrue(output.get(0).startsWith("Set "), command + ": " + output);
            }
            CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
            helper.assertValueEqual(entry.stock(), new StockRules(StockPolicy.PLAYER_SUPPLIED, 0, 1, OptionalLong.of(99),
                    OptionalLong.of(50), 3, Overflow.DESTROY), "every field applied");
            List<String> info = runCommand(helper, "market admin info " + iron);
            helper.assertTrue(info.contains("  stock_policy = player_supplied [item edit]"), "info names it: " + info);
            helper.assertTrue(info.stream().anyMatch(line -> line.startsWith("  Stock: ") && line.contains("player_supplied")),
                    "and the stock: " + info);
            runCommand(helper, "market admin set " + iron + " unlimited_stock true");
            helper.assertTrue(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().unlimitedStock(), "the old name still sets it");
            helper.assertTrue(runCommand(helper, "market admin set " + iron + " stock_policy nowhere").get(0).startsWith("Not changed"),
                    "a wrong policy is refused");
        } finally {
            runCommand(helper, "market admin revert " + iron);
        }
        helper.succeed();
    }

    // ---- Server config defaults --------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void theServerConfigGivesTheDefaults(GameTestHelper helper) {
        if (!MarketConfig.SPEC.isLoaded()) {
            helper.succeed();
            return;
        }
        var server = helper.getLevel().getServer();
        double markup = MarketConfig.MARKUP.get();
        StockPolicy policy = MarketConfig.STOCK_POLICY.get();
        String defaultClass = MarketConfig.DEFAULT_CLASS.get();
        try {
            MarketConfig.MARKUP.set(0.75);
            MarketConfig.STOCK_POLICY.set(StockPolicy.PLAYER_SUPPLIED);
            MarketConfig.DEFAULT_CLASS.set("rare_resource");
            MarketModule.configChanged(server);
            CatalogEntry plain = seed(Items.EMERALD, 10, null);
            helper.assertValueEqual(plain.stock().policy(), StockPolicy.PLAYER_SUPPLIED, "the default policy");
            helper.assertValueEqual(plain.itemClass(), Optional.of(builtIn("rare_resource")), "the default class");
            helper.assertValueEqual(plain.markup(), 1.0, "the class beats the config's markup");
            MarketConfig.DEFAULT_CLASS.set("");
            MarketModule.configChanged(server);
            helper.assertValueEqual(seed(Items.EMERALD, 10, null).markup(), 0.75, "the config's markup");
            helper.assertValueEqual(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().stock().policy(), StockPolicy.PLAYER_SUPPLIED,
                    "a listed item without its own policy follows at once");
            List<String> info = runCommand(helper, "market admin info minecraft:iron_ingot");
            helper.assertTrue(info.contains("  stock_policy = player_supplied [server config]"), "info says where it's from: " + info);
        } finally {
            MarketConfig.MARKUP.set(markup);
            MarketConfig.STOCK_POLICY.set(policy);
            MarketConfig.DEFAULT_CLASS.set(defaultClass);
            MarketModule.configChanged(server);
        }
        helper.succeed();
    }
}
