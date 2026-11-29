package variableeconomy.market.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.data.MarketBackup;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.io.CatalogImport;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.stock.StockPolicy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/**
 * A world saved by market 0.6.2 opens with everything it had. The files under {@code world_0_6_2/} were written by the
 * released 0.6.2 on a real server: stock set by command, item edits (diamond's markup, emerald listed at 100, wheat's
 * sell fee, cobblestone made unlimited with the old {@code unlimited_stock}, gold taken off), a tag rule on
 * {@code #minecraft:logs}, six trades by one player, a backup and a spreadsheet export. The numbers below are what that
 * server's API quoted just before it stopped.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class UpgradeTests {
    private UpgradeTests() {
    }

    private static final String FOLDER = "/variable_economy_market_tests/world_0_6_2/";
    private static final UUID TRADER = UUID.fromString("0c0ffee0-0000-4000-8000-000000000001");

    private static InputStream open(String name) {
        InputStream in = UpgradeTests.class.getResourceAsStream(FOLDER + name);
        if (in == null) {
            throw new IllegalStateException("missing test file " + name);
        }
        return in;
    }

    /** A saved-data file's {@code data} compound, as the game reads it. */
    private static CompoundTag savedData(String name) {
        try (InputStream in = open(name)) {
            return NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()).getCompound("data");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String text(String name) {
        try (InputStream in = open(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.withDefaultNamespace(path);
    }

    @GameTest(template = EMPTY)
    public static void aWorldFromTheLastReleaseKeepsItsStockAndPrices(GameTestHelper helper) {
        HolderLookup.Provider registries = helper.getLevel().registryAccess();
        MarketStockData market = MarketStockData.fromTag(savedData("variable_economy_market.dat"), registries);

        helper.assertValueEqual(market.getStock(id("iron_ingot")), 1108L, "iron: 500 set, 640 sold, 32 bought");
        helper.assertValueEqual(market.getStock(id("diamond")), 17L, "diamond: 20 set, 3 bought");
        helper.assertValueEqual(market.getStock(id("emerald")), 35L, "emerald: 40 set, 5 bought");

        // Each factor becomes the price_factor provider's state, with the same value.
        MarketStockData.StoredPrice iron = market.price(id("iron_ingot")).orElseThrow();
        helper.assertValueEqual(iron.provider(), Providers.PRICE_FACTOR.info().id(), "the old factor is price_factor's");
        helper.assertTrue(Math.abs(iron.state().get("s", 1.0) - 0.737798870) < 1e-9, "iron's factor: " + iron.state());
        helper.assertTrue(Math.abs(market.price(id("diamond")).orElseThrow().state().get("s", 1.0) - 1.015075125) < 1e-9,
                "diamond's factor");

        // Priced from the built-in prices (the ones that server had), iron quotes exactly what 0.6.2 quoted.
        CatalogEntry entry = defaultPrices().entries().get(Items.IRON_INGOT);
        PricingEngine.Priced priced = PricingEngine.simulated(entry, iron.state(), OptionalLong.of(1108));
        helper.assertValueEqual(PricingEngine.sell(priced, 64).total(), 1487L, "64 sold");
        helper.assertValueEqual(PricingEngine.sell(priced, 640).total(), 12933L, "640 sold");
        helper.assertValueEqual(PricingEngine.buy(priced, 64).total(), 2150L, "64 bought");

        // The money counts and the price history carry over.
        MarketStockData.Totals totals = market.totals();
        helper.assertValueEqual(totals.paidOut(), 18_121L, "paid to sellers");
        helper.assertValueEqual(totals.collected(), 4_840L, "paid by buyers");
        helper.assertValueEqual(totals.unitsSold(), 832L, "units sold");
        helper.assertValueEqual(totals.unitsBought(), 40L, "units bought");
        helper.assertValueEqual(market.totals(id("iron_ingot")).paidOut(), 17_530L, "iron's own count");
        helper.assertTrue(market.history(id("iron_ingot")).size() > 0, "iron's price history");

        // Saved again in today's format and read back, nothing changes.
        MarketStockData again = MarketStockData.fromTag(market.save(new CompoundTag(), registries), registries);
        helper.assertValueEqual(Map.copyOf(again.view()), Map.copyOf(market.view()), "stock after a save");
        helper.assertValueEqual(Map.copyOf(again.pricesView()), Map.copyOf(market.pricesView()), "prices after a save");
        helper.assertValueEqual(again.totals(), market.totals(), "totals after a save");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aWorldFromTheLastReleaseKeepsItsEditsAndTrades(GameTestHelper helper) {
        HolderLookup.Provider registries = helper.getLevel().registryAccess();
        MarketOverrides.Snapshot edits = MarketOverrides.fromTag(savedData("variable_economy_overrides.dat"), registries).snapshot();

        helper.assertValueEqual(edits.items().get(id("diamond")), JsonParser.parseString("{\"markup\":0.8}"), "diamond's edit");
        helper.assertValueEqual(edits.items().get(id("emerald")), JsonParser.parseString("{\"base_price\":100}"), "emerald listed");
        helper.assertValueEqual(edits.items().get(id("wheat")), JsonParser.parseString("{\"sell_fee\":0.1}"), "wheat's edit");
        helper.assertTrue(edits.items().get(id("gold_ingot")).has("removed"), "gold is still off the market");
        helper.assertValueEqual(edits.tags().size(), 1, "one tag rule");
        helper.assertValueEqual(edits.tags().get(0).tag(), ResourceLocation.withDefaultNamespace("logs"), "the logs rule");
        helper.assertValueEqual(edits.tags().get(0).patch(), JsonParser.parseString("{\"base_price\":4,\"sell_fee\":0.05}"),
                "its fields");
        helper.assertTrue(edits.classes().isEmpty(), "0.6.2 had no class edits");

        // The old unlimited_stock edit still makes cobblestone unlimited.
        JsonObject cobblestone = edits.items().get(id("cobblestone"));
        CatalogEntry edited = applyPatch(defaultPrices().entries().get(Items.COBBLESTONE), cobblestone);
        helper.assertValueEqual(edited.stock().policy(), StockPolicy.UNLIMITED, "unlimited_stock: true is unlimited");

        // The player's trade history, newest first.
        List<TradeHistory.Trade> trades = TradeHistory.fromTag(savedData("variable_economy_trades.dat"), registries).recent(TRADER);
        helper.assertValueEqual(trades.size(), 6, "six trades");
        helper.assertValueEqual(trades.stream().mapToLong(TradeHistory.Trade::total).sum(), 17530L + 2779 + 480 + 1011 + 111 + 1050,
                "their totals");
        helper.assertTrue(trades.stream().anyMatch(t -> t.item().equals(id("iron_ingot")) && !t.buy() && t.quantity() == 640),
                "the iron sale");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aBackupFromTheLastReleaseRestores(GameTestHelper helper) {
        MarketBackup.ParseResult parsed = MarketBackup.parse(JsonParser.parseString(text("backup.json")));
        helper.assertValueEqual(parsed.problems(), List.of(), "a 0.6.2 backup reads without problems");
        MarketBackup.Contents contents = parsed.contents().orElseThrow();
        helper.assertValueEqual(contents.stock().get(id("iron_ingot")), 1108L, "its stock");
        helper.assertTrue(Math.abs(contents.prices().get(id("iron_ingot")).state().get("s", 1.0) - 0.737798870) < 1e-9,
                "its factor, as price_factor's state");
        helper.assertValueEqual(contents.edits().items().get(id("diamond")), JsonParser.parseString("{\"markup\":0.8}"), "its edits");

        // Restoring everything into a fresh market gives the world's own state.
        MarketStockData target = new MarketStockData();
        MarketOverrides edits = new MarketOverrides();
        MarketBackup.apply(contents, MarketBackup.Part.ALL, target, edits, contents.gameTime());
        MarketStockData world = MarketStockData.fromTag(savedData("variable_economy_market.dat"), helper.getLevel().registryAccess());
        for (String item : List.of("iron_ingot", "diamond", "emerald", "oak_log")) {
            helper.assertValueEqual(target.getStock(id(item)), world.getStock(id(item)), item + "'s stock");
            helper.assertValueEqual(target.price(id(item)).map(p -> p.state()), world.price(id(item)).map(p -> p.state()),
                    item + "'s price");
        }
        helper.assertValueEqual(edits.snapshot().tags(), contents.edits().tags(), "the tag rule");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aSpreadsheetFromTheLastReleaseImports(GameTestHelper helper) {
        CatalogImport.Report report = CatalogImport.analyze(text("items.csv"));
        helper.assertValueEqual(report.rejected(), List.of(), "every row of a 0.6.2 export is accepted");
        Map<Item, CatalogEntry> builtIn = defaultPrices().entries();
        // Rows whose item the world hadn't edited give exactly the built-in entry.
        Set<Item> edited = Set.of(Items.DIAMOND, Items.EMERALD, Items.WHEAT, Items.COBBLESTONE, Items.GOLD_INGOT);
        int compared = 0;
        for (CatalogEntry entry : report.decoded()) {
            if (edited.contains(entry.item()) || entry.item().builtInRegistryHolder().is(net.minecraft.tags.ItemTags.LOGS)) {
                continue;
            }
            helper.assertValueEqual(entry, builtIn.get(entry.item()), "the row for " + entry.itemId());
            compared++;
        }
        helper.assertTrue(compared >= 20, "enough rows compared: " + compared);
        CatalogEntry oak = report.decoded().stream().filter(e -> e.item() == Items.OAK_LOG).findFirst().orElseThrow();
        helper.assertValueEqual(oak.sellFee(), 0.05, "the tag rule's sell fee, as exported");
        CatalogEntry cobblestone = report.decoded().stream().filter(e -> e.item() == Items.COBBLESTONE).findFirst().orElseThrow();
        helper.assertValueEqual(cobblestone.stock().policy(), StockPolicy.UNLIMITED, "the unlimited_stock column");
        helper.succeed();
    }

    /** An entry with an item edit's fields applied, as the catalog applies them. */
    private static CatalogEntry applyPatch(CatalogEntry entry, JsonObject patch) {
        JsonObject json = variableeconomy.market.catalog.CatalogJson.toJson(entry);
        patch.entrySet().forEach(e -> json.add(e.getKey(), e.getValue()));
        return variableeconomy.market.catalog.MarketCatalog.decode(json).result().orElseThrow();
    }
}
