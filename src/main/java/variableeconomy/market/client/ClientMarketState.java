package variableeconomy.market.client;

import variableeconomy.market.MarketModule;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.MarketService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the client knows about the market, filled only from server packets. Display only: every trade is re-checked
 * on the server. The catalog rows are kept for the whole session so item tooltips can show market prices.
 * Render thread only. Deliberately uses no client-only classes, so the network code can reference it on both sides.
 */
public final class ClientMarketState {
    /** The server's default order limit, used until the first snapshot arrives. */
    private static final int DEFAULT_MAX_QUANTITY = 640;

    private static final Map<ResourceLocation, MarketPayloads.Row> rows = new LinkedHashMap<>();
    /** The server's totals for items recently shown, most recently used last; dropped when an item's row changes. */
    private static final Map<ResourceLocation, MarketPayloads.QuoteTable> quotes = new LinkedHashMap<>(16, 0.75f, true);
    private static final int QUOTES_KEPT = 64;
    /** Quote requests on their way, with when they were sent; asked again if no answer comes within a second. */
    private static final Map<ResourceLocation, Long> pendingQuotes = new java.util.HashMap<>();
    private static final long QUOTE_RETRY_MS = 1000;
    private static MarketPayloads.PlayerState player = emptyPlayer();
    private static int maxQuantity = DEFAULT_MAX_QUANTITY;
    private static boolean bulkSelling = true;
    private static boolean partialPurchases;
    private static MarketPayloads.Categories categories = new MarketPayloads.Categories(List.of(), List.of());
    /** The market's recent-trades feed, once the screen has asked for it. */
    @Nullable
    private static MarketPayloads.Feed feed;
    private static Component status = Component.empty();
    private static boolean statusIsError;
    private static int version;
    @Nullable
    private static MarketPayloads.History history;
    /** The last trade request sent, so a "price changed" reply can show the old total next to the new one. */
    @Nullable
    private static MarketPayloads.TradeRequest lastRequest;
    /** The Shipping Bin's last answer, until the screen takes it. */
    @Nullable
    private static MarketPayloads.ShipmentOutcome shipmentOutcome;
    /** This player's recent trades, once the screen has asked for them. */
    @Nullable
    private static MarketPayloads.Trades trades;

    private ClientMarketState() {
    }

    private static MarketPayloads.PlayerState emptyPlayer() {
        return new MarketPayloads.PlayerState(0, Map.of(), 0, Map.of());
    }

    public static void applySnapshot(MarketPayloads.Snapshot snapshot) {
        rows.clear();
        quotes.clear();
        pendingQuotes.clear();
        snapshot.rows().forEach(row -> rows.put(row.item(), row));
        maxQuantity = snapshot.maxQuantity();
        bulkSelling = snapshot.bulkSelling();
        partialPurchases = snapshot.partialPurchases();
        categories = snapshot.categories();
        MarketModule.LOGGER.debug("Market snapshot: {} rows, order limit {}", rows.size(), maxQuantity);
        version++;
    }

    public static void applyRow(MarketPayloads.Row row) {
        MarketModule.LOGGER.debug("Market row update: {} stock={} sell={} buy={}", row.item(), row.stock(), row.sellPrice(), row.buyPrice());
        rows.put(row.item(), row);
        // The price or stock moved, so the totals are out of date: they're asked for again when next shown.
        quotes.remove(row.item());
        pendingQuotes.remove(row.item());
        version++;
    }

    public static void applyQuote(MarketPayloads.QuoteTable table) {
        quotes.put(table.item(), table);
        pendingQuotes.remove(table.item());
        while (quotes.size() > QUOTES_KEPT) {
            quotes.remove(quotes.keySet().iterator().next());
        }
        version++;
    }

    /**
     * The server's totals for an item, if they've arrived; otherwise empty, and they're asked for (once a second at
     * most). Display only: the trade is priced again on the server.
     */
    public static java.util.Optional<MarketPayloads.QuoteTable> quote(ResourceLocation item) {
        MarketPayloads.QuoteTable table = quotes.get(item);
        if (table != null) {
            return java.util.Optional.of(table);
        }
        long now = System.currentTimeMillis();
        Long sent = pendingQuotes.get(item);
        if (rows.containsKey(item) && (sent == null || now - sent > QUOTE_RETRY_MS)) {
            pendingQuotes.put(item, now);
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(new MarketPayloads.QuoteRequest(item));
        }
        return java.util.Optional.empty();
    }

