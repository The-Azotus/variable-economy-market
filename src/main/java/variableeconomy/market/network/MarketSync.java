package variableeconomy.market.network;

import variableeconomy.market.MarketSettings;
import variableeconomy.market.MarketModule;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.core.api.AccountId;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.stock.StockLedger;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.service.ShipmentService;
import variableeconomy.market.menu.MarketMenu;
import variableeconomy.market.service.MarketService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/**
 * Server side: keeps every player's copy of the catalog, and every open market screen, up to date. Each player is
 * sent only the items they have unlocked (core's item gate); when nothing can be locked, everyone gets the same.
 * Server thread only.
 */
public final class MarketSync {
    /** How often to re-check viewers' balance and held items for changes made outside the market (pickups, the bank). */
    private static final int PLAYER_STATE_INTERVAL_TICKS = 20;

    private static final Map<UUID, MarketPayloads.PlayerState> lastSentState = new HashMap<>();
    /** Players whose locks changed, so what they can see may have; their catalog is resent on the next tick. */
    private static final Set<UUID> staleCatalogs = new HashSet<>();
    private static boolean allCatalogsStale;

    private MarketSync() {
    }

    public static List<ServerPlayer> viewers(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream()
                .filter(p -> p.containerMenu instanceof MarketMenu)
                .toList();
    }

    /** Whether the player has a market screen open that may still trade: a dead player's screen may not. */
    private static boolean viewing(ServerPlayer player) {
        return player.containerMenu instanceof MarketMenu menu && menu.stillValid(player) && MarketService.canTrade(player);
    }

    /** Call right after the market screen opens. */
    public static void sendFullState(ServerPlayer player) {
        // A newly opened screen starts empty, so resend even if nothing changed since the last send.
        lastSentState.remove(player.getUUID());
        sendCatalog(player);
        sendPlayerState(player);
    }

    /** After a catalog reload: prices or listings may have changed for everyone. */
    public static void broadcastSnapshot(MinecraftServer server) {
        // Every player keeps the catalog, so item tooltips can show what the market pays.
        if (CoreApi.itemGate().canLockAnything()) {
            server.getPlayerList().getPlayers().forEach(MarketSync::sendCatalog);
        } else {
            PacketDistributor.sendToAllPlayers(snapshot(server, null));
        }
        viewers(server).forEach(MarketSync::sendPlayerState);
    }

