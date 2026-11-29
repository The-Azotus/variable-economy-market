package variableeconomy.market.service;

import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.core.api.AccountId;
import variableeconomy.core.api.AccountRole;
import variableeconomy.core.api.BankResult;
import variableeconomy.core.api.CoreApi;
import variableeconomy.core.api.PaymentResult;
import variableeconomy.core.api.PlayerItems;
import variableeconomy.core.api.Reason;
import variableeconomy.market.api.event.MarketTradeEvent;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.stock.StockLedger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Player trades with the market. Outside this class, stock is written only by admin {@code setstock}, {@code clearstock}
 * and {@code prune}, start-stock seeding ({@code MarketStockData.seed}) and backup restore. Money moves only through
 * core's {@link variableeconomy.core.api.Money}: a sale pays the account, a purchase charges it.
 * <p>
 * Every check runs before anything changes, and once the first change is made no remaining step can fail. That holds
 * because everything runs on the server thread, so nothing else can touch the inventory, stock or bank in between.
 * Only the player's main inventory (hotbar plus the 27 storage slots) is read or written; armor, offhand and modded
 * slots are ignored.
 * <p>
 * Every trade that succeeds posts a {@link MarketTradeEvent} once it is complete.
 */
public final class MarketService {
    private MarketService() {
    }

    /** What a sale's money is, in core's money service. */
    public static final ResourceLocation SALE = ResourceLocation.fromNamespaceAndPath(MarketModule.MOD_ID, "market_sale");
    /** What a purchase's money is, in core's money service. */
    public static final ResourceLocation PURCHASE = ResourceLocation.fromNamespaceAndPath(MarketModule.MOD_ID, "market_purchase");

    public enum Result {
        OK, NOT_LISTED, SELL_DISABLED, BUY_DISABLED, NOT_ENOUGH_ITEMS, NO_STOCK, NO_FUNDS, NO_SPACE, PRICE_CHANGED,
        TOO_LARGE,
        /** A sale would take the stock above its {@code max_stock}, and the item refuses the overflow. */
        STOCK_FULL,
        /** The player may not use the account named for the trade that way, or can't trade right now (dead). */
        NOT_ALLOWED,
        /** The account named for the trade doesn't exist. */
        NO_ACCOUNT,
        /** Quantity was zero or negative. */
        INVALID_QUANTITY,
        /** The item's price couldn't be worked out (its pricing provider failed); nothing changed. */
        PRICING_FAILED,
        /** The world's bank can't be reached. The mod's own bank is always reachable, so this isn't returned today. */
        BANK_UNAVAILABLE
    }

    /**
     * {@code unitPrice} (what the first unit traded at) and {@code total} are in bits, and are zero unless the trade
     * got as far as pricing.
     */
    public record TradeResult(Result result, int quantity, long unitPrice, long total) {
        static TradeResult fail(Result result) {
            return new TradeResult(result, 0, 0, 0);
        }

        public boolean ok() {
            return result == Result.OK;
        }
    }

    /**
     * The total a player was shown for a trade, and how the server's own total must compare with it.
     *
     * @param total    the total shown, in bits
     * @param orBetter false: the totals must be equal. True: the trade also goes through when it is better for the
     *                 player, paying more for a sale or costing less for a purchase.
     */
    public record Expected(long total, boolean orBetter) {
        /** Exactly {@code total}, or null (any total) when empty. */
        @Nullable
        static Expected of(OptionalLong total) {
            return total.isPresent() ? new Expected(total.getAsLong(), false) : null;
        }

        /** {@code total} or anything better for the player: what the market screen sends. */
        public static Expected orBetter(long total) {
            return new Expected(total, true);
        }

        /** Whether the server's {@code actual} total may go ahead; {@code buying} for a purchase. */
        boolean accepts(long actual, boolean buying) {
            if (!orBetter) {
                return actual == total;
            }
            return buying ? actual <= total : actual >= total;
        }
    }

    /**
     * Whether the player can trade at all right now. A dead player can't: the screen may still count as open until
     * they respawn, and anything given to the dead player's inventory would be lost.
     */
    public static boolean canTrade(ServerPlayer player) {
        return player.isAlive() && !player.isRemoved();
    }

