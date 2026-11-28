package variableeconomy.market.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.core.data.AuditLog;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.CatalogJson;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.io.ConfigExport;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.service.admin.AdminViews.AdminResult;
import variableeconomy.market.service.admin.AdminViews.ReloadSummary;
import variableeconomy.market.service.admin.AdminViews.StockFilter;
import variableeconomy.market.service.admin.AdminViews.StockView;
import variableeconomy.market.service.admin.MarketAdmin;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/**
 * The administrator's tools: the server config in game, stock commands, the reload summary, the configuration
 * export, and the views behind {@code info}, {@code class info} and {@code pricing}.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AdminToolTests {
    private AdminToolTests() {
    }

    private static CommandSourceStack console(GameTestHelper helper) {
        return helper.getLevel().getServer().createCommandSourceStack().withPermission(4);
    }

    /** Whether {@code command} parses in full for a source at this permission level. */
    private static boolean allowedAt(GameTestHelper helper, int level, String command) {
        MinecraftServer server = helper.getLevel().getServer();
        var parsed = server.getCommands().getDispatcher().parse(command, server.createCommandSourceStack().withPermission(level));
        return parsed.getExceptions().isEmpty() && parsed.getReader().getRemainingLength() == 0
                && !parsed.getContext().getNodes().isEmpty();
    }

    private static Path configFile() {
        return FMLPaths.CONFIGDIR.get().resolve(MarketConfig.FILE);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new net.minecraft.gametest.framework.GameTestAssertException("can't read " + file + ": " + e);
        }
    }

    private static int auditCount(GameTestHelper helper, String action) {
        Path file = AuditLog.file(helper.getLevel().getServer());
        return (int) AuditLog.recent(file, 100_000).stream().filter(entry -> entry.get("action").getAsString().equals(action)).count();
    }

    // ---- Server config ----------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void configSetAppliesAtOnceAndSavesTheFile(GameTestHelper helper) {
        int before = MarketSettings.maxQuantityPerRequest();
        int changed = before + 1;
        int audits = auditCount(helper, "config");
        try {
            AdminResult result = MarketAdmin.setConfig(console(helper), "max_quantity_per_request", String.valueOf(changed));
            helper.assertTrue(result.ok(), "set: " + result);
            helper.assertValueEqual(MarketSettings.maxQuantityPerRequest(), changed, "the market uses the new value at once");
            helper.assertTrue(read(configFile()).contains("max_quantity_per_request = " + changed), "saved to the file");
            helper.assertValueEqual(MarketAdmin.option("max_quantity_per_request").orElseThrow().value(), String.valueOf(changed),
                    "the view shows it");
            helper.assertTrue(MarketAdmin.option("max_quantity_per_request").orElseThrow().changed(), "marked as changed");
            helper.assertValueEqual(auditCount(helper, "config"), audits + 1, "one audit line");
        } finally {
            MarketAdmin.setConfig(console(helper), "max_quantity_per_request", String.valueOf(before));
        }
        helper.assertValueEqual(MarketSettings.maxQuantityPerRequest(), before, "put back");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void configRefusesBadValuesAndChangesNothing(GameTestHelper helper) {
        String file = read(configFile());
        double floor = MarketConfig.floor();
        int audits = auditCount(helper, "config");
        for (String[] bad : new String[][]{
                {"pricing.floor", "5"}, {"pricing.floor", "cheap"}, {"pricing.floor", "NaN"}, {"access_mode", "SOMETIMES"},
                {"defaults.can_sell", "maybe"}, {"no.such_option", "1"}, {"pricing.provider", "nowhere"},
                {"defaults.default_class", "no_such_class"}, {"browse.categories", "building_blocks,Not A Tag!"},
                {"browse.creative_tab_fallback", "tools_and_equipment"},
                {"pricing.floor", String.valueOf(MarketAdmin.option("pricing.floor").orElseThrow().value())}}) {
            AdminResult result = MarketAdmin.setConfig(console(helper), bad[0], bad[1]);
            helper.assertTrue(!result.ok(), bad[0] + " = " + bad[1] + " is refused: " + result);
        }
        helper.assertValueEqual(MarketConfig.floor(), floor, "nothing changed");
        helper.assertValueEqual(read(configFile()), file, "the file is untouched");
        helper.assertValueEqual(auditCount(helper, "config"), audits, "nothing logged");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void configListsAndResets(GameTestHelper helper) {
        List<String> before = List.copyOf(MarketConfig.get(MarketConfig.CATEGORIES));
        try {
            helper.assertTrue(MarketAdmin.setConfig(console(helper), "browse.categories", "building_blocks, c:ores").ok(), "a list");
            helper.assertValueEqual(MarketSettings.categories(), List.of("building_blocks", "c:ores"), "comma-separated");
            helper.assertTrue(MarketAdmin.setConfig(console(helper), "browse.categories", "[]").ok(), "an empty list");
            helper.assertValueEqual(MarketSettings.categories(), List.of(), "[] is empty");
            helper.assertTrue(MarketAdmin.resetConfig(console(helper), "browse.categories").ok(), "reset");
            helper.assertValueEqual(MarketSettings.categories(), MarketConfig.DEFAULT_CATEGORIES, "back to the default");
            helper.assertTrue(!MarketAdmin.option("browse.categories").orElseThrow().changed(), "not marked as changed");
        } finally {
            MarketAdmin.setConfig(console(helper), "browse.categories", before.isEmpty() ? "[]" : String.join(",", before));
        }
        helper.assertValueEqual(MarketAdmin.config().size(), MarketConfig.OPTIONS.size(), "every option is listed");
        List<String> listed = runCommand(helper, "market admin config");
        helper.assertTrue(listed.stream().anyMatch(line -> line.startsWith("  pricing.floor = ")), "the command lists them: " + listed);
        List<String> one = runCommand(helper, "market admin config stock.overflow");
        helper.assertTrue(one.size() == 4 && one.get(2).contains("REFUSE, DESTROY"), "one option with its choices: " + one);
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void changingTheConfigNeedsLevelFour(GameTestHelper helper) {
        helper.assertTrue(allowedAt(helper, 2, "market admin config"), "level 2 views");
        helper.assertTrue(allowedAt(helper, 2, "market admin config pricing.floor"), "level 2 views one option");
        helper.assertTrue(!allowedAt(helper, 2, "market admin config set pricing.floor 0.3"), "level 2 can't set");
        helper.assertTrue(!allowedAt(helper, 2, "market admin config reset pricing.floor"), "level 2 can't reset");
        helper.assertTrue(!allowedAt(helper, 2, "market admin export config"), "level 2 can't export");
        helper.assertTrue(allowedAt(helper, 4, "market admin config set pricing.floor 0.3"), "level 4 can set");
        helper.assertTrue(allowedAt(helper, 2, "market admin stocks low 2") && allowedAt(helper, 2, "market admin addstock minecraft:iron_ingot 3"),
                "stock commands are level 2, as setstock is");
        helper.succeed();
    }

    // ---- Stock ------------------------------------------------------------------------------------------------

    /** Iron at fixed prices with these stock rules. */
    private static CatalogEntry iron(StockPolicy policy, long min, OptionalLong max, OptionalLong target, long restock) {
        CatalogEntry entry = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        return entry.withPricing(entry.sellFee(), false, entry.minBuyMarkup(), entry.overrides())
                .withStock(new StockRules(policy, 0, min, max, target, restock, Overflow.REFUSE));
    }

    @GameTest(template = EMPTY)
    public static void addAndTakeStockWithinBounds(GameTestHelper helper) {
        MarketStockData market = MarketStockData.get(helper.getLevel().getServer());
        ResourceLocation id = key(Items.IRON_INGOT);
        long stock = market.getStock(id);
        MarketStockData.Totals totals = market.totals();
        int adds = auditCount(helper, "addstock");
        int takes = auditCount(helper, "takestock");
        withEntry(iron(StockPolicy.FINITE, 2, OptionalLong.of(10), OptionalLong.empty(), 0), () -> {
            try {
                helper.assertTrue(MarketAdmin.setStock(console(helper), Items.IRON_INGOT, 5).ok(), "set");
                AdminResult add = MarketAdmin.addStock(console(helper), Items.IRON_INGOT, 3);
                helper.assertTrue(add.ok() && add.warnings().isEmpty() && market.getStock(id) == 8, "added: " + add);
                AdminResult over = MarketAdmin.addStock(console(helper), Items.IRON_INGOT, 5);
                helper.assertTrue(over.ok() && market.getStock(id) == 13 && over.warnings().get(0).contains("max_stock 10"),
                        "above max_stock is allowed with a warning: " + over);
                AdminResult tooMany = MarketAdmin.addStock(console(helper), Items.IRON_INGOT, -20);
                helper.assertTrue(!tooMany.ok() && market.getStock(id) == 13, "can't take below 0: " + tooMany);
                AdminResult under = MarketAdmin.addStock(console(helper), Items.IRON_INGOT, -12);
                helper.assertTrue(under.ok() && market.getStock(id) == 1 && under.warnings().get(0).contains("min_stock 2"),
                        "below min_stock is allowed with a warning: " + under);
                market.setStock(id, Long.MAX_VALUE - 1);
                helper.assertTrue(!MarketAdmin.addStock(console(helper), Items.IRON_INGOT, 5).ok() && market.getStock(id) == Long.MAX_VALUE - 1,
                        "past a long is refused");
            } finally {
                market.setStock(id, stock);
            }
        });
        withEntry(iron(StockPolicy.UNLIMITED, 0, OptionalLong.empty(), OptionalLong.empty(), 0), () -> {
            helper.assertTrue(!MarketAdmin.addStock(console(helper), Items.IRON_INGOT, 1).ok(), "unlimited is refused");
            helper.assertTrue(!MarketAdmin.setStock(console(helper), Items.IRON_INGOT, 1).ok(), "setstock too");
        });
        helper.assertTrue(!MarketAdmin.addStock(console(helper), Items.BEDROCK, 1).ok(), "unlisted is refused");
        helper.assertValueEqual(market.getStock(id), stock, "put back");
        helper.assertValueEqual(auditCount(helper, "addstock") - adds, 2, "each add logged once");
        helper.assertValueEqual(auditCount(helper, "takestock") - takes, 1, "each take logged once");
        MarketStockData.Totals after = market.totals();
        helper.assertTrue(after.paidOut() == totals.paidOut() && after.collected() == totals.collected(), "no money moved");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aStockChangeAddsAChartPoint(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        MarketStockData market = MarketStockData.get(server);
        ResourceLocation id = key(Items.IRON_INGOT);
        long stock = market.getStock(id);
        CatalogEntry live = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        CatalogEntry stockPriced = live.withPricingProvider(new PricingSpec(Providers.STOCK_BASED.id(), new JsonObject()), live.minPrice(),
                live.maxPrice()).withStock(new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE));
        withEntry(stockPriced, () -> {
            try {
                helper.assertTrue(MarketAdmin.setStock(console(helper), Items.IRON_INGOT, 3).ok(), "set");
                long now = MarketStockData.now(server);
                MarketStockData.History history = market.history(id);
                int last = history.size() - 1;
                double charges = PricingEngine.unitCharges(PricingEngine.at(market, MarketActivity.get(server), stockPriced, now)).doubleValue();
                helper.assertTrue(last >= 0 && history.ticks()[last] == now && history.charges()[last] == charges,
                        "the chart has a point now at the new price " + charges);
            } finally {
                market.setStock(id, stock);
            }
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void restockRunsOneStep(GameTestHelper helper) {
        MarketStockData market = MarketStockData.get(helper.getLevel().getServer());
        ResourceLocation id = key(Items.IRON_INGOT);
        long stock = market.getStock(id);
        withEntry(iron(StockPolicy.FINITE, 0, OptionalLong.empty(), OptionalLong.of(50), 7), () -> {
            try {
                market.setStock(id, 40);
                helper.assertTrue(MarketAdmin.restock(console(helper), Items.IRON_INGOT).ok() && market.getStock(id) == 47, "one step of 7");
                helper.assertTrue(MarketAdmin.restock(console(helper), Items.IRON_INGOT).ok() && market.getStock(id) == 50, "up to the target");
                AdminResult full = MarketAdmin.restock(console(helper), Items.IRON_INGOT);
                helper.assertTrue(!full.ok() && full.message().contains("target_stock 50") && market.getStock(id) == 50, "at the target: " + full);
                StockView view = MarketAdmin.stock(helper.getLevel().getServer(), Items.IRON_INGOT).orElseThrow();
                helper.assertTrue(view.restocks() && view.ticksToRestock() > 0 && view.ticksToRestock() <= MarketSettings.intervalTicks(),
                        "the view says when it next restocks: " + view);
            } finally {
                market.setStock(id, stock);
            }
        });
        withEntry(iron(StockPolicy.PLAYER_SUPPLIED, 0, OptionalLong.empty(), OptionalLong.of(50), 7), () -> {
            AdminResult refused = MarketAdmin.restock(console(helper), Items.IRON_INGOT);
            helper.assertTrue(!refused.ok() && refused.message().contains("player_supplied"), "says why: " + refused);
        });
        helper.assertValueEqual(market.getStock(id), stock, "put back");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void stocksListsEmptyLowAndFull(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        MarketStockData market = MarketStockData.get(server);
        CatalogEntry template = MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow();
        Map<Item, Long> stocks = new LinkedHashMap<>();
        Map<Item, CatalogEntry> entries = new LinkedHashMap<>();
        Item[] items = {Items.IRON_INGOT, Items.GOLD_INGOT, Items.COPPER_INGOT, Items.DIAMOND, Items.EMERALD};
        StockRules[] rules = {
                new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE),
                new StockRules(StockPolicy.FINITE, 0, 5, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE),
                new StockRules(StockPolicy.PLAYER_SUPPLIED, 0, 0, OptionalLong.of(20), OptionalLong.empty(), 0, Overflow.REFUSE),
                new StockRules(StockPolicy.UNLIMITED, 0, 0, OptionalLong.empty(), OptionalLong.empty(), 0, Overflow.REFUSE),
                new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.empty(), OptionalLong.of(100), 1, Overflow.REFUSE)};
        long[] set = {0, 3, 20, 0, 9};
        for (int i = 0; i < items.length; i++) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(items[i]);
            entries.put(items[i], new CatalogEntry(items[i], id, template.basePrice(), template.markup(), template.canSell(), template.canBuy(),
                    template.sellFee(), false, template.minBuyMarkup(), template.overrides(), rules[i], template.itemClass()));
            stocks.put(items[i], market.getStock(id));
        }
        Map<Item, CatalogEntry> previous = MarketCatalog.INSTANCE.replaceForTesting(entries);
        try {
            for (int i = 0; i < items.length; i++) {
                market.setStock(BuiltInRegistries.ITEM.getKey(items[i]), set[i]);
            }
            helper.assertValueEqual(MarketAdmin.stocks(server, StockFilter.EMPTY).stream().map(StockView::item).toList(),
                    List.of(key(Items.IRON_INGOT)), "empty (unlimited items never are)");
            helper.assertValueEqual(MarketAdmin.stocks(server, StockFilter.LOW).stream().map(StockView::item).toList(),
                    List.of(key(Items.EMERALD), key(Items.GOLD_INGOT)), "below min_stock, or under a tenth of target_stock; by ID");
            helper.assertValueEqual(MarketAdmin.stocks(server, StockFilter.FULL).stream().map(StockView::item).toList(),
                    List.of(key(Items.COPPER_INGOT)), "at max_stock");
            List<String> lines = runCommand(helper, "market admin stocks low");
            helper.assertTrue(lines.size() == 3 && lines.get(1).startsWith("  minecraft:emerald: 9"), "the command: " + lines);
        } finally {
            MarketCatalog.INSTANCE.replaceForTesting(previous);
            stocks.forEach((item, stock) -> market.setStock(BuiltInRegistries.ITEM.getKey(item), stock));
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void stockCommandShowsTheFullPicture(GameTestHelper helper) {
        withEntry(iron(StockPolicy.FINITE, 2, OptionalLong.of(64), OptionalLong.of(40), 4), () -> {
            List<String> lines = runCommand(helper, "market admin stock minecraft:iron_ingot");
            helper.assertTrue(lines.get(0).startsWith("minecraft:iron_ingot: stock policy finite ["), "policy and its layer: " + lines);
            helper.assertTrue(lines.get(2).equals("  min_stock 2, max_stock 64, overflow refuse, target_stock 40, restock 4"), "settings: " + lines);
            helper.assertTrue(lines.get(3).startsWith("  Next restocking step in "), "restocking: " + lines);
            helper.assertTrue(lines.get(4).startsWith("  Last 4 h: "), "activity: " + lines);
        });
        helper.succeed();
    }

    // ---- Reload -----------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void reloadSaysWhatChanged(GameTestHelper helper) {
        MarketAdmin.catalogChanged();
        Map<Item, CatalogEntry> live = new LinkedHashMap<>();
        MarketCatalog.INSTANCE.entries().forEach(entry -> live.put(entry.item(), entry));
        Map<Item, CatalogEntry> changed = new LinkedHashMap<>(live);
        CatalogEntry iron = live.get(Items.IRON_INGOT);
        changed.put(Items.IRON_INGOT, new CatalogEntry(iron.item(), iron.itemId(), iron.basePrice() + 1, iron.markup(), iron.canSell(),
                iron.canBuy(), iron.sellFee(), iron.dynamic(), iron.minBuyMarkup(), iron.overrides(), iron.stock(), iron.itemClass())
                .withPricingProvider(iron.pricing(), iron.minPrice(), iron.maxPrice()));
        CatalogEntry oak = live.get(Items.OAK_LOG);
        changed.put(Items.OAK_LOG, oak.withStock(oak.stock().withPolicy(oak.stock().unlimited() ? StockPolicy.FINITE : StockPolicy.UNLIMITED)));
        CatalogEntry diamond = live.get(Items.DIAMOND);
        changed.remove(Items.DIAMOND);
        changed.put(Items.BEDROCK, new CatalogEntry(Items.BEDROCK, key(Items.BEDROCK), 5, 0.5, true, true, 0.0, true, java.util.Optional.empty(),
                CatalogEntry.Overrides.NONE, iron.stock(), java.util.Optional.empty()));
        Map<Item, CatalogEntry> previous = MarketCatalog.INSTANCE.replaceForTesting(changed);
        ReloadSummary summary;
        try {
            summary = MarketAdmin.catalogChanged();
        } finally {
            MarketCatalog.INSTANCE.replaceForTesting(previous);
            MarketAdmin.catalogChanged();
        }
        helper.assertTrue(!summary.first() && summary.changedAnything(), "compared with the catalog before");
        helper.assertValueEqual(summary.added(), List.of(key(Items.BEDROCK)), "newly listed");
        helper.assertValueEqual(summary.removed(), List.of(key(Items.DIAMOND)), "no longer listed " + diamond.itemId());
        helper.assertValueEqual(summary.priceChanged(), List.of(key(Items.IRON_INGOT)), "base price");
        helper.assertValueEqual(summary.policyChanged(), List.of(key(Items.OAK_LOG)), "stock policy");
        helper.assertTrue(summary.describe().stream().anyMatch(line -> line.equals("Base price changed: 1 (minecraft:iron_ingot)")),
                "described: " + summary.describe());
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void reloadKeepsStockStateAndHistory(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        MarketStockData market = MarketStockData.get(server);
        ResourceLocation id = key(Items.IRON_INGOT);
        long stock = market.getStock(id);
        try {
            market.setStock(id, 123);
            var state = market.price(id);
            int points = market.history(id) == null ? 0 : market.history(id).size();
            List<String> lines = runCommand(helper, "market admin reload");
            helper.assertTrue(lines.get(0).startsWith("Reloaded market catalog: ") && lines.size() >= 2, "a summary: " + lines);
            helper.assertValueEqual(market.getStock(id), 123L, "stock kept");
            helper.assertValueEqual(market.price(id), state, "pricing state kept");
            helper.assertValueEqual(market.history(id) == null ? 0 : market.history(id).size(), points, "history kept");
        } finally {
            market.setStock(id, stock);
        }
        helper.succeed();
    }

    // ---- Export -----------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void exportedConfigLoadsBackToTheSameMarket(GameTestHelper helper) throws Exception {
        MinecraftServer server = helper.getLevel().getServer();
        ResourceLocation classId = ResourceLocation.fromNamespaceAndPath(MarketModule.DATA_NAMESPACE, "export_test_class");
        MarketOverrides overrides = MarketOverrides.get(server);
        MarketOverrides.Snapshot before = overrides.snapshot();
        Path root = server.getWorldPath(LevelResource.ROOT).resolve("export-test");
        try {
            runCommand(helper, "market admin class create export_test_class Made for a test");
            runCommand(helper, "market admin class set export_test_class markup 0.3");
            runCommand(helper, "market admin set minecraft:cobblestone class export_test_class");
            runCommand(helper, "market admin set minecraft:iron_ingot markup 0.75");
            runCommand(helper, "market admin set minecraft:iron_ingot sell_fee 0.05");
            helper.assertTrue(MarketCatalog.INSTANCE.get(Items.IRON_INGOT).orElseThrow().markup() == 0.75, "edits applied");

            var result = MarketAdmin.exportConfig(console(helper), root);
            Path catalog = result.folder().resolve("catalog");
            helper.assertTrue(result.classes().contains(classId), "the class made in game: " + result);
            helper.assertTrue(Files.exists(result.folder().resolve("README.txt")) && Files.exists(result.folder().resolve("server.json")),
                    "README and server options");

            JsonElement classJson = JsonParser.parseString(read(catalog.resolve("market_classes/export_test_class.json")));
            ItemClasses.Loaded classes = ItemClasses.parse(Map.of(classId, classJson));
            helper.assertTrue(classes.problems().isEmpty(), "the class file loads cleanly: " + classes.problems());
            helper.assertValueEqual(classes.classes().get(classId).values(), ItemClasses.get(classId).orElseThrow().values(), "same values");
            helper.assertValueEqual(classes.classes().get(classId).description(), "Made for a test", "and description");

            JsonElement edits = JsonParser.parseString(read(catalog.resolve("market/" + ConfigExport.EDITS_FILE + ".json")));
            List<MarketCatalog.SourceFile> files = new ArrayList<>(MarketCatalog.INSTANCE.sourceFiles());
            files.add(new MarketCatalog.SourceFile(ResourceLocation.fromNamespaceAndPath(MarketCatalog.CONFIG_NAMESPACE, ConfigExport.EDITS_FILE),
                    Integer.MAX_VALUE, MarketCatalog.CONFIG_PACK_ID, edits));
            MarketCatalog.Loaded loaded = MarketCatalog.load(files);
            int compared = 0;
            for (JsonElement entry : edits.getAsJsonObject().getAsJsonArray("entries")) {
                Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(entry.getAsJsonObject().get("item").getAsString()));
                helper.assertValueEqual(CatalogJson.toJson(loaded.entries().get(item)), CatalogJson.toJson(MarketCatalog.INSTANCE.get(item).orElseThrow()),
                        "the files alone give " + item + " the same entry");
                compared++;
            }
            helper.assertTrue(compared >= 2, "iron and cobblestone were exported");
        } finally {
            overrides.restore(before);
            overrides.putClassEdit(classId, null);
            MarketModule.catalogReloaded(server);
            deleteTree(root);
        }
        helper.assertTrue(ItemClasses.get(classId).isEmpty(), "the test class is gone");
        helper.succeed();
    }

    private static void deleteTree(Path root) throws java.io.IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    // ---- Views ------------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void viewsMatchWhatTheCommandsPrint(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        List<String> info = runCommand(helper, "market admin info minecraft:iron_ingot");
        var view = MarketAdmin.item(server, Items.IRON_INGOT);
        helper.assertTrue(view.listed() && view.fields().size() == info.size() - 2, "a line per field, plus heading and stock");
        for (int i = 0; i < view.fields().size(); i++) {
            helper.assertValueEqual(info.get(i + 1), "  " + view.fields().get(i).describe(), "field " + i);
        }
        helper.assertValueEqual(info.get(info.size() - 1), "  " + view.stock().orElseThrow().summary(), "stock line");
        var report = MarketAdmin.pricing(server, Items.IRON_INGOT, 10).orElseThrow();
        helper.assertTrue(report.answer().isPresent() && report.answer().get().quantity() == 10 && report.inputs().isPresent(),
                "the pricing report: " + report);
        helper.assertTrue(MarketAdmin.pricing(server, Items.BEDROCK, 0).isEmpty(), "nothing for an unlisted item");
        ResourceLocation common = StockPolicyTests.builtIn("common_resource");
        List<String> classInfo = runCommand(helper, "market admin class info common_resource");
        helper.assertValueEqual(classInfo.get(0), MarketAdmin.itemClass(server, common).orElseThrow().heading(), "class heading");
        helper.succeed();
    }
}
