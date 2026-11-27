package variableeconomy.market.network;

import variableeconomy.market.MarketModule;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.ShipmentService;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/** Every packet the market sends. Prices, totals and balances are in bits. */
public final class MarketPayloads {
    private MarketPayloads() {
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> payloadType(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(MarketModule.MOD_ID, path));
    }

    /** A stock level on the wire: a flag for unlimited, then the amount only when finite. */
    private static final StreamCodec<ByteBuf, OptionalLong> STOCK_CODEC = StreamCodec.of(
            (buf, stock) -> {
                buf.writeBoolean(stock.isPresent());
                if (stock.isPresent()) {
                    ByteBufCodecs.VAR_LONG.encode(buf, stock.getAsLong());
                }
            },
            buf -> buf.readBoolean() ? OptionalLong.of(ByteBufCodecs.VAR_LONG.decode(buf)) : OptionalLong.empty());

    /** An exact price on the wire: its digits and scale, so the client shows exactly what the server worked out. */
    private static final StreamCodec<ByteBuf, BigDecimal> DECIMAL_CODEC = StreamCodec.of(
            (buf, value) -> {
                byte[] digits = value.unscaledValue().toByteArray();
                ByteBufCodecs.VAR_INT.encode(buf, digits.length);
                buf.writeBytes(digits);
                ByteBufCodecs.VAR_INT.encode(buf, value.scale());
            },
            buf -> {
                int length = ByteBufCodecs.VAR_INT.decode(buf);
                if (length < 1 || length > 64) {
                    throw new IllegalArgumentException("Bad price length " + length);
                }
                byte[] digits = new byte[length];
                buf.readBytes(digits);
                return new BigDecimal(new java.math.BigInteger(digits), ByteBufCodecs.VAR_INT.decode(buf));
            });

    /** Running totals on the wire. */
    private static final StreamCodec<ByteBuf, long[]> TOTALS_CODEC = StreamCodec.of(
            (buf, totals) -> {
                ByteBufCodecs.VAR_INT.encode(buf, totals.length);
                for (long total : totals) {
                    ByteBufCodecs.VAR_LONG.encode(buf, total);
                }
            },
            buf -> {
                int length = ByteBufCodecs.VAR_INT.decode(buf);
                if (length < 0 || length > MarketPayloads.MAX_QUOTED_QUANTITY) {
                    throw new IllegalArgumentException("Bad quote length " + length);
                }
                long[] totals = new long[length];
                for (int i = 0; i < length; i++) {
                    totals[i] = ByteBufCodecs.VAR_LONG.decode(buf);
                }
                return totals;
            });

    /** The most units a quote table covers: a whole main inventory of 64-stacks. */
    public static final int MAX_QUOTED_QUANTITY = 36 * 64;

    /**
     * One listed item as every player sees it, priced by the server: the next unit's payout and charge, exact.
     * {@code index} is how its price stands against normal (1.0). {@code stock} is what players can buy, empty for
     * unlimited items; {@code room} is how many more the market takes before refusing a sale, empty for no limit;
     * {@code maxStock} is the item's maximum stock, empty for none. Totals for several units come from a
     * {@link QuoteTable}.
     */
    public record Row(ResourceLocation item, boolean canSell, boolean canBuy, OptionalLong stock, BigDecimal pays,
                      BigDecimal charges, double index, OptionalLong room, OptionalLong maxStock) {
        public static final StreamCodec<ByteBuf, Row> CODEC = StreamCodec.of(
                (buf, row) -> {
                    ResourceLocation.STREAM_CODEC.encode(buf, row.item());
                    buf.writeBoolean(row.canSell());
                    buf.writeBoolean(row.canBuy());
                    STOCK_CODEC.encode(buf, row.stock());
                    DECIMAL_CODEC.encode(buf, row.pays());
                    DECIMAL_CODEC.encode(buf, row.charges());
                    buf.writeDouble(row.index());
                    STOCK_CODEC.encode(buf, row.room());
                    STOCK_CODEC.encode(buf, row.maxStock());
                },
                buf -> new Row(ResourceLocation.STREAM_CODEC.decode(buf), buf.readBoolean(), buf.readBoolean(),
                        STOCK_CODEC.decode(buf), DECIMAL_CODEC.decode(buf), DECIMAL_CODEC.decode(buf), buf.readDouble(),
                        STOCK_CODEC.decode(buf), STOCK_CODEC.decode(buf)));

        /** A row with no stock limits beyond {@code stock}. */
        public Row(ResourceLocation item, boolean canSell, boolean canBuy, OptionalLong stock, BigDecimal pays, BigDecimal charges,
                   double index) {
            this(item, canSell, canBuy, stock, pays, charges, index, OptionalLong.empty(), OptionalLong.empty());
        }

        /** Whether the market takes {@code qty} more right now. */
        public boolean hasRoom(long qty) {
            return room.isEmpty() || room.getAsLong() >= qty;
        }

        public boolean unlimited() {
            return stock.isEmpty();
        }

        /** Whether the market can supply {@code qty} right now. */
        public boolean hasStock(long qty) {
            return stock.isEmpty() || stock.getAsLong() >= qty;
        }

        /** What the market pays for the next unit. */
        public long sellPrice() {
            return pays.setScale(0, RoundingMode.FLOOR).longValue();
        }

        /** What the market charges for the next unit. */
        public long buyPrice() {
            return charges.setScale(0, RoundingMode.CEILING).longValue();
        }

        /** What the market pays for the next unit, unrounded, so cheap items don't show as 0. Display only. */
        public BigDecimal exactSellPrice() {
            return pays;
        }

        /** What the market charges for the next unit, unrounded. Display only. */
        public BigDecimal exactBuyPrice() {
            return charges;
        }
    }