    /**
     * An item's current market terms.
     *
     * @param factor    how its price stands against normal right now, 1.0 being normal (for {@code price_factor}, the
     *                  supply/demand factor)
     * @param sellPrice what the market pays for the next unit
     * @param buyPrice  what the market charges for the next unit
     * @param stock     what players can buy; empty means unlimited
     * @param pays      what the market pays for the next unit, exact
     * @param charges   what the market charges for the next unit, exact
     */
    public record Quote(CatalogEntry entry, PricingEngine.Priced priced, double factor, long sellPrice, long buyPrice,
                        OptionalLong stock, java.math.BigDecimal pays, java.math.BigDecimal charges) {
        /** The item's supply-and-demand settings. */
        public PriceModel.Inputs inputs() {
            return priced.context().inputs();
        }
    }

    /** An item's terms now; empty if it isn't listed, or if its price can't be worked out (logged). */
    public static Optional<Quote> quote(MinecraftServer server, Item item) {
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        return MarketCatalog.INSTANCE.get(item).flatMap(entry -> {
            try {
                PricingEngine.Priced priced = PricingEngine.at(market, MarketActivity.get(server), entry, now);
                java.math.BigDecimal pays = PricingEngine.unitPays(priced);
                java.math.BigDecimal charges = PricingEngine.unitCharges(priced);
                return Optional.of(new Quote(entry, priced, PricingEngine.index(priced),
                        pays.setScale(0, java.math.RoundingMode.FLOOR).longValueExact(),
                        charges.setScale(0, java.math.RoundingMode.CEILING).longValueExact(),
                        availableStock(entry, market), pays, charges));
            } catch (variableeconomy.market.api.pricing.PricingException | ArithmeticException e) {
                return Optional.empty();
            }
        });
    }

    /**
     * The supply/demand factor an item trades at right now under {@code price_factor}: stored value, recovered to
     * {@code now}, with the model's limits. 1.0 for an item another provider prices.
     */
    public static double currentFactor(CatalogEntry entry, PriceModel.Inputs inputs, MarketStockData market, long now) {
        double stored = market.factor(entry.itemId(), now, inputs.recovery(), MarketSettings.intervalTicks());
        return PriceModel.effectiveFactor(inputs, stored);
    }

    /**
     * What players can buy of an item: empty for unlimited items, otherwise the stock above its minimum
     * ({@link StockLedger#available}). Unlimited is kept out of band rather than as a sentinel number so it can never
     * leak into stock arithmetic.
     */
    public static OptionalLong availableStock(CatalogEntry entry, MarketStockData market) {
        return StockLedger.available(entry, market);
    }

    /**
     * The player sells {@code qty} of {@code item} to the market. For an unlimited item the player is paid normally,
     * the items leave the game and stored stock is not touched.
     *
     * @param expectedTotal the total the player was shown; empty to accept the current price
     */
    public static TradeResult trySell(ServerPlayer player, Item item, int qty, OptionalLong expectedTotal) {
        requireServerThread(player);
        return trySell(player, item, qty, Expected.of(expectedTotal), CoreApi.accounts().active(player));
    }

    /** The same, paid into {@code account}, which the player must be able to deposit into. */
    public static TradeResult trySell(ServerPlayer player, Item item, int qty, OptionalLong expectedTotal, AccountId account) {
        return trySell(player, item, qty, Expected.of(expectedTotal), account);
    }

    /** The same, with the total the player was shown compared as {@code expected} says; null accepts any total. */
    public static TradeResult trySell(ServerPlayer player, Item item, int qty, @Nullable Expected expected) {
        requireServerThread(player);
        return trySell(player, item, qty, expected, CoreApi.accounts().active(player));
    }

    /** The same, paid into {@code account}. */
    public static TradeResult trySell(ServerPlayer player, Item item, int qty, @Nullable Expected expected, AccountId account) {
        requireServerThread(player);
        Objects.requireNonNull(account, "account");
        SaleCheck check = checkSale(player, item, qty, expected);
        if (check.sale() == null) {
            return check.failure();
        }
        PreparedSale sale = check.sale();
        Result accountCheck = checkAccount(player, account, false, sale.order().total());
        if (accountCheck != Result.OK) {
            return new TradeResult(accountCheck, 0, sale.unitPrice(), sale.order().total());
        }
        MarketEvents.post(applySale(player, sale, account));
        return sale.result();
    }

