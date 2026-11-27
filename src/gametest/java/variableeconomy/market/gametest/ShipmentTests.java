package variableeconomy.market.gametest;

import variableeconomy.core.api.AccountId;
import variableeconomy.core.api.CoreApi;
import variableeconomy.core.api.Reason;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.event.MarketTradeEvent;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.menu.MarketMenu;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.network.MarketSync;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;
import variableeconomy.market.service.PriceModel;
import variableeconomy.market.service.ShipmentService;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/**
 * Shipments (the Shipping Bin sold all or nothing), the screen's "at least as good" price check, a dead player's
 * trades, and the market menu's shown-only inventory slots.
 */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ShipmentTests {
    private ShipmentTests() {
    }

    /** What selling {@code qty} pays right now, as the screen would show it. */
    private static long sellTotal(MarketFixture f, Item item, int qty) {
        MarketService.Quote quote = f.quote(item);
        return PriceModel.sell(quote.inputs(), quote.factor(), qty).total();
    }

    private static long buyTotal(MarketFixture f, Item item, int qty) {
        MarketService.Quote quote = f.quote(item);
        return PriceModel.buy(quote.inputs(), quote.factor(), qty).total();
    }

    private static ShipmentService.Line line(Item item, int qty, long quoted) {
        return new ShipmentService.Line(key(item), qty, quoted);
    }

    private static MarketPayloads.ShipmentRequest request(MarketPayloads.ShipmentLine... lines) {
        return new MarketPayloads.ShipmentRequest(List.of(lines));
    }

    /** A shipment that must be refused with {@code expected}, changing nothing anywhere. */
    private static ShipmentService.Outcome assertRefused(MarketFixture f, Result expected, ShipmentService.Line... lines) {
        ShipmentService.Outcome[] outcome = new ShipmentService.Outcome[1];
        f.assertRejectedUnchanged(expected, () -> {
            outcome[0] = ShipmentService.sell(f.player, List.of(lines));
            return new MarketService.TradeResult(outcome[0].result(), 0, 0, 0);
        });
        return outcome[0];
    }

    private static Optional<ShipmentService.LineOutcome> lineFor(ShipmentService.Outcome outcome, Item item) {
        return outcome.lines().stream().filter(l -> l.item().equals(key(item))).findFirst();
    }

    @GameTest(template = EMPTY)
    public static void aShipmentSellsEveryLineAtOnce(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 10));
        f.give(new ItemStack(Items.DIAMOND, 2));
        long ironStock = f.stock(Items.IRON_INGOT);
        long diamondStock = f.stock(Items.DIAMOND);
        long iron = sellTotal(f, Items.IRON_INGOT, 10);
        long diamonds = sellTotal(f, Items.DIAMOND, 2);
        long now = MarketStockData.now(f.player.server);
        MarketActivity activity = MarketActivity.get(f.player.server);
        long ironSold = activity.item(key(Items.IRON_INGOT)).map(i -> i.count(false, MarketActivity.minute(now))).orElse(0L);
        int tradesBefore = TradeHistory.get(f.player.server).recent(f.player.getUUID()).size();

        ShipmentService.Outcome[] outcome = new ShipmentService.Outcome[1];
        List<MarketTradeEvent> events = only(marketEventsDuring(() -> outcome[0] = ShipmentService.sell(f.player,
                List.of(line(Items.IRON_INGOT, 10, iron), line(Items.DIAMOND, 2, diamonds)))), MarketTradeEvent.class);

        helper.assertValueEqual(outcome[0].result(), Result.OK, "the shipment sold");
        helper.assertValueEqual(outcome[0].paid(), iron + diamonds, "it paid both lines");
        helper.assertValueEqual(lineFor(outcome[0], Items.IRON_INGOT).orElseThrow().total(), iron, "iron paid its estimate");
        helper.assertValueEqual((long) f.balance(), iron + diamonds, "into the account");
        helper.assertValueEqual(f.count(Items.IRON_INGOT) + f.count(Items.DIAMOND), 0L, "both taken");
        helper.assertValueEqual(f.stock(Items.IRON_INGOT), ironStock + 10, "iron stock");
        helper.assertValueEqual(f.stock(Items.DIAMOND), diamondStock + 2, "diamond stock");
        helper.assertValueEqual(events.size(), 2, "one trade event per line, posted at the end");
        helper.assertValueEqual(TradeHistory.get(f.player.server).recent(f.player.getUUID()).size(), Math.min(TradeHistory.CAP, tradesBefore + 2),
                "one history entry per line");
        helper.assertValueEqual(activity.item(key(Items.IRON_INGOT)).orElseThrow().count(false, MarketActivity.minute(now)), ironSold + 10,
                "the activity counts the iron");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aLargeLinePaysWhatOneSaleOfThatManyPays(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.giveMany(Items.IRON_INGOT, 128);
        long whole = sellTotal(f, Items.IRON_INGOT, 128);
        long first = sellTotal(f, Items.IRON_INGOT, 1);
        helper.assertTrue(whole < first * 128, "a large sale pays less per unit as the price falls");
        ShipmentService.Outcome outcome = ShipmentService.sell(f.player, List.of(line(Items.IRON_INGOT, 128, whole)));
        helper.assertValueEqual(outcome.paid(), whole, "the line pays what one sale of 128 pays");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void oneLineShortOfItemsRefusesEverything(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 5));
        f.give(new ItemStack(Items.DIAMOND, 1));
        ShipmentService.Outcome outcome = assertRefused(f, Result.NOT_ENOUGH_ITEMS,
                line(Items.IRON_INGOT, 5, sellTotal(f, Items.IRON_INGOT, 5)), line(Items.DIAMOND, 3, 0));
        helper.assertValueEqual(lineFor(outcome, Items.DIAMOND).orElseThrow().result(), Result.NOT_ENOUGH_ITEMS, "the diamond line says why");
        helper.assertTrue(lineFor(outcome, Items.IRON_INGOT).isEmpty(), "the iron line isn't reported: it would have sold");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aLineBelowItsEstimateRefusesEverything(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 5));
        f.give(new ItemStack(Items.DIAMOND, 1));
        long iron = sellTotal(f, Items.IRON_INGOT, 5);
        long diamond = sellTotal(f, Items.DIAMOND, 1);
        // The bin showed less for the iron than it pays now (fine) and more for the diamond (its price fell).
        ShipmentService.Outcome outcome = assertRefused(f, Result.PRICE_CHANGED,
                line(Items.IRON_INGOT, 5, iron - 1), line(Items.DIAMOND, 1, diamond + 1));
        ShipmentService.LineOutcome refused = lineFor(outcome, Items.DIAMOND).orElseThrow();
        helper.assertValueEqual(refused.result(), Result.PRICE_CHANGED, "the diamond refused it");
        helper.assertValueEqual(refused.total(), diamond, "with its new total");

        // A better price on every line still sells, at the current totals.
        ShipmentService.Outcome sold = ShipmentService.sell(f.player, List.of(line(Items.IRON_INGOT, 5, iron - 1), line(Items.DIAMOND, 1, diamond)));
        helper.assertValueEqual(sold.paid(), iron + diamond, "paid the current totals");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aFailingPriceRefusesEverything(GameTestHelper helper) {
        withEntry(FormulaTests.iron(FormulaTests.formula("{\"formula\": \"base_price / (stock - stock)\"}"), Optional.empty(), Optional.empty()), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 10);
            f.give(new ItemStack(Items.IRON_INGOT, 3));
            f.give(new ItemStack(Items.DIAMOND, 1));
            assertRefused(f, Result.PRICING_FAILED, line(Items.DIAMOND, 1, sellTotal(f, Items.DIAMOND, 1)), line(Items.IRON_INGOT, 3, 0));
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aTotalTheAccountCantHoldRefusesEverything(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 5));
        f.give(new ItemStack(Items.DIAMOND, 1));
        AccountId account = CoreApi.accounts().active(f.player);
        long fill = Long.MAX_VALUE - 10;
        long ironStock = f.stock(Items.IRON_INGOT);
        CoreApi.money().pay(f.player.server, account, fill, Reason.of(rl("shipment_test")));
        try {
            // The fixture's own check reads the balance as an int, so this one checks by hand.
            ShipmentService.Outcome outcome = ShipmentService.sell(f.player, List.of(line(Items.IRON_INGOT, 5, sellTotal(f, Items.IRON_INGOT, 5)),
                    line(Items.DIAMOND, 1, sellTotal(f, Items.DIAMOND, 1))));
            helper.assertValueEqual(outcome.result(), Result.TOO_LARGE, "refused");
            helper.assertValueEqual(f.account().balance(), fill, "nothing paid");
            helper.assertValueEqual(f.count(Items.IRON_INGOT) + f.count(Items.DIAMOND), 6L, "nothing taken");
            helper.assertValueEqual(f.stock(Items.IRON_INGOT), ironStock, "stock unchanged");
        } finally {
            CoreApi.money().charge(f.player.server, account, fill, Reason.of(rl("shipment_test")));
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void linesTheMarketWontTakeAreLeftOut(GameTestHelper helper) {
        CatalogEntry diamond = MarketCatalog.INSTANCE.get(Items.DIAMOND).orElseThrow();
        // Diamonds with a full stock: the market has no room for more.
        withEntry(diamond.withStock(new StockRules(StockPolicy.FINITE, 0, 0, OptionalLong.of(5), OptionalLong.empty(), 0, Overflow.REFUSE)), () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.DIAMOND, 5);
            f.give(new ItemStack(Items.IRON_INGOT, 5));
            f.give(new ItemStack(Items.NETHER_STAR, 1));
            f.give(new ItemStack(Items.DIAMOND, 2));
            Item coin = BuiltInRegistries.ITEM.stream().filter(CoreApi::isCoin).findFirst().orElseThrow();
            f.give(new ItemStack(coin, 8));
            long iron = sellTotal(f, Items.IRON_INGOT, 5);

            ShipmentService.Outcome outcome = ShipmentService.sell(f.player, List.of(line(Items.NETHER_STAR, 1, 1), line(coin, 8, 1),
                    line(Items.DIAMOND, 2, 1), line(Items.IRON_INGOT, 5, iron)));

            helper.assertValueEqual(outcome.result(), Result.OK, "the rest sold");
            helper.assertValueEqual(outcome.paid(), iron, "only the iron was paid");
            helper.assertValueEqual(lineFor(outcome, Items.NETHER_STAR).orElseThrow().result(), Result.SELL_DISABLED, "not bought");
            helper.assertValueEqual(lineFor(outcome, coin).orElseThrow().result(), Result.NOT_LISTED, "coins are never listed");
            helper.assertValueEqual(lineFor(outcome, Items.DIAMOND).orElseThrow().result(), Result.STOCK_FULL, "no room");
            helper.assertValueEqual(f.count(Items.NETHER_STAR) + f.count(coin) + f.count(Items.DIAMOND), 11L, "what was left out stays");
            helper.assertValueEqual(f.stock(Items.DIAMOND), 5L, "the full stock is unchanged");

            // A shipment of only such lines sells nothing and changes nothing.
            assertRefused(f, Result.SELL_DISABLED, line(Items.NETHER_STAR, 1, 1), line(Items.DIAMOND, 2, 1));
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void shipmentsTheScreenNeverSendsAreRefused(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 10));
        long iron = sellTotal(f, Items.IRON_INGOT, 5);

        assertRefused(f, Result.INVALID_QUANTITY, line(Items.IRON_INGOT, 5, iron), line(Items.IRON_INGOT, 5, iron));
        assertRefused(f, Result.INVALID_QUANTITY);
        List<ShipmentService.Line> tooMany = new ArrayList<>();
        BuiltInRegistries.ITEM.stream().limit(ShipmentService.MAX_LINES + 1L).forEach(item -> tooMany.add(line(item, 1, 0)));
        assertRefused(f, Result.INVALID_QUANTITY, tooMany.toArray(ShipmentService.Line[]::new));
        assertRefused(f, Result.TOO_LARGE, line(Items.IRON_INGOT, MarketConfig.maxQuantityPerRequest() + 1, 0));

        // Only an open market screen can send the bin.
        f.player.containerMenu = f.player.inventoryMenu;
        MarketSync.handleShipment(request(new MarketPayloads.ShipmentLine(key(Items.IRON_INGOT), 5, iron)), f.player);
        helper.assertValueEqual(f.count(Items.IRON_INGOT), 10L, "nothing sold without the screen");
        helper.assertValueEqual(f.balance(), 0, "nothing paid");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void screenTradesGoThroughWhenThePriceIsBetter(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 4));
        f.setStock(Items.DIAMOND, 10);
        f.deposit(100_000);

        long sale = sellTotal(f, Items.IRON_INGOT, 2);
        f.assertRejectedUnchanged(Result.PRICE_CHANGED, () -> MarketService.trySell(f.player, Items.IRON_INGOT, 2,
                MarketService.Expected.orBetter(sale + 1)));
        f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 2, MarketService.Expected.orBetter(sale - 1)), Result.OK);
        helper.assertValueEqual((long) f.balance(), 100_000 + sale, "a sale that pays more than shown goes through");

        long purchase = buyTotal(f, Items.DIAMOND, 1);
        f.assertRejectedUnchanged(Result.PRICE_CHANGED, () -> MarketService.tryBuy(f.player, Items.DIAMOND, 1,
                MarketService.Expected.orBetter(purchase - 1)));
        f.assertResult(MarketService.tryBuy(f.player, Items.DIAMOND, 1, MarketService.Expected.orBetter(purchase + 1)), Result.OK);
        helper.assertValueEqual((long) f.balance(), 100_000 + sale - purchase, "a purchase that costs less than shown goes through");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aDeadPlayerCantTrade(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.give(new ItemStack(Items.IRON_INGOT, 5));
        f.setStock(Items.IRON_INGOT, 10);
        f.deposit(10_000);
        f.player.setHealth(0);

        f.assertRejectedUnchanged(Result.NOT_ALLOWED, () -> MarketService.tryBuy(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
        f.assertRejectedUnchanged(Result.NOT_ALLOWED, () -> MarketService.trySell(f.player, Items.IRON_INGOT, 1, ANY_PRICE));
        assertRefused(f, Result.NOT_ALLOWED, line(Items.IRON_INGOT, 5, 0));

        // With the market screen still open after death, its packets are ignored.
        f.player.containerMenu = MarketMenu.forCommand();
        try {
            MarketSync.handleTradeRequest(new MarketPayloads.TradeRequest(true, key(Items.IRON_INGOT), 1,
                    buyTotal(f, Items.IRON_INGOT, 1)), f.player);
            MarketSync.handleShipment(request(new MarketPayloads.ShipmentLine(key(Items.IRON_INGOT), 5, 0)), f.player);
        } finally {
            f.player.containerMenu = f.player.inventoryMenu;
        }
        helper.assertValueEqual(f.balance(), 10_000, "nothing paid or charged");
        helper.assertValueEqual(f.count(Items.IRON_INGOT), 5L, "nothing bought or sold");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theMenusInventorySlotsCantBeClicked(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.player.getInventory().items.set(0, new ItemStack(Items.IRON_INGOT, 7));
        f.player.getInventory().items.set(9, new ItemStack(Items.DIAMOND, 3));
        MarketMenu menu = MarketMenu.forTerminal(f.player, helper.absolutePos(BlockPos.ZERO));

        helper.assertValueEqual(menu.slots.size(), MarketMenu.INVENTORY_SLOTS, "one slot per main-inventory slot");
        helper.assertTrue(menu.getSlot(9).getItem().is(Items.DIAMOND), "slots show the player's inventory");
        for (ClickType type : ClickType.values()) {
            menu.clicked(0, 0, type, f.player);
            menu.clicked(9, 1, type, f.player);
        }
        helper.assertTrue(menu.quickMoveStack(f.player, 0).isEmpty(), "nothing quick-moves");
        helper.assertTrue(menu.getCarried().isEmpty(), "nothing picked up");
        helper.assertValueEqual(f.player.getInventory().items.get(0).getCount(), 7, "hotbar slot untouched");
        helper.assertValueEqual(f.player.getInventory().items.get(9).getCount(), 3, "inventory slot untouched");
        helper.assertValueEqual(f.count(Items.IRON_INGOT), 7L, "nothing moved or thrown");
        helper.succeed();
    }
}