    /** Client to server: the totals for an item, for the screen's buttons, the Shipping Bin and tooltips. */
    public record QuoteRequest(ResourceLocation item) implements CustomPacketPayload {
        public static final Type<QuoteRequest> TYPE = payloadType("quote_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, QuoteRequest> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, QuoteRequest::item, QuoteRequest::new);

        @Override
        public Type<QuoteRequest> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: what selling and buying 1, 2, 3 … units of an item would total now, element {@code i} being
     * the total for {@code i + 1}. Empty when the item can't be traded that way, or its price can't be worked out.
     */
    public record QuoteTable(ResourceLocation item, long[] sell, long[] buy) implements CustomPacketPayload {
        public static final Type<QuoteTable> TYPE = payloadType("quote_table");
        public static final StreamCodec<RegistryFriendlyByteBuf, QuoteTable> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, QuoteTable::item,
                TOTALS_CODEC, QuoteTable::sell,
                TOTALS_CODEC, QuoteTable::buy,
                QuoteTable::new);

        /** The total for selling {@code qty}, if quoted. */
        public OptionalLong sellTotal(int qty) {
            return qty >= 1 && qty <= sell.length ? OptionalLong.of(sell[qty - 1]) : OptionalLong.empty();
        }

        /** The total for buying {@code qty}, if quoted. */
        public OptionalLong buyTotal(int qty) {
            return qty >= 1 && qty <= buy.length ? OptionalLong.of(buy[qty - 1]) : OptionalLong.empty();
        }

        @Override
        public Type<QuoteTable> type() {
            return TYPE;
        }
    }

    /**
     * Client to server: buy or sell from the open market screen. {@code quotedTotal} is the total the player was
     * shown; the server rejects the trade with PRICE_CHANGED only if its own total is worse for the player (a sale
     * paying less, a purchase costing more).
     */
    public record TradeRequest(boolean buy, ResourceLocation item, int quantity, long quotedTotal) implements CustomPacketPayload {
        public static final Type<TradeRequest> TYPE = payloadType("trade_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, TradeRequest> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, TradeRequest::buy,
                ResourceLocation.STREAM_CODEC, TradeRequest::item,
                ByteBufCodecs.VAR_INT, TradeRequest::quantity,
                ByteBufCodecs.VAR_LONG, TradeRequest::quotedTotal,
                TradeRequest::new);

        @Override
        public Type<TradeRequest> type() {
            return TYPE;
        }
    }

    private static final StreamCodec<ByteBuf, MarketService.Result> RESULT_CODEC =
            ByteBufCodecs.VAR_INT.map(i -> MarketService.Result.values()[i], MarketService.Result::ordinal);

    /** The most lines one shipment may hold: one per main-inventory slot. */
    public static final int MAX_SHIPMENT_LINES = ShipmentService.MAX_LINES;

    /** One item in the Shipping Bin: how many to sell, and the total the player was shown for them. */
    public record ShipmentLine(ResourceLocation item, int quantity, long quotedTotal) {
        public static final StreamCodec<ByteBuf, ShipmentLine> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, ShipmentLine::item,
                ByteBufCodecs.VAR_INT, ShipmentLine::quantity,
                ByteBufCodecs.VAR_LONG, ShipmentLine::quotedTotal,
                ShipmentLine::new);
    }