    /** The total for selling {@code qty} of an item, once the server has quoted it. */
    public static java.util.OptionalLong sellTotal(ResourceLocation item, int qty) {
        return quote(item).map(table -> table.sellTotal(qty)).orElse(java.util.OptionalLong.empty());
    }

    /** The total for buying {@code qty} of an item, once the server has quoted it. */
    public static java.util.OptionalLong buyTotal(ResourceLocation item, int qty) {
        return quote(item).map(table -> table.buyTotal(qty)).orElse(java.util.OptionalLong.empty());
    }

    public static void applyPlayerState(MarketPayloads.PlayerState state) {
        MarketModule.LOGGER.debug("Market player state: balance={} held={} emptySlots={}", state.balance(), state.held(), state.emptySlots());
        player = new MarketPayloads.PlayerState(state.balance(), Map.copyOf(state.held()), state.emptySlots(),
                Map.copyOf(state.stackRoom()));
        version++;
    }

    public static void applyTrades(MarketPayloads.Trades received) {
        trades = received;
        version++;
    }

    /** The player's recent trades, newest first, or null until they've been received. */
    @Nullable
    public static MarketPayloads.Trades trades() {
        return trades;
    }

    /** Remembers a request as it is sent. */
    public static void sent(MarketPayloads.TradeRequest request) {
        lastRequest = request;
    }

    public static void applyOutcome(MarketPayloads.TradeOutcome outcome) {
        MarketModule.LOGGER.debug("Market trade outcome: {}", outcome);
        Component itemName = BuiltInRegistries.ITEM.get(outcome.item()).getDescription();
        if (outcome.result() == MarketService.Result.OK) {
            status = Component.translatable(outcome.buy() ? "screen.variable_economy_market.bought" : "screen.variable_economy_market.sold",
                    outcome.quantity(), itemName, PriceFormat.money(PriceFormat.amount(outcome.total())));
            statusIsError = false;
        } else if (outcome.result() == MarketService.Result.PRICE_CHANGED) {
            // The server also sent the refreshed row, so the button already shows the new total.
            MarketPayloads.TradeRequest request = lastRequest;
            status = request != null && request.buy() == outcome.buy() && request.item().equals(outcome.item())
                    ? Component.translatable("screen.variable_economy_market.price_changed_from_to",
                            PriceFormat.money(PriceFormat.amount(request.quotedTotal())),
                            PriceFormat.money(PriceFormat.amount(outcome.total())))
                    : Component.translatable("screen.variable_economy_market.price_changed_to",
                            PriceFormat.money(PriceFormat.amount(outcome.total())));
            statusIsError = true;
        } else {
            status = Component.translatable("screen.variable_economy_market.result." + outcome.result().name().toLowerCase(Locale.ROOT));
            statusIsError = true;
        }
        version++;
    }

    /**
     * The answer to a Shipping Bin sale: a summary on the status line; the screen takes the whole answer for the bin.
     */
    public static void applyShipmentOutcome(MarketPayloads.ShipmentOutcome outcome) {
        MarketModule.LOGGER.debug("Market shipment outcome: {}", outcome);
        shipmentOutcome = outcome;
        if (outcome.ok()) {
            long items = 0;
            int leftOut = 0;
            for (variableeconomy.market.service.ShipmentService.LineOutcome line : outcome.lines()) {
                if (line.result() == MarketService.Result.OK) {
                    items += line.quantity();
                } else {
                    leftOut++;
                }
            }
            status = leftOut == 0
                    ? Component.translatable("screen.variable_economy_market.bin.sold", PriceFormat.amount(items),
                            PriceFormat.money(PriceFormat.amount(outcome.paid())))
                    : Component.translatable("screen.variable_economy_market.bin.sold_some", PriceFormat.amount(items),
                            PriceFormat.money(PriceFormat.amount(outcome.paid())), leftOut);
            statusIsError = false;
        } else {
            status = outcome.result() == MarketService.Result.PRICE_CHANGED
                    ? Component.translatable("screen.variable_economy_market.bin.price_changed")
                    : Component.translatable("screen.variable_economy_market.bin.refused",
                            Component.translatable("screen.variable_economy_market.result." + outcome.result().name().toLowerCase(Locale.ROOT)));
            statusIsError = true;
        }
        version++;
    }