    /** The catalog for one player, e.g. on joining; their tooltips need it even with the market closed. */
    public static void sendCatalog(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, catalogFor(player));
    }

    /**
     * After a player's locks changed, or null for any player's. Their catalog is resent on the next tick, so a burst
     * of changes (logging in, joining a team) sends it once.
     */
    public static void stagesChanged(@Nullable ServerPlayer player) {
        if (player == null) {
            allCatalogsStale = true;
        } else {
            staleCatalogs.add(player.getUUID());
        }
    }

    /** After an item's stock or price changed: every player who can see it gets the new row in the same tick. */
    public static void broadcastRow(MinecraftServer server, Item item) {
        row(server, item).ifPresent(row -> {
            MarketModule.LOGGER.debug("Market row update for {} (stock {}, price index {})", row.item(), row.stock(), row.index());
            MarketPayloads.RowUpdate update = new MarketPayloads.RowUpdate(List.of(row));
            if (!CoreApi.itemGate().canLockAnything()) {
                PacketDistributor.sendToAllPlayers(update);
                return;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!CoreApi.itemGate().isLocked(player, item)) {
                    PacketDistributor.sendToPlayer(player, update);
                }
            }
        });
    }

    /** At a recovery step only items whose price is away from base can have moved, so send just those. */
    private static void broadcastRecoveredRows(MinecraftServer server) {
        Map<Item, MarketPayloads.Row> rows = new HashMap<>();
        for (ResourceLocation id : MarketStockData.get(server).pricesView().keySet()) {
            BuiltInRegistries.ITEM.getOptional(id).ifPresent(item -> row(server, item).ifPresent(row -> rows.put(item, row)));
        }
        if (rows.isEmpty()) {
            return;
        }
        if (!CoreApi.itemGate().canLockAnything()) {
            PacketDistributor.sendToAllPlayers(new MarketPayloads.RowUpdate(List.copyOf(rows.values())));
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            List<MarketPayloads.Row> visible = rows.entrySet().stream()
                    .filter(e -> !CoreApi.itemGate().isLocked(player, e.getKey()))
                    .map(Map.Entry::getValue)
                    .toList();
            if (!visible.isEmpty()) {
                PacketDistributor.sendToPlayer(player, new MarketPayloads.RowUpdate(visible));
            }
        }
    }

    /** Resends the catalog to players whose locks changed since the last tick. */
    private static void resendStaleCatalogs(MinecraftServer server) {
        if (!allCatalogsStale && staleCatalogs.isEmpty()) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (allCatalogsStale || staleCatalogs.contains(player.getUUID())) {
                sendCatalog(player);
            }
        }
        allCatalogsStale = false;
        staleCatalogs.clear();
    }

    /** Sends a viewer their balance and held counts, but only if they changed since the last send. */
    public static void sendPlayerState(ServerPlayer player) {
        MarketPayloads.PlayerState state = playerState(player);
        if (!state.equals(lastSentState.get(player.getUUID()))) {
            lastSentState.put(player.getUUID(), state);
            PacketDistributor.sendToPlayer(player, state);
        }
    }

    /** After an account's balance changed: viewers who use that account see it at once. */
    public static void balanceChanged(MinecraftServer server, AccountId account) {
        for (ServerPlayer viewer : viewers(server)) {
            if (CoreApi.accounts().active(viewer).equals(account)) {
                sendPlayerState(viewer);
            }
        }
    }

    public static void tick(MinecraftServer server) {
        quotesThisTick.clear();
        resendStaleCatalogs(server);
        // Recovery steps happen server-wide at interval boundaries; refresh open screens when any price moved.
        long now = MarketStockData.now(server);
        if (now % MarketSettings.intervalTicks() == 0) {
            broadcastRecoveredRows(server);
        }
        if (server.getTickCount() % PLAYER_STATE_INTERVAL_TICKS != 0) {
            return;
        }
        List<ServerPlayer> viewers = viewers(server);
        Set<UUID> open = new HashSet<>();
        viewers.forEach(v -> open.add(v.getUUID()));
        lastSentState.keySet().retainAll(open);
        viewers.forEach(MarketSync::sendPlayerState);
    }

    // ---- Requests --------------------------------------------------------------------------------------------

    public static void handleTradeRequest(MarketPayloads.TradeRequest request, ServerPlayer player) {
        // Only trade from an open market screen; anything else is a stale or forged packet.
        if (!viewing(player)) {
            return;
        }
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(request.item());
        MarketService.TradeResult result = trade(player, request);

        PacketDistributor.sendToPlayer(player, new MarketPayloads.TradeOutcome(
                request.buy(), request.item(), result.result(), result.quantity(), result.total()));
        if (item.isPresent()) {
            if (result.ok()) {
                broadcastRow(player.server, item.get());
                sendTrades(player);
            } else if (!CoreApi.itemGate().isLocked(player, item.get())) {
                // A rejected trade usually means the client's view is stale (price, stock), so refresh just this row,
                // unless the player can't see it.
                row(player.server, item.get()).ifPresent(row ->
                        PacketDistributor.sendToPlayer(player, new MarketPayloads.RowUpdate(List.of(row))));
            }
        }
        sendPlayerState(player);
    }

    /** Sells the Shipping Bin for a player whose market screen is open, all or nothing, then answers them. */
    public static void handleShipment(MarketPayloads.ShipmentRequest request, ServerPlayer player) {
        if (!viewing(player)) {
            return;
        }
        ShipmentService.Outcome outcome = shipment(player, request);
        PacketDistributor.sendToPlayer(player, MarketPayloads.ShipmentOutcome.of(outcome));
        for (ShipmentService.LineOutcome line : outcome.lines()) {
            Optional<Item> item = BuiltInRegistries.ITEM.getOptional(line.item());
            if (item.isEmpty()) {
                continue;
            }
            if (outcome.ok() && line.result() == MarketService.Result.OK) {
                broadcastRow(player.server, item.get());
            } else if (!CoreApi.itemGate().isLocked(player, item.get())) {
                // As for a single trade: the client's view of a refused item is probably stale, so refresh its row.
                row(player.server, item.get()).ifPresent(row ->
                        PacketDistributor.sendToPlayer(player, new MarketPayloads.RowUpdate(List.of(row))));
            }
        }
        if (outcome.ok()) {
            sendTrades(player);
        }
        sendPlayerState(player);
    }

    /** A Shipping Bin request sold through {@link ShipmentService}. */
    /** Makes a screen's trade request, without answering it. */
    public static MarketService.TradeResult trade(ServerPlayer player, MarketPayloads.TradeRequest request) {
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(request.item());
        if (item.isEmpty()) {
            return new MarketService.TradeResult(MarketService.Result.NOT_LISTED, 0, 0, 0);
        }
        if (request.buy()) {
            return MarketService.tryBuy(player, item.get(), request.quantity(), MarketService.Expected.orBetter(request.quotedTotal()));
        }
        if (!MarketSettings.bulkSelling()) {
            // The screen sells only from the Shipping Bin, which the server config can turn off.
            return new MarketService.TradeResult(MarketService.Result.SELL_DISABLED, 0, 0, 0);
        }
        return MarketService.trySell(player, item.get(), request.quantity(), MarketService.Expected.orBetter(request.quotedTotal()));
    }

    public static ShipmentService.Outcome shipment(ServerPlayer player, MarketPayloads.ShipmentRequest request) {
        List<ShipmentService.Line> lines = request.lines().stream()
                .map(line -> new ShipmentService.Line(line.item(), line.quantity(), line.quotedTotal()))
                .toList();
        return ShipmentService.sell(player, lines);
    }

    /** Answers a feed request from an open market screen. */
    static void handleFeedRequest(ServerPlayer player) {
        if (viewing(player)) {
            PacketDistributor.sendToPlayer(player, feed(player));
        }
    }

    /**
     * The items most recently traded with the market, as {@code player} may see them: listed, and not locked for
     * them. Counts and prices only; who traded is never kept.
     */
    public static MarketPayloads.Feed feed(ServerPlayer player) {
        long now = MarketStockData.now(player.server);
        List<MarketPayloads.FeedEntry> entries = new ArrayList<>();
        // Ask for more than fit, since some may be hidden from this player.
        for (MarketActivity.Recent recent : MarketActivity.get(player.server).recent(now, MarketPayloads.MAX_FEED * 4)) {
            Optional<Item> item = BuiltInRegistries.ITEM.getOptional(recent.item());
            if (item.isEmpty() || MarketCatalog.INSTANCE.get(item.get()).isEmpty() || CoreApi.itemGate().isLocked(player, item.get())) {
                continue;
            }
            entries.add(new MarketPayloads.FeedEntry(recent.item(), recent.lastMinute(), recent.bought(), recent.sold(),
                    Optional.ofNullable(recent.lastSell()), Optional.ofNullable(recent.lastBuy())));
            if (entries.size() >= MarketPayloads.MAX_FEED) {
                break;
            }
        }
        return new MarketPayloads.Feed(MarketActivity.minute(now), entries);
    }

    static void handleTradesRequest(ServerPlayer player) {
        if (viewing(player)) {
            sendTrades(player);
        }
    }

    /** The player's own recent trades; nobody else's are ever sent. */
    public static void sendTrades(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, new MarketPayloads.Trades(System.currentTimeMillis(),
                TradeHistory.get(player.server).recent(player.getUUID())));
    }

    static void handleHistoryRequest(MarketPayloads.HistoryRequest request, ServerPlayer player) {
        if (!viewing(player)) {
            return;
        }
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(request.item());
        if (item.isEmpty() || CoreApi.itemGate().isLocked(player, item.get())) {
            return;
        }
        MarketStockData.History history = MarketStockData.get(player.server).history(request.item());
        PacketDistributor.sendToPlayer(player, new MarketPayloads.History(request.item(), MarketStockData.now(player.server),
                history.ticks(), history.factors(), history.pays(), history.charges()));
    }

    // ---- What is sent ----------------------------------------------------------------------------------------

    /** The catalog as {@code player} may see it. */
    public static MarketPayloads.Snapshot catalogFor(ServerPlayer player) {
        return snapshot(player.server, CoreApi.itemGate().canLockAnything() ? player : null);
    }

    /** Every listed item, or only those {@code viewer} has unlocked. */
    private static MarketPayloads.Snapshot snapshot(MinecraftServer server, @Nullable ServerPlayer viewer) {
        List<MarketPayloads.Row> rows = new ArrayList<>();
        for (CatalogEntry entry : MarketCatalog.INSTANCE.entries()) {
            if (viewer == null || !CoreApi.itemGate().isLocked(viewer, entry.item())) {
                row(server, entry.item()).ifPresent(rows::add);
            }
        }
        return new MarketPayloads.Snapshot(rows, MarketSettings.maxQuantityPerRequest(), MarketSettings.bulkSelling(),
                MarketSettings.partialPurchases(),
                new MarketPayloads.Categories(MarketSettings.categories(), MarketSettings.creativeTabFallback()));
    }

    private static Optional<MarketPayloads.Row> row(MinecraftServer server, Item item) {
        MarketStockData market = MarketStockData.get(server);
        return MarketService.quote(server, item).map(q -> new MarketPayloads.Row(
                q.entry().itemId(), q.entry().canSell(), q.entry().canBuy(), q.stock(), q.pays(), q.charges(), q.factor(),
                StockLedger.room(q.entry(), market),
                q.entry().unlimitedStock() ? OptionalLong.empty() : q.entry().stock().maxStock()));
    }

    /** Quote tables a player may still ask for this tick; tooltips ask as the mouse moves, so this keeps it cheap. */
    private static final int QUOTES_PER_TICK = 8;
    private static final Map<UUID, Integer> quotesThisTick = new HashMap<>();

    /**
     * Answers a quote request: the totals for every quantity a trade can have, priced by the server. Display only:
     * the trade is priced again when it happens. Works without the screen open, for tooltips.
     */
    static void handleQuoteRequest(MarketPayloads.QuoteRequest request, ServerPlayer player) {
        if (!MarketService.canTrade(player) || quotesThisTick.merge(player.getUUID(), 1, Integer::sum) > QUOTES_PER_TICK) {
            return;
        }
        PacketDistributor.sendToPlayer(player, quoteTable(player, request.item()));
    }

    /** The totals for an item as {@code player} would trade it; empty sides for what can't be traded. */
    public static MarketPayloads.QuoteTable quoteTable(ServerPlayer player, ResourceLocation id) {
        long[] none = new long[0];
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
        if (item.isEmpty() || CoreApi.itemGate().isLocked(player, item.get())) {
            return new MarketPayloads.QuoteTable(id, none, none);
        }
        Optional<MarketService.Quote> quote = MarketService.quote(player.server, item.get());
        if (quote.isEmpty()) {
            return new MarketPayloads.QuoteTable(id, none, none);
        }
        int size = Math.min(MarketSettings.maxQuantityPerRequest(), MarketPayloads.MAX_QUOTED_QUANTITY);
        try {
            long[] sell = quote.get().entry().canSell() ? PricingEngine.totals(quote.get().priced(), false, size) : none;
            long[] buy = quote.get().entry().canBuy() ? PricingEngine.totals(quote.get().priced(), true, size) : none;
            return new MarketPayloads.QuoteTable(id, sell, buy);
        } catch (PricingException e) {
            return new MarketPayloads.QuoteTable(id, none, none);
        }
    }

    /**
     * The player's balance and main inventory as the market sees it: plain copies of each item, listed or not, empty
     * slots, and the room left in stacks of each of those. One pass over the inventory, so the cost doesn't grow with
     * the size of the catalog.
     */
    public static MarketPayloads.PlayerState playerState(ServerPlayer player) {
        long balance = CoreApi.money().balance(player.server, CoreApi.accounts().active(player)).orElse(0L);
        Map<ResourceLocation, Integer> held = new HashMap<>();
        Map<ResourceLocation, Integer> stackRoom = new HashMap<>();
        int emptySlots = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) {
                emptySlots++;
                continue;
            }
            Item item = stack.getItem();
            if (!CoreApi.isCoin(item) && CoreApi.isPlain(stack, item)) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                held.merge(id, stack.getCount(), Integer::sum);
                stackRoom.merge(id, Math.max(0, stack.getMaxStackSize() - stack.getCount()), Integer::sum);
            }
        }
        return new MarketPayloads.PlayerState(balance, held, emptySlots, stackRoom);
    }
}