    /**
     * A sale that passed every check but the account's: what to remove, the order priced, and the state it came from.
     * Valid only within the tick it was checked in, with nothing else changed in between.
     */
    public record PreparedSale(CatalogEntry entry, Item item, int quantity, PricingEngine.Priced priced,
                               PricingEngine.Order order, long now) {
        public long unitPrice() {
            return order.firstUnit();
        }

        public long total() {
            return order.total();
        }

        /** The result once it has gone through. */
        public TradeResult result() {
            return new TradeResult(Result.OK, quantity, unitPrice(), order.total());
        }
    }

    /** A sale's checks: the prepared sale if they passed, otherwise the failure (and {@code sale} is null). */
    public record SaleCheck(@Nullable PreparedSale sale, TradeResult failure) {
        static SaleCheck failed(TradeResult failure) {
            return new SaleCheck(null, failure);
        }
    }

    /**
     * Every check of a sale except the account's, in the order a single sale makes them: the player may trade, the
     * item is listed and unlocked and the market buys it, the quantity, the price, the stock's room, the total shown,
     * and the items held. Changes nothing.
     */
    public static SaleCheck checkSale(ServerPlayer player, Item item, int qty, @Nullable Expected expected) {
        requireServerThread(player);
        if (!canTrade(player)) {
            return SaleCheck.failed(TradeResult.fail(Result.NOT_ALLOWED));
        }
        Optional<CatalogEntry> listing = MarketCatalog.INSTANCE.get(item);
        // A locked item answers exactly as an unlisted one, so the reply doesn't reveal it.
        if (listing.isEmpty() || CoreApi.itemGate().isLocked(player, item)) {
            return SaleCheck.failed(TradeResult.fail(Result.NOT_LISTED));
        }
        CatalogEntry entry = listing.get();
        if (!entry.canSell()) {
            return SaleCheck.failed(TradeResult.fail(Result.SELL_DISABLED));
        }
        Result quantityCheck = checkQuantity(qty);
        if (quantityCheck != Result.OK) {
            return SaleCheck.failed(TradeResult.fail(quantityCheck));
        }

        MarketStockData market = MarketStockData.get(player.server);
        long now = MarketStockData.now(player.server);
        PricingEngine.Priced priced;
        PricingEngine.Order order;
        try {
            priced = PricingEngine.at(market, MarketActivity.get(player.server), entry, now);
            order = PricingEngine.sell(priced, qty);
        } catch (PricingException e) {
            return SaleCheck.failed(TradeResult.fail(Result.PRICING_FAILED));
        }
        long unitPrice = order.firstUnit();
        long stock = market.getStock(entry.itemId());
        Result stockCheck = StockLedger.checkSale(entry, stock, qty);
        if (!fitsBank(order) || stockCheck == Result.TOO_LARGE) {
            return SaleCheck.failed(new TradeResult(Result.TOO_LARGE, 0, unitPrice, 0));
        }
        if (stockCheck != Result.OK) {
            return SaleCheck.failed(new TradeResult(stockCheck, 0, unitPrice, order.total()));
        }
        if (expected != null && !expected.accepts(order.total(), false)) {
            return SaleCheck.failed(new TradeResult(Result.PRICE_CHANGED, 0, unitPrice, order.total()));
        }

        if (PlayerItems.count(player, entry::matches) < qty) {
            return SaleCheck.failed(new TradeResult(Result.NOT_ENOUGH_ITEMS, 0, unitPrice, order.total()));
        }
        return new SaleCheck(new PreparedSale(entry, item, qty, priced, order, now), TradeResult.fail(Result.OK));
    }