    /** The Shipping Bin's last answer, once; null if there is none waiting. */
    @Nullable
    public static MarketPayloads.ShipmentOutcome takeShipmentOutcome() {
        MarketPayloads.ShipmentOutcome outcome = shipmentOutcome;
        shipmentOutcome = null;
        return outcome;
    }

    public static void applyFeed(MarketPayloads.Feed received) {
        feed = received;
        version++;
    }

    /** The market's recent-trades feed, or null until it's been received. */
    @Nullable
    public static MarketPayloads.Feed feed() {
        return feed;
    }

    /** Units of an item bought and sold in the feed's window (four hours); 0 if it isn't in the feed. */
    public static long traded(ResourceLocation item) {
        MarketPayloads.Feed received = feed;
        if (received == null) {
            return 0;
        }
        for (MarketPayloads.FeedEntry entry : received.entries()) {
            if (entry.item().equals(item)) {
                return entry.bought() + entry.sold();
            }
        }
        return 0;
    }

    /** The feed's line for an item, if it's in the feed. */
    public static java.util.Optional<MarketPayloads.FeedEntry> feedEntry(ResourceLocation item) {
        MarketPayloads.Feed received = feed;
        if (received == null) {
            return java.util.Optional.empty();
        }
        return received.entries().stream().filter(e -> e.item().equals(item)).findFirst();
    }

    /** A message from the screen itself on the status line. */
    public static void note(Component message, boolean error) {
        status = message;
        statusIsError = error;
        version++;
    }

    /** Only the most recently requested item's history is kept: the screen shows one at a time. */
    public static void applyHistory(MarketPayloads.History received) {
        history = received;
        version++;
    }

    /** The history for {@code item}, if that's the one last received. */
    @Nullable
    public static MarketPayloads.History history(ResourceLocation item) {
        return history != null && history.item().equals(item) ? history : null;
    }

    /** When the market screen closes. The catalog is kept: item tooltips use it with the screen closed. */
    public static void clear() {
        history = null;
        player = emptyPlayer();
        lastRequest = null;
        shipmentOutcome = null;
        trades = null;
        feed = null;
        status = Component.empty();
        statusIsError = false;
        version++;
    }

    /** When leaving a server: forget its catalog too. */
    public static void reset() {
        clear();
        rows.clear();
        quotes.clear();
        pendingQuotes.clear();
        maxQuantity = DEFAULT_MAX_QUANTITY;
        bulkSelling = true;
        partialPurchases = false;
        categories = new MarketPayloads.Categories(List.of(), List.of());
    }

    public static Map<ResourceLocation, MarketPayloads.Row> rows() {
        return rows;
    }

    public static int held(ResourceLocation item) {
        return player.held().getOrDefault(item, 0);
    }

    /** Room in the main inventory for {@code item}, counted as the server counts it for a purchase. */
    public static long room(ResourceLocation item, int maxStackSize) {
        return player.room(item, maxStackSize);
    }

    /** The balance of the account the player uses. */
    public static long balance() {
        return player.balance();
    }

    /** Whether the balance looks enough for {@code total}. The server checks again. */
    public static boolean looksAffordable(long total) {
        return player.balance() >= total;
    }

    /** Whether the server lets players sell the Shipping Bin (its {@code bulk_selling}). */
    public static boolean bulkSelling() {
        return bulkSelling;
    }

    /** Whether a purchase above the stock buys what there is (the server's {@code partial_purchases}). */
    public static boolean partialPurchases() {
        return partialPurchases;
    }

    /** The screen's categories, as the server last sent them. */
    public static MarketPayloads.Categories categories() {
        return categories;
    }

    /** The server's limit on one order's quantity. */
    public static int maxQuantity() {
        return maxQuantity;
    }

    public static Component status() {
        return status;
    }

    public static boolean statusIsError() {
        return statusIsError;
    }

    /** Bumped on every change so the screen knows when to rebuild its filtered list. */
    public static int version() {
        return version;
    }
}