    /**
     * Client to server: sell the Shipping Bin, all or nothing ({@link ShipmentService}). Each line must pay at least
     * its {@code quotedTotal}. At most {@link #MAX_SHIPMENT_LINES} lines, one per item.
     */
    public record ShipmentRequest(List<ShipmentLine> lines) implements CustomPacketPayload {
        public static final Type<ShipmentRequest> TYPE = payloadType("shipment_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, ShipmentRequest> CODEC = StreamCodec.composite(
                ShipmentLine.CODEC.apply(ByteBufCodecs.list(MAX_SHIPMENT_LINES)), ShipmentRequest::lines,
                ShipmentRequest::new);

        @Override
        public Type<ShipmentRequest> type() {
            return TYPE;
        }
    }

    private static final StreamCodec<ByteBuf, ShipmentService.LineOutcome> LINE_OUTCOME_CODEC = StreamCodec.composite(
            ResourceLocation.STREAM_CODEC, ShipmentService.LineOutcome::item,
            RESULT_CODEC, ShipmentService.LineOutcome::result,
            ByteBufCodecs.VAR_INT, ShipmentService.LineOutcome::quantity,
            ByteBufCodecs.VAR_LONG, ShipmentService.LineOutcome::total,
            ShipmentService.LineOutcome::new);

    /** Server to client: how the player's shipment went ({@link ShipmentService.Outcome}). */
    public record ShipmentOutcome(MarketService.Result result, long paid, List<ShipmentService.LineOutcome> lines)
            implements CustomPacketPayload {
        public static final Type<ShipmentOutcome> TYPE = payloadType("shipment_outcome");
        public static final StreamCodec<RegistryFriendlyByteBuf, ShipmentOutcome> CODEC = StreamCodec.composite(
                RESULT_CODEC, ShipmentOutcome::result,
                ByteBufCodecs.VAR_LONG, ShipmentOutcome::paid,
                LINE_OUTCOME_CODEC.apply(ByteBufCodecs.list(MAX_SHIPMENT_LINES)), ShipmentOutcome::lines,
                ShipmentOutcome::new);

        public static ShipmentOutcome of(ShipmentService.Outcome outcome) {
            return new ShipmentOutcome(outcome.result(), outcome.paid(), outcome.lines());
        }

        public boolean ok() {
            return result == MarketService.Result.OK;
        }

        @Override
        public Type<ShipmentOutcome> type() {
            return TYPE;
        }
    }

    /** Client to server: send me the market's recent-trades feed (the Browse tab asks while it shows it). */
    public record FeedRequest() implements CustomPacketPayload {
        public static final Type<FeedRequest> TYPE = payloadType("feed_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, FeedRequest> CODEC = StreamCodec.unit(new FeedRequest());

        @Override
        public Type<FeedRequest> type() {
            return TYPE;
        }
    }

    /** The most items one feed holds. */
    public static final int MAX_FEED = 100;

    /** An optional exact price on the wire. */
    private static final StreamCodec<ByteBuf, java.util.Optional<BigDecimal>> OPTIONAL_DECIMAL_CODEC =
            ByteBufCodecs.optional(DECIMAL_CODEC);

    /**
     * One item in the feed: the game minute it was last traded in, units bought and sold in the time the market keeps
     * (four hours), and the average unit price of its last sale and last purchase. Counts only, never who traded.
     */
    public record FeedEntry(ResourceLocation item, long lastMinute, long bought, long sold,
                            java.util.Optional<BigDecimal> lastSell, java.util.Optional<BigDecimal> lastBuy) {
        public static final StreamCodec<ByteBuf, FeedEntry> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, FeedEntry::item,
                ByteBufCodecs.VAR_LONG, FeedEntry::lastMinute,
                ByteBufCodecs.VAR_LONG, FeedEntry::bought,
                ByteBufCodecs.VAR_LONG, FeedEntry::sold,
                OPTIONAL_DECIMAL_CODEC, FeedEntry::lastSell,
                OPTIONAL_DECIMAL_CODEC, FeedEntry::lastBuy,
                FeedEntry::new);
    }