    /**
     * Makes a checked sale: takes the items, updates stock, price and the records, and pays {@code account}, whose
     * checks the caller has made ({@link #checkSaleAccount}). Can't fail. Returns the trade's event for the caller to
     * post once its whole change is complete.
     */
    public static MarketTradeEvent applySale(ServerPlayer player, PreparedSale sale, AccountId account) {
        CatalogEntry entry = sale.entry();
        int qty = sale.quantity();
        long total = sale.total();
        MarketStockData market = MarketStockData.get(player.server);
        PlayerItems.remove(player, entry::matches, qty);
        StockLedger.applySale(entry, market, qty);
        boolean moved = commitPrice(market, sale.priced(), sale.order());
        market.recordTrade(entry.itemId(), false, qty, total);
        MarketActivity.get(player.server).record(entry.itemId(), false, qty, total, sale.now());
        if (moved) {
            recordHistoryPoint(player.server, market, entry, sale.now());
        }
        TradeHistory.get(player.server).record(player.getUUID(),
                new TradeHistory.Trade(System.currentTimeMillis(), entry.itemId(), false, qty, total));
        // A sale can be worth nothing (a cheap item with a fee): then nothing is paid.
        PaymentResult paid = total == 0 ? new PaymentResult(BankResult.OK, 0, false)
                : CoreApi.money().pay(player.server, account, total, Reason.by(SALE, player.getUUID()));
        if (!paid.ok()) {
            MarketModule.LOGGER.error("A market sale's payment of {} to {} failed after its checks passed: {}",
                    total, account, paid.result());
        }
        return new MarketTradeEvent(player, account, sale.item(), false, qty, sale.unitPrice(), total);
    }

    /**
     * Whether {@code account} can take {@code total} from the player's sales: it exists, the player may deposit into
     * it, and the payment wouldn't overflow it.
     */
    public static Result checkSaleAccount(ServerPlayer player, AccountId account, long total) {
        return checkAccount(player, account, false, total);
    }

    /**
     * The player buys {@code qty} of {@code item} from the market. An unlimited item never runs out of stock, and
     * its stored stock is not touched. With the server's {@code partial_purchases} on, an order above the available
     * stock buys what there is instead of failing with {@code NO_STOCK}.
     *
     * @param expectedTotal the total the player was shown; empty to accept the current price
     */
    public static TradeResult tryBuy(ServerPlayer player, Item item, int qty, OptionalLong expectedTotal) {
        requireServerThread(player);
        return tryBuy(player, item, qty, Expected.of(expectedTotal), CoreApi.accounts().active(player));
    }

    /** The same, paid from {@code account}, which the player must be able to spend from. */
    public static TradeResult tryBuy(ServerPlayer player, Item item, int qty, OptionalLong expectedTotal, AccountId account) {
        return tryBuy(player, item, qty, Expected.of(expectedTotal), account);
    }

    /** The same, with the total the player was shown compared as {@code expected} says; null accepts any total. */
    public static TradeResult tryBuy(ServerPlayer player, Item item, int qty, @Nullable Expected expected) {
        requireServerThread(player);
        return tryBuy(player, item, qty, expected, CoreApi.accounts().active(player));
    }

