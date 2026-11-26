package variableeconomy.market.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketBackup;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/** Item classes made, changed, renamed and deleted in game, and how they're saved. */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ClassEditTests {
    private ClassEditTests() {
    }

    /** Runs {@code body}, then puts every admin edit back as it was. */
    private static void keepingEdits(GameTestHelper helper, Runnable body) {
        MinecraftServer server = helper.getLevel().getServer();
        MarketOverrides.Snapshot before = MarketOverrides.get(server).snapshot();
        try {
            body.run();
        } finally {
            MarketOverrides.get(server).restore(before);
            MarketModule.catalogReloaded(server);
        }
    }

    private static ResourceLocation cls(String name) {
        return StockPolicyTests.builtIn(name);
    }

    @GameTest(template = EMPTY)
    public static void aClassMadeInGameWorksLikeAFile(GameTestHelper helper) {
        keepingEdits(helper, () -> {
            helper.assertTrue(runCommand(helper, "market admin class create test_widgets Widgets for tests").get(0).startsWith("Created"),
                    "created");
            runCommand(helper, "market admin class set test_widgets markup 0.8");
            runCommand(helper, "market admin class set test_widgets unlimited_stock true");
            ItemClasses.ItemClass widgets = ItemClasses.get(cls("test_widgets")).orElseThrow();
            helper.assertValueEqual(widgets.origin(), ItemClasses.Origin.CREATED_IN_GAME, "made in game");
            helper.assertValueEqual(widgets.description(), "Widgets for tests", "its description");
            helper.assertValueEqual(widgets.values().get("stock_policy").getAsString(), "unlimited", "the old name is stored as the new");

            runCommand(helper, "market admin set minecraft:diamond class test_widgets");
            CatalogEntry diamond = MarketCatalog.INSTANCE.get(Items.DIAMOND).orElseThrow();
            helper.assertValueEqual(diamond.itemClass(), Optional.of(cls("test_widgets")), "diamond is in it");
            helper.assertValueEqual(diamond.markup(), 0.5, "the file's defaults still beat the class");
            helper.assertTrue(diamond.unlimitedStock(), "the class fills what nothing else sets");

            helper.assertTrue(runCommand(helper, "market admin class create test_widgets").get(0).contains("already exists"), "no twins");
            helper.assertTrue(runCommand(helper, "market admin class unset test_widgets markup").get(0).startsWith("Removed"), "unset");
            helper.assertTrue(!ItemClasses.get(cls("test_widgets")).orElseThrow().sets("markup"), "the class no longer sets markup");

            List<String> refused = runCommand(helper, "market admin class delete test_widgets");
            helper.assertTrue(refused.get(0).contains("1 listed item(s)") && ItemClasses.get(cls("test_widgets")).isPresent(),
                    "deleting a class in use needs confirm: " + refused);
            runCommand(helper, "market admin class delete test_widgets confirm");
            helper.assertTrue(ItemClasses.get(cls("test_widgets")).isEmpty(), "deleted");
            CatalogEntry after = MarketCatalog.INSTANCE.get(Items.DIAMOND).orElseThrow();
            helper.assertTrue(after.itemClass().isEmpty() && !after.unlimitedStock(), "diamond stays listed, with no class");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void editingABuiltInClassChangesOnlyItsFields(GameTestHelper helper) {
        keepingEdits(helper, () -> {
            ItemClasses.ItemClass file = ItemClasses.get(cls("rare_resource")).orElseThrow();
            runCommand(helper, "market admin class set rare_resource recovery 0.07");
            ItemClasses.ItemClass edited = ItemClasses.get(cls("rare_resource")).orElseThrow();
            helper.assertValueEqual(edited.origin(), ItemClasses.Origin.EDITED_IN_GAME, "edited");
            helper.assertValueEqual(edited.values().get("recovery").getAsDouble(), 0.07, "the new value");
            helper.assertValueEqual(edited.values().get("markup"), file.values().get("markup"), "the file's other values stay");
            List<String> info = runCommand(helper, "market admin class info rare_resource");
            helper.assertTrue(info.stream().anyMatch(line -> line.contains("recovery = 0.07 [in game; overrides")), "info: " + info);

            runCommand(helper, "market admin class set rare_resource min_stock 10");
            List<String> refused = runCommand(helper, "market admin class set rare_resource max_stock 5");
            helper.assertTrue(refused.get(0).startsWith("Not changed") && refused.get(0).contains("min_stock"), "checked: " + refused);
            helper.assertTrue(!ItemClasses.get(cls("rare_resource")).orElseThrow().sets("max_stock"), "and not saved");
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aRenamedClassIsStillFoundByItsOldName(GameTestHelper helper) {
        keepingEdits(helper, () -> {
            runCommand(helper, "market admin set minecraft:diamond class rare_resource");
            JsonObject entry = JsonParser.parseString("{ \"item\": \"minecraft:emerald\", \"base_price\": 5, \"class\": \"rare_resource\" }")
                    .getAsJsonObject();
            List<String> output = runCommand(helper, "market admin class rename rare_resource test_scarce");
            helper.assertTrue(output.get(0).startsWith("Renamed"), "renamed: " + output);
            helper.assertTrue(ItemClasses.get(cls("rare_resource")).isEmpty() && ItemClasses.get(cls("test_scarce")).isPresent(),
                    "under its new name");
            helper.assertValueEqual(MarketCatalog.decode(entry).result().orElseThrow().itemClass(), Optional.of(cls("test_scarce")),
                    "a file naming the old name finds it");
            helper.assertValueEqual(MarketOverrides.get(helper.getLevel().getServer()).itemPatch(key(Items.DIAMOND)).get("class").getAsString(),
                    "test_scarce", "item edits are rewritten");
            helper.assertTrue(runCommand(helper, "market admin classes").stream().anyMatch(line -> line.contains("rare_resource: renamed to test_scarce")),
                    "the list shows the old name");
            runCommand(helper, "market admin class create rare_resource");
            helper.assertTrue(ItemClasses.get(cls("rare_resource")).isPresent(), "creating the old name again restores its file");
        });
        helper.assertTrue(ItemClasses.get(cls("rare_resource")).isPresent() && ItemClasses.get(cls("test_scarce")).isEmpty(), "put back");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void classEditsAreSavedWithTheWorld(GameTestHelper helper) {
        MarketOverrides data = new MarketOverrides();
        data.putClassEdit(cls("a"), new MarketOverrides.ClassEdit(JsonParser.parseString("{\"markup\":0.3}").getAsJsonObject(), "A", true, false));
        data.putClassEdit(cls("b"), new MarketOverrides.ClassEdit(new JsonObject(), null, false, true));
        data.putAlias(cls("old"), cls("a"));
        var registries = helper.getLevel().registryAccess();
        MarketOverrides.Snapshot read = MarketOverrides.fromTag(data.save(new CompoundTag(), registries), registries).snapshot();
        helper.assertValueEqual(read.classes().keySet(), data.snapshot().classes().keySet(), "the classes");
        helper.assertValueEqual(read.classes().get(cls("a")).values().get("markup").getAsDouble(), 0.3, "their values");
        helper.assertTrue(read.classes().get(cls("b")).deleted(), "and deletions");
        helper.assertValueEqual(read.aliases(), Map.of(cls("old"), cls("a")), "and aliases");

        CompoundTag formatOne = new CompoundTag();
        formatOne.putInt("version", 1);
        formatOne.put("items", new CompoundTag());
        helper.assertTrue(MarketOverrides.fromTag(formatOne, registries).snapshot().classes().isEmpty(), "format 1 reads with no class edits");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void backupsHoldClassEdits(GameTestHelper helper) {
        MarketOverrides.Snapshot edits = new MarketOverrides.Snapshot(Map.of(), List.of(),
                Map.of(cls("a"), new MarketOverrides.ClassEdit(JsonParser.parseString("{\"recovery\":0.2}").getAsJsonObject(), null, true, false)),
                Map.of(cls("old"), cls("a")));
        JsonObject json = MarketBackup.toJson(new MarketStockData(), edits, 0);
        MarketBackup.Contents contents = MarketBackup.parse(json).contents().orElseThrow();
        helper.assertTrue(contents.hasClasses(), "a new backup has class edits");
        helper.assertValueEqual(contents.edits().aliases(), edits.aliases(), "aliases");
        helper.assertValueEqual(contents.edits().classes().get(cls("a")).values().get("recovery").getAsDouble(), 0.2, "values");

        JsonObject old = JsonParser.parseString("{ \"format\": 1, \"stock\": {}, \"factors\": {}, \"edits\": { \"items\": {}, \"tags\": [] } }")
                .getAsJsonObject();
        MarketBackup.Contents oldContents = MarketBackup.parse(old).contents().orElseThrow();
        helper.assertTrue(!oldContents.hasClasses(), "a format 1 backup has none");
        MarketOverrides target = new MarketOverrides();
        target.putClassEdit(cls("kept"), new MarketOverrides.ClassEdit(new JsonObject(), null, true, false));
        MarketBackup.apply(oldContents, MarketBackup.Part.EDITS, new MarketStockData(), target, 0);
        helper.assertTrue(target.snapshot().classes().containsKey(cls("kept")), "so restoring its edits keeps today's class edits");
        helper.succeed();
    }
}