    /**
     * Server to client: the items most recently traded with the market that this player can see, most recent first,
     * at most {@link #MAX_FEED}, with the server's game minute now.
     */
    public record Feed(long nowMinute, List<FeedEntry> entries) implements CustomPacketPayload {
        public static final Type<Feed> TYPE = payloadType("feed");
        public static final StreamCodec<RegistryFriendlyByteBuf, Feed> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Feed::nowMinute,
                FeedEntry.CODEC.apply(ByteBufCodecs.list(MAX_FEED)), Feed::entries,
                Feed::new);

        @Override
        public Type<Feed> type() {
            return TYPE;
        }
    }

    /** The Browse tab's categories ({@code browse.categories}) and the creative tabs that stand in for them. */
    public record Categories(List<String> categories, List<String> creativeTabFallback) {
        /** Leaves out any entry too long to send (no valid one is), so the config can't make the market fail to send. */
        public Categories {
            categories = categories.stream().filter(c -> c.length() <= 256).limit(256).toList();
            creativeTabFallback = creativeTabFallback.stream().filter(c -> c.length() <= 512).limit(1024).toList();
        }

        static final StreamCodec<ByteBuf, Categories> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(256).apply(ByteBufCodecs.list(256)), Categories::categories,
                ByteBufCodecs.stringUtf8(512).apply(ByteBufCodecs.list(1024)), Categories::creativeTabFallback,
                Categories::new);
    }

    private static final StreamCodec<ByteBuf, List<Row>> ROWS_CODEC = Row.CODEC.apply(ByteBufCodecs.list());

    /**
     * Server to client: the whole catalog, sent on joining, when the screen opens and after the catalog changes, with
     * the server's order limit so the screen can stop an oversized order before it is sent, the trade settings the
     * screen follows, and the Browse tab's categories.
     */
    public record Snapshot(List<Row> rows, int maxQuantity, boolean bulkSelling, boolean partialPurchases,
                           Categories categories) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = payloadType("snapshot");
        public static final StreamCodec<RegistryFriendlyByteBuf, Snapshot> CODEC = StreamCodec.composite(
                ROWS_CODEC, Snapshot::rows,
                ByteBufCodecs.VAR_INT, Snapshot::maxQuantity,
                ByteBufCodecs.BOOL, Snapshot::bulkSelling,
                ByteBufCodecs.BOOL, Snapshot::partialPurchases,
                Categories.CODEC, Snapshot::categories,
                Snapshot::new);

        @Override
        public Type<Snapshot> type() {
            return TYPE;
        }
    }

    /** Server to client: some items' stock or price changed. Sent to every player. */
    public record RowUpdate(List<Row> rows) implements CustomPacketPayload {
        public static final Type<RowUpdate> TYPE = payloadType("row_update");
        public static final StreamCodec<RegistryFriendlyByteBuf, RowUpdate> CODEC = StreamCodec.composite(
                Row.CODEC.apply(ByteBufCodecs.list()), RowUpdate::rows,
                RowUpdate::new);

        @Override
        public Type<RowUpdate> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: the balance of the account this player trades with, how many plain copies of each item they
     * hold, listed or not, and how much room their main inventory has (empty slots, plus the space left in stacks of
     * each of those), counted by the server's own rules (plain copies, the server's {@code ignored_components}), so the
     * screen's buttons agree with what the server will accept.
     */
    public record PlayerState(long balance, Map<ResourceLocation, Integer> held, int emptySlots,
                              Map<ResourceLocation, Integer> stackRoom) implements CustomPacketPayload {
        public static final Type<PlayerState> TYPE = payloadType("player_state");
        public static final StreamCodec<RegistryFriendlyByteBuf, PlayerState> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, PlayerState::balance,
                ByteBufCodecs.map(HashMap::new, ResourceLocation.STREAM_CODEC, ByteBufCodecs.VAR_INT), PlayerState::held,
                ByteBufCodecs.VAR_INT, PlayerState::emptySlots,
                ByteBufCodecs.map(HashMap::new, ResourceLocation.STREAM_CODEC, ByteBufCodecs.VAR_INT), PlayerState::stackRoom,
                PlayerState::new);

        /** Room for {@code item}, counted the way the server's purchase check counts it. */
        public long room(ResourceLocation item, int maxStackSize) {
            return (long) emptySlots * maxStackSize + stackRoom.getOrDefault(item, 0);
        }

        @Override
        public Type<PlayerState> type() {
            return TYPE;
        }
    }

    /** Client to server: send me my recent trades (the screen asks when it shows them). */
    public record TradesRequest() implements CustomPacketPayload {
        public static final Type<TradesRequest> TYPE = payloadType("trades_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, TradesRequest> CODEC = StreamCodec.unit(new TradesRequest());

        @Override
        public Type<TradesRequest> type() {
            return TYPE;
        }
    }

    private static final StreamCodec<ByteBuf, TradeHistory.Trade> TRADE_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, TradeHistory.Trade::time,
            ResourceLocation.STREAM_CODEC, TradeHistory.Trade::item,
            ByteBufCodecs.BOOL, TradeHistory.Trade::buy,
            ByteBufCodecs.VAR_INT, TradeHistory.Trade::quantity,
            ByteBufCodecs.VAR_LONG, TradeHistory.Trade::total,
            TradeHistory.Trade::new);

    /**
     * Server to client: this player's recent trades, newest first, with the server's clock so the screen can say
     * "3 min ago" even if the player's clock differs.
     */
    public record Trades(long now, List<TradeHistory.Trade> trades) implements CustomPacketPayload {
        public static final Type<Trades> TYPE = payloadType("trades");
        public static final StreamCodec<RegistryFriendlyByteBuf, Trades> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Trades::now,
                TRADE_CODEC.apply(ByteBufCodecs.list(TradeHistory.CAP)), Trades::trades,
                Trades::new);

        @Override
        public Type<Trades> type() {
            return TYPE;
        }
    }

    /** Client to server: send me this item's price history (the screen asks when an item is selected). */
    public record HistoryRequest(ResourceLocation item) implements CustomPacketPayload {
        public static final Type<HistoryRequest> TYPE = payloadType("history_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, HistoryRequest> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, HistoryRequest::item,
                HistoryRequest::new);

        @Override
        public Type<HistoryRequest> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: an item's recent prices, oldest first: the price index and what the market paid and charged
     * for the next unit (NaN for points saved before prices were kept). Each point holds from its tick until the next;
     * the last holds until {@code now}, the server's game time when this was sent.
     */
    public record History(ResourceLocation item, long now, long[] ticks, float[] factors, double[] pays, double[] charges)
            implements CustomPacketPayload {
        public static final Type<History> TYPE = payloadType("history");
        public static final StreamCodec<RegistryFriendlyByteBuf, History> CODEC = StreamCodec.of(
                (buf, history) -> {
                    ResourceLocation.STREAM_CODEC.encode(buf, history.item());
                    buf.writeVarLong(history.now());
                    buf.writeVarInt(history.ticks().length);
                    for (int i = 0; i < history.ticks().length; i++) {
                        buf.writeVarLong(history.ticks()[i]);
                        buf.writeFloat(history.factors()[i]);
                        buf.writeDouble(history.pays()[i]);
                        buf.writeDouble(history.charges()[i]);
                    }
                },
                buf -> {
                    ResourceLocation item = ResourceLocation.STREAM_CODEC.decode(buf);
                    long now = buf.readVarLong();
                    int count = buf.readVarInt();
                    if (count < 0 || count > 1024) {
                        throw new IllegalArgumentException("Bad history length " + count);
                    }
                    long[] ticks = new long[count];
                    float[] factors = new float[count];
                    double[] pays = new double[count];
                    double[] charges = new double[count];
                    for (int i = 0; i < count; i++) {
                        ticks[i] = buf.readVarLong();
                        factors[i] = buf.readFloat();
                        pays[i] = buf.readDouble();
                        charges[i] = buf.readDouble();
                    }
                    return new History(item, now, ticks, factors, pays, charges);
                });

        public int size() {
            return ticks.length;
        }

        @Override
        public Type<History> type() {
            return TYPE;
        }
    }

    /** Server to client: the outcome of this player's last trade request. */
    public record TradeOutcome(boolean buy, ResourceLocation item, MarketService.Result result, int quantity, long total)
            implements CustomPacketPayload {
        public static final Type<TradeOutcome> TYPE = payloadType("trade_outcome");
        public static final StreamCodec<RegistryFriendlyByteBuf, TradeOutcome> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, TradeOutcome::buy,
                ResourceLocation.STREAM_CODEC, TradeOutcome::item,
                RESULT_CODEC, TradeOutcome::result,
                ByteBufCodecs.VAR_INT, TradeOutcome::quantity,
                ByteBufCodecs.VAR_LONG, TradeOutcome::total,
                TradeOutcome::new);

        @Override
        public Type<TradeOutcome> type() {
            return TYPE;
        }
    }
}