    /** The same, paid from {@code account}. */
    public static TradeResult tryBuy(ServerPlayer player, Item item, int qty, @Nullable Expected expected, AccountId account) {
        requireServerThread(player);
        Objects.requireNonNull(account, "account");
        if (!canTrade(player)) {
            return TradeResult.fail(Result.NOT_ALLOWED);
        }
        Optional<CatalogEntry> listing = MarketCatalog.INSTANCE.get(item);
        // A locked item answers exactly as an unlisted one, so the reply doesn't reveal it.
        if (listing.isEmpty() || CoreApi.itemGate().isLocked(player, item)) {
            return TradeResult.fail(Result.NOT_LISTED);
        }
        CatalogEntry entry = listing.get();
        if (!entry.canBuy()) {
            return TradeResult.fail(Result.BUY_DISABLED);
        }
        Result quantityCheck = checkQuantity(qty);
        if (quantityCheck != Result.OK) {
            return TradeResult.fail(quantityCheck);
        }

        MarketStockData market = MarketStockData.get(player.server);
        long stock = market.getStock(entry.itemId());
        OptionalLong available = StockLedger.available(entry, stock);
        if (MarketSettings.partialPurchases() && available.isPresent() && available.getAsLong() > 0 && available.getAsLong() < qty) {
            // The server allows buying what there is: the order shrinks to the available stock.
            qty = (int) available.getAsLong();
        }
        long now = MarketStockData.now(player.server);
        PricingEngine.Priced priced;
        PricingEngine.Order order;
        try {
            priced = PricingEngine.at(market, MarketActivity.get(player.server), entry, now);
            order = PricingEngine.buy(priced, qty);
        } catch (PricingException e) {
            return TradeResult.fail(Result.PRICING_FAILED);
        }
        long unitPrice = order.firstUnit();
        if (!fitsBank(order)) {
            return new TradeResult(Result.TOO_LARGE, 0, unitPrice, 0);
        }
        if (expected != null && !expected.accepts(order.total(), true)) {
            return new TradeResult(Result.PRICE_CHANGED, 0, unitPrice, order.total());
        }

        if (StockLedger.checkPurchase(entry, stock, qty) != Result.OK) {
            return new TradeResult(Result.NO_STOCK, 0, unitPrice, order.total());
        }
        ItemStack fresh = new ItemStack(entry.item());
        if (PlayerItems.room(player, fresh) < qty) {
            return new TradeResult(Result.NO_SPACE, 0, unitPrice, order.total());
        }
        Result accountCheck = checkAccount(player, account, true, order.total());
        if (accountCheck != Result.OK) {
            return new TradeResult(accountCheck, 0, unitPrice, order.total());
        }
        // The charge is itself the funds check: it changes nothing unless it succeeds.
        PaymentResult charged = order.total() == 0 ? new PaymentResult(BankResult.OK, 0, false)
                : CoreApi.money().charge(player.server, account, order.total(), Reason.by(PURCHASE, player.getUUID()));
        if (!charged.ok()) {
            return new TradeResult(fromBank(charged.result()), 0, unitPrice, order.total());
        }

        // Money has been taken. Everything below always succeeds: stock and space were checked above.
        StockLedger.applyPurchase(entry, market, qty);
        boolean moved = commitPrice(market, priced, order);
        market.recordTrade(entry.itemId(), true, qty, order.total());
        MarketActivity.get(player.server).record(entry.itemId(), true, qty, order.total(), now);
        if (moved) {
            recordHistoryPoint(player.server, market, entry, now);
        }
        TradeHistory.get(player.server).record(player.getUUID(),
                new TradeHistory.Trade(System.currentTimeMillis(), entry.itemId(), true, qty, order.total()));
        PlayerItems.insert(player, fresh, qty);
        MarketEvents.post(new MarketTradeEvent(player, account, item, true, qty, unitPrice, order.total()));
        return new TradeResult(Result.OK, qty, unitPrice, order.total());
    }

    /**
     * Whether {@code account} can take this trade's money: it exists, the player may deposit into it (a sale) or spend
     * from it ({@code spending}, a purchase), and a sale's payment wouldn't overflow it. A purchase's funds are checked
     * by the charge itself.
     */
    private static Result checkAccount(ServerPlayer player, AccountId account, boolean spending, long total) {
        Optional<AccountRole> role = CoreApi.accounts().role(player.server, account, player.getUUID());
        if (role.isEmpty()) {
            return CoreApi.accounts().get(player.server, account).isPresent() ? Result.NOT_ALLOWED : Result.NO_ACCOUNT;
        }
        if (spending ? !role.get().canSpend() : !role.get().canDeposit()) {
            return Result.NOT_ALLOWED;
        }
        OptionalLong balance = CoreApi.money().balance(player.server, account);
        if (balance.isEmpty()) {
            return Result.BANK_UNAVAILABLE;
        }
        return !spending && balance.getAsLong() > Long.MAX_VALUE - total ? Result.TOO_LARGE : Result.OK;
    }

    /** A money result that refused a purchase, as the market's own. */
    private static Result fromBank(BankResult result) {
        return switch (result) {
            case NO_FUNDS -> Result.NO_FUNDS;
            case NO_ACCOUNT -> Result.NO_ACCOUNT;
            case NOT_ALLOWED -> Result.NOT_ALLOWED;
            case TOO_LARGE -> Result.TOO_LARGE;
            default -> Result.BANK_UNAVAILABLE;
        };
    }

    /** Saves the pricing state an order left behind; whether it changed. Can't fail. */
    private static boolean commitPrice(MarketStockData market, PricingEngine.Priced priced, PricingEngine.Order order) {
        return priced.entry().dynamic() && PricingEngine.commit(market, priced, order);
    }

