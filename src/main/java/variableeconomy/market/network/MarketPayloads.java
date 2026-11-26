package variableeconomy.market.network;

import variableeconomy.market.MarketModule;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.service.MarketService;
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

    /** Client to server: the totals for an item, for the screen's buttons, the Selling box and tooltips. */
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

    /** The most lines one Selling box request may hold: one per main-inventory slot. */
    public static final int MAX_SELL_BOX_LINES = 36;

    /** One item in the Selling box: how many to sell, and the total the player was shown for them. */
    public record SellLine(ResourceLocation item, int quantity, long quotedTotal) {
        public static final StreamCodec<ByteBuf, SellLine> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, SellLine::item,
                ByteBufCodecs.VAR_INT, SellLine::quantity,
                ByteBufCodecs.VAR_LONG, SellLine::quotedTotal,
                SellLine::new);
    }

    /**
     * Client to server: sell everything in the Selling box. Each line is its own sale, priced as {@link TradeRequest}
     * is; a line that fails leaves the others to go ahead. At most {@link #MAX_SELL_BOX_LINES} lines, one per item.
     */
    public record SellBoxRequest(List<SellLine> lines) implements CustomPacketPayload {
        public static final Type<SellBoxRequest> TYPE = payloadType("sell_box_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, SellBoxRequest> CODEC = StreamCodec.composite(
                SellLine.CODEC.apply(ByteBufCodecs.list(MAX_SELL_BOX_LINES)), SellBoxRequest::lines,
                SellBoxRequest::new);

        @Override
        public Type<SellBoxRequest> type() {
            return TYPE;
        }
    }

    /** How one line of the Selling box went: the result, and the quantity sold and total paid (or the new total). */
    public record SellOutcomeLine(ResourceLocation item, MarketService.Result result, int quantity, long total) {
        public static final StreamCodec<ByteBuf, SellOutcomeLine> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, SellOutcomeLine::item,
                RESULT_CODEC, SellOutcomeLine::result,
                ByteBufCodecs.VAR_INT, SellOutcomeLine::quantity,
                ByteBufCodecs.VAR_LONG, SellOutcomeLine::total,
                SellOutcomeLine::new);
    }

    /** Server to client: the outcome of the player's Selling box request, line by line in the request's order. */
    public record SellBoxOutcome(List<SellOutcomeLine> lines) implements CustomPacketPayload {
        public static final Type<SellBoxOutcome> TYPE = payloadType("sell_box_outcome");
        public static final StreamCodec<RegistryFriendlyByteBuf, SellBoxOutcome> CODEC = StreamCodec.composite(
                SellOutcomeLine.CODEC.apply(ByteBufCodecs.list(MAX_SELL_BOX_LINES)), SellBoxOutcome::lines,
                SellBoxOutcome::new);

        @Override
        public Type<SellBoxOutcome> type() {
            return TYPE;
        }
    }

    private static final StreamCodec<ByteBuf, List<Row>> ROWS_CODEC = Row.CODEC.apply(ByteBufCodecs.list());

    /**
     * Server to client: the whole catalog, sent on joining, when the screen opens and after the catalog changes, with
     * the server's order limit so the screen can stop an oversized order before it is sent.
     */
    public record Snapshot(List<Row> rows, int maxQuantity, boolean bulkSelling) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = payloadType("snapshot");
        public static final StreamCodec<RegistryFriendlyByteBuf, Snapshot> CODEC = StreamCodec.composite(
                ROWS_CODEC, Snapshot::rows,
                ByteBufCodecs.VAR_INT, Snapshot::maxQuantity,
                ByteBufCodecs.BOOL, Snapshot::bulkSelling,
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
     * Server to client: an item's recent price factors, oldest first. Each point holds from its tick until the next;
     * the last holds until {@code now}, the server's game time when this was sent.
     */
    public record History(ResourceLocation item, long now, long[] ticks, float[] factors) implements CustomPacketPayload {
        public static final Type<History> TYPE = payloadType("history");
        public static final StreamCodec<RegistryFriendlyByteBuf, History> CODEC = StreamCodec.of(
                (buf, history) -> {
                    ResourceLocation.STREAM_CODEC.encode(buf, history.item());
                    buf.writeVarLong(history.now());
                    buf.writeVarInt(history.ticks().length);
                    for (int i = 0; i < history.ticks().length; i++) {
                        buf.writeVarLong(history.ticks()[i]);
                        buf.writeFloat(history.factors()[i]);
                    }
                },
                buf -> {
                    ResourceLocation item = ResourceLocation.STREAM_CODEC.decode(buf);
                    long now = buf.readVarLong();
                    int count = Math.min(buf.readVarInt(), 1024);
                    long[] ticks = new long[count];
                    float[] factors = new float[count];
                    for (int i = 0; i < count; i++) {
                        ticks[i] = buf.readVarLong();
                        factors[i] = buf.readFloat();
                    }
                    return new History(item, now, ticks, factors);
                });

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
