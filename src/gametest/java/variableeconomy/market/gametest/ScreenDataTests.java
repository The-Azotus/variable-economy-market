package variableeconomy.market.gametest;

import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.network.MarketSync;
import variableeconomy.market.service.MarketListing;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.ShipmentService;
import variableeconomy.market.service.TradeLog;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/**
 * What the market screen is sent and shows, as far as the server and the helpers outside the client decide it: the
 * recent-trades feed, price points on the chart, the categories, the History tab's filter and unit price, the "most
 * traded" sort, and the new packets on the wire.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ScreenDataTests {
    private ScreenDataTests() {
    }

    private static <T> T roundTrip(MinecraftServer server, StreamCodec<RegistryFriendlyByteBuf, T> codec, T value) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess());
        codec.encode(buf, value);
        T read = codec.decode(buf);
        if (buf.readableBytes() != 0) {
            throw new IllegalStateException("bytes left over");
        }
        return read;
    }

    // ---- The feed ----------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void theFeedListsRecentTradesNewestFirst(GameTestHelper helper) {
        MarketActivity activity = new MarketActivity();
        long now = 1_000 * MarketActivity.MINUTE;
        activity.record(key(Items.IRON_INGOT), false, 10, 320, now - 5 * MarketActivity.MINUTE);
        activity.record(key(Items.IRON_INGOT), true, 2, 100, now - 50 * MarketActivity.MINUTE);
        activity.record(key(Items.DIAMOND), false, 1, 500, now);
        activity.record(key(Items.EMERALD), true, 3, 90, now - 5 * MarketActivity.MINUTE);
        // Older than the four hours kept: not in the feed.
        activity.record(key(Items.GOLD_INGOT), false, 4, 120, now - (MarketActivity.KEPT_MINUTES + 1) * MarketActivity.MINUTE);

        List<MarketActivity.Recent> recent = activity.recent(now, 100);
        helper.assertValueEqual(recent.stream().map(MarketActivity.Recent::item).toList(),
                List.of(key(Items.DIAMOND), key(Items.EMERALD), key(Items.IRON_INGOT)),
                "most recent first, ties by ID, nothing older than four hours");
        MarketActivity.Recent iron = recent.get(2);
        helper.assertValueEqual(iron.sold(), 10L, "units sold in the window");
        helper.assertValueEqual(iron.bought(), 2L, "units bought in the window");
        helper.assertValueEqual(iron.lastSell().compareTo(BigDecimal.valueOf(32)), 0, "the last sale's unit price");
        helper.assertValueEqual(activity.recent(now, 2).size(), 2, "at most the limit");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theFeedShowsOnlyListedItemsAndNoPlayers(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        MinecraftServer server = f.player.server;
        f.give(new ItemStack(Items.IRON_INGOT, 3));
        f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 3, ANY_PRICE), MarketService.Result.OK);
        MarketActivity activity = MarketActivity.get(server);
        // Bedrock isn't listed: activity recorded for it (as after a delisting) stays out of the feed.
        activity.record(key(Items.BEDROCK), false, 1, 1, MarketStockData.now(server));
        try {
            MarketPayloads.Feed feed = MarketSync.feed(f.player);
            // Other tests trade in the same minute, so iron is among the first, not always the first.
            MarketPayloads.FeedEntry iron = feed.entries().stream().filter(e -> e.item().equals(key(Items.IRON_INGOT))).findFirst().orElseThrow();
            helper.assertValueEqual(iron.lastMinute(), feed.nowMinute(), "the sale just made is in this minute");
            helper.assertValueEqual(feed.entries().get(0).lastMinute(), feed.nowMinute(), "the newest come first");
            helper.assertTrue(iron.sold() >= 3, "with its units");
            helper.assertTrue(feed.entries().stream().noneMatch(e -> e.item().equals(key(Items.BEDROCK))), "unlisted items are left out");
            helper.assertTrue(feed.entries().size() <= MarketPayloads.MAX_FEED, "at most the limit");
            helper.assertValueEqual(MarketPayloads.FeedEntry.class.getRecordComponents().length, 6,
                    "an entry is item, minute, counts and prices: nothing about who traded");
            helper.assertValueEqual(roundTrip(server, MarketPayloads.Feed.CODEC, feed), feed, "the feed survives the wire");
        } finally {
            activity.forget(key(Items.BEDROCK));
        }
        helper.succeed();
    }

    // ---- The chart ---------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void historyPointsCarryPrices(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 20));
        f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 20, ANY_PRICE), MarketService.Result.OK);
        MarketStockData.History history = f.market.history(key(Items.IRON_INGOT));
        int last = history.size() - 1;
        MarketService.Quote quote = f.quote(Items.IRON_INGOT);
        helper.assertValueEqual(history.pays()[last], quote.pays().doubleValue(), "the point holds what the market pays now");
        helper.assertValueEqual(history.charges()[last], quote.charges().doubleValue(), "and what it charges");

        MarketPayloads.History sent = new MarketPayloads.History(key(Items.IRON_INGOT), 5, history.ticks(), history.factors(),
                history.pays(), history.charges());
        MarketPayloads.History read = roundTrip(f.player.server, MarketPayloads.History.CODEC, sent);
        helper.assertTrue(java.util.Arrays.equals(read.pays(), sent.pays()) && java.util.Arrays.equals(read.charges(), sent.charges()),
                "prices survive the wire");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void historySavedBeforePricesLoadsWithoutThem(GameTestHelper helper) {
        var registries = helper.getLevel().registryAccess();
        ResourceLocation stone = key(Items.STONE);
        // A format 5 save: ticks and factors only.
        CompoundTag old = new CompoundTag();
        old.putInt("version", 5);
        CompoundTag historyTag = new CompoundTag();
        CompoundTag entry = new CompoundTag();
        entry.putLongArray("t", new long[] {100, 2500});
        entry.putIntArray("s", new int[] {Float.floatToIntBits(0.9f), Float.floatToIntBits(0.8f)});
        historyTag.put(stone.toString(), entry);
        old.put("history", historyTag);

        MarketStockData loaded = MarketStockData.fromTag(old, registries);
        MarketStockData.History history = loaded.history(stone);
        helper.assertValueEqual(history.size(), 2, "both points load");
        helper.assertTrue(Double.isNaN(history.pays()[0]) && Double.isNaN(history.charges()[1]), "with no prices");

        // New points have prices, and saving keeps them alongside the old ones.
        loaded.recordHistory(stone, 0.7, 30.5, 45.25, 4900, 1200);
        MarketStockData reloaded = MarketStockData.fromTag(loaded.save(new CompoundTag(), registries), registries);
        MarketStockData.History again = reloaded.history(stone);
        helper.assertValueEqual(again.size(), 3, "three points");
        helper.assertTrue(Double.isNaN(again.pays()[0]), "the old points still have none");
        helper.assertValueEqual(again.pays()[2], 30.5, "the new one's payout");
        helper.assertValueEqual(again.charges()[2], 45.25, "and charge");
        helper.succeed();
    }

    // ---- Categories --------------------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void categoriesAreCheckedAndShipped(GameTestHelper helper) {
        helper.assertTrue(MarketConfig.validCategory("building_blocks"), "a plain name");
        helper.assertTrue(MarketConfig.validCategory("c:ores"), "a full tag ID");
        helper.assertFalse(MarketConfig.validCategory("Bad Name!"), "not an ID");
        helper.assertFalse(MarketConfig.validCategory(""), "blank");
        helper.assertTrue(MarketConfig.validFallback("tools_and_equipment=minecraft:tools_and_utilities"), "category=tab");
        helper.assertFalse(MarketConfig.validFallback("tools_and_equipment"), "no tab");
        helper.assertFalse(MarketConfig.validFallback("=minecraft:combat"), "no category");
        MarketConfig.DEFAULT_CATEGORIES.forEach(c -> helper.assertTrue(MarketConfig.validCategory(c), "default " + c));
        MarketConfig.DEFAULT_CREATIVE_TAB_FALLBACK.forEach(c -> helper.assertTrue(MarketConfig.validFallback(c), "default " + c));

        // The market ships a tag for each default category but Miscellaneous, and the tags hold items.
        for (String category : MarketConfig.DEFAULT_CATEGORIES) {
            if (category.equals(MarketSettings.MISCELLANEOUS)) {
                continue;
            }
            TagKey<Item> tag = TagKey.create(Registries.ITEM, MarketSettings.categoryTag(category).orElseThrow());
            helper.assertTrue(net.minecraft.core.registries.BuiltInRegistries.ITEM.getTag(tag).map(t -> t.size() > 0).orElse(false),
                    "the " + category + " tag holds items");
        }
        helper.assertTrue(new ItemStack(Items.IRON_INGOT).is(TagKey.create(Registries.ITEM, MarketSettings.categoryTag("ores_and_minerals").orElseThrow())),
                "iron is an ore or mineral");

        // The screen gets the categories with the catalog.
        MarketFixture f = new MarketFixture(helper);
        MarketPayloads.Snapshot snapshot = MarketSync.catalogFor(f.player);
        helper.assertValueEqual(snapshot.categories().categories(), MarketSettings.categories(), "the configured categories");
        helper.assertValueEqual(roundTrip(f.player.server, MarketPayloads.Snapshot.CODEC, snapshot).categories(), snapshot.categories(),
                "they survive the wire");
        helper.succeed();
    }

    // ---- History and sorting -----------------------------------------------------------------------------------

    @GameTest(template = EMPTY)
    public static void historyFiltersAndAveragesTrades(GameTestHelper helper) {
        TradeHistory.Trade bought = new TradeHistory.Trade(1_764_166_000_000L, key(Items.IRON_INGOT), true, 3, 100);
        TradeHistory.Trade sold = new TradeHistory.Trade(1_764_165_000_000L, key(Items.DIAMOND), false, 4, 80);
        List<TradeHistory.Trade> trades = List.of(bought, sold);
        helper.assertValueEqual(TradeLog.filter(trades, TradeLog.Kind.ALL), trades, "all");
        helper.assertValueEqual(TradeLog.filter(trades, TradeLog.Kind.BOUGHT), List.of(bought), "bought");
        helper.assertValueEqual(TradeLog.filter(trades, TradeLog.Kind.SOLD), List.of(sold), "sold");
        helper.assertValueEqual(TradeLog.unitPrice(bought), new BigDecimal("33.33"), "100 for 3: 33.33 each");
        helper.assertValueEqual(TradeLog.unitPrice(sold), new BigDecimal("20.00"), "80 for 4: 20 each");
        helper.assertValueEqual(TradeLog.when(bought, ZoneOffset.UTC), "26 Nov, 14:06", "date and time");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void mostTradedSortsByRecentUnits(GameTestHelper helper) {
        MarketPayloads.Row iron = new MarketPayloads.Row(key(Items.IRON_INGOT), true, true, OptionalLong.of(5), BigDecimal.ONE, BigDecimal.TEN, 1.0);
        MarketPayloads.Row diamond = new MarketPayloads.Row(key(Items.DIAMOND), true, true, OptionalLong.of(5), BigDecimal.ONE, BigDecimal.TEN, 1.0);
        MarketPayloads.Row stone = new MarketPayloads.Row(key(Items.STONE), true, true, OptionalLong.empty(), BigDecimal.ONE, BigDecimal.TEN, 1.0);
        Map<ResourceLocation, Long> traded = Map.of(key(Items.DIAMOND), 40L, key(Items.STONE), 40L);
        List<MarketPayloads.Row> rows = new java.util.ArrayList<>(List.of(iron, stone, diamond));
        rows.sort(MarketListing.order(MarketListing.Sort.MOST_TRADED, row -> row.item().getPath(), id -> traded.getOrDefault(id, 0L)));
        helper.assertValueEqual(rows, List.of(diamond, stone, iron), "most traded first, ties by name");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aShipmentsOutcomeSurvivesTheWire(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        MarketPayloads.ShipmentOutcome outcome = MarketPayloads.ShipmentOutcome.of(new ShipmentService.Outcome(MarketService.Result.OK, 123,
                List.of(new ShipmentService.LineOutcome(key(Items.IRON_INGOT), MarketService.Result.OK, 5, 100),
                        new ShipmentService.LineOutcome(key(Items.NETHER_STAR), MarketService.Result.SELL_DISABLED, 0, 0))));
        helper.assertValueEqual(roundTrip(server, MarketPayloads.ShipmentOutcome.CODEC, outcome), outcome, "the outcome");
        MarketPayloads.ShipmentRequest request = new MarketPayloads.ShipmentRequest(List.of(
                new MarketPayloads.ShipmentLine(key(Items.IRON_INGOT), 5, 100)));
        helper.assertValueEqual(roundTrip(server, MarketPayloads.ShipmentRequest.CODEC, request), request, "the request");
        helper.assertValueEqual(Optional.of(MarketPayloads.MAX_SHIPMENT_LINES), Optional.of(36), "one line per inventory slot");
        helper.succeed();
    }
}