    /**
     * Adds the item's price as it stands now (after the stock and records of a trade) to its history: the index and
     * the next unit's payout and charge. Can't fail: a price that can't be worked out (already logged) adds no point.
     */
    private static void recordHistoryPoint(MinecraftServer server, MarketStockData market, CatalogEntry entry, long now) {
        try {
            PricingEngine.Priced priced = PricingEngine.at(market, MarketActivity.get(server), entry, now);
            market.recordHistory(entry.itemId(), PricingEngine.index(priced), PricingEngine.unitPays(priced).doubleValue(),
                    PricingEngine.unitCharges(priced).doubleValue(), now, MarketSettings.intervalTicks());
        } catch (RuntimeException e) {
            // The history simply skips this point (it runs inside trades, after their changes, so it may not throw).
        }
    }

    /** Adds a listed item's price now to its price history, as after a trade: for an admin's change to its stock. */
    public static void recordHistoryPoint(MinecraftServer server, CatalogEntry entry) {
        recordHistoryPoint(server, MarketStockData.get(server), entry, MarketStockData.now(server));
    }

    /**
     * Adds every dynamic listed item's price to its price history. Called at each recovery
     * step, so the history shows recovery as well as trades.
     */
    public static void sampleHistory(MinecraftServer server) {
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        for (CatalogEntry entry : MarketCatalog.INSTANCE.entries()) {
            if (entry.dynamic()) {
                recordHistoryPoint(server, market, entry, now);
            }
        }
    }

    /**
     * Forgets stored pricing states of listed items that have fully recovered to rest, which is how an untouched item
     * is stored anyway. Prices don't change; recovery steps just stop resending those items. Called after each step.
     */
    public static void pruneRecovered(MinecraftServer server) {
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        for (ResourceLocation id : List.copyOf(market.pricesView().keySet())) {
            BuiltInRegistries.ITEM.getOptional(id).flatMap(MarketCatalog.INSTANCE::get).ifPresent(entry -> {
                try {
                    PricingEngine.Priced priced = PricingEngine.at(market, MarketActivity.get(server), entry, now);
                    if (market.price(id).map(p -> p.provider().equals(priced.provider().id())).orElse(false)
                            && priced.stored().equals(priced.provider().rest(priced.context()))) {
                        market.setPrice(id, null);
                    }
                } catch (RuntimeException e) {
                    // A provider that fails here keeps its state; the engine logs its pricing failures.
                }
            });
        }
    }

    /**
     * The least one unit could ever cost to buy from the market, unrounded; empty if the market doesn't sell it.
     * Unlimited items never charge less than {@code min_buy_markup} over base. A finite dynamic item's price never
     * falls below its floor, or below its factor now if a raised floor hasn't caught up with it yet.
     *
     * @param factor the item's factor now
     */
    public static Optional<java.math.BigDecimal> lowestUnitBuyPrice(CatalogEntry entry, PriceModel.Inputs in, double factor) {
        if (!entry.canBuy()) {
            return Optional.empty();
        }
        java.math.BigDecimal base = java.math.BigDecimal.valueOf(in.basePrice());
        if (in.unlimited()) {
            return Optional.of(base.multiply(java.math.BigDecimal.ONE.add(java.math.BigDecimal.valueOf(in.minBuyMarkup()))));
        }
        double lowest = in.dynamic() ? Math.min(in.floor(), factor) : 1.0;
        return Optional.of(base.multiply(java.math.BigDecimal.ONE.add(java.math.BigDecimal.valueOf(in.markup())))
                .multiply(java.math.BigDecimal.valueOf(lowest)));
    }

    /** Whether an order total could be counted: it didn't overflow a {@code long}. */
    private static boolean fitsBank(PricingEngine.Order order) {
        return !order.overflow();
    }

    /** {@code unitPrice × qty}, or empty if it would overflow a {@code long}. */
    public static OptionalLong checkedTotal(long unitPrice, int qty) {
        try {
            return OptionalLong.of(Math.multiplyExact(unitPrice, (long) qty));
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    static Result checkQuantity(int qty) {
        if (qty <= 0) {
            return Result.INVALID_QUANTITY;
        }
        return qty > MarketSettings.maxQuantityPerRequest() ? Result.TOO_LARGE : Result.OK;
    }

    static void requireServerThread(ServerPlayer player) {
        if (!player.server.isSameThread()) {
            throw new IllegalStateException("Market transactions must run on the server thread");
        }
    }

    /** How many copies of a listed item the player could sell right now. */
    public static long heldCount(ServerPlayer player, CatalogEntry entry) {
        return PlayerItems.count(player, entry::matches);
    }
}
