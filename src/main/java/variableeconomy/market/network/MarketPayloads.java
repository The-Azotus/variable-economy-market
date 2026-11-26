package variableeconomy.market.network;

import variableeconomy.market.MarketModule;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.PriceModel;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.math.BigDecimal;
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

    /** Pricing inputs on the wire. Doubles travel as exact bits so client and server price identically. */
    private static final StreamCodec<ByteBuf, PriceModel.Inputs> INPUTS_CODEC = StreamCodec.of(
            (buf, in) -> {
                ByteBufCodecs.VAR_INT.encode(buf, in.basePrice());
                buf.writeDouble(in.markup());
                buf.writeDouble(in.sellFee());
                buf.writeDouble(in.minBuyMarkup());
                buf.writeBoolean(in.unlimited());
                buf.writeBoolean(in.dynamic());
                buf.writeDouble(in.sellImpact());
                buf.writeDouble(in.buyImpact());
                buf.writeDouble(in.floor());
                buf.writeDouble(in.ceiling());
                buf.writeDouble(in.recovery());
            },
            buf -> new PriceModel.Inputs(ByteBufCodecs.VAR_INT.decode(buf), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readBoolean(), buf.readBoolean(), buf.readDouble(), buf.readDouble(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble()));

    /**
     * One listed item as every player sees it. The client prices orders itself from {@code inputs} and
     * {@code factor} with the same {@link PriceModel} the server uses. {@code stock} is what players can buy, empty for
     * unlimited items; {@code room} is how many more the market takes before refusing a sale, empty for no limit;
     * {@code maxStock} is the item's maximum stock, empty for none.
     */
    public record Row(ResourceLocation item, boolean canSell, boolean canBuy, OptionalLong stock,
                      PriceModel.Inputs inputs, double factor, OptionalLong room, OptionalLong maxStock) {
        public static final StreamCodec<ByteBuf, Row> CODEC = StreamCodec.of(
                (buf, row) -> {
                    ResourceLocation.STREAM_CODEC.encode(buf, row.item());
                    buf.writeBoolean(row.canSell());
                    buf.writeBoolean(row.canBuy());
                    STOCK_CODEC.encode(buf, row.stock());
                    INPUTS_CODEC.encode(buf, row.inputs());
                    buf.writeDouble(row.factor());
                    STOCK_CODEC.encode(buf, row.room());
                    STOCK_CODEC.encode(buf, row.maxStock());
                },
                buf -> new Row(ResourceLocation.STREAM_CODEC.decode(buf), buf.readBoolean(), buf.readBoolean(),
                        STOCK_CODEC.decode(buf), INPUTS_CODEC.decode(buf), buf.readDouble(), STOCK_CODEC.decode(buf),
                        STOCK_CODEC.decode(buf)));

        /** A row with no stock limits beyond {@code stock}. */
        public Row(ResourceLocation item, boolean canSell, boolean canBuy, OptionalLong stock, PriceModel.Inputs inputs, double factor) {
            this(item, canSell, canBuy, stock, inputs, factor, OptionalLong.empty(), OptionalLong.empty());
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
            return PriceModel.unitSellPrice(inputs, factor);
        }

        /** What the market charges for the next unit. */
        public long buyPrice() {
            return PriceModel.unitBuyPrice(inputs, factor);
        }

        /** What the market pays for the next unit, unrounded, so cheap items don't show as 0. Display only. */
        public BigDecimal exactSellPrice() {
            return PriceModel.exactUnitSellPrice(inputs, factor);
        }

        /** What the market charges for the next unit, unrounded. Display only. */
        public BigDecimal exactBuyPrice() {
            return PriceModel.exactUnitBuyPrice(inputs, factor);
        }

        /** The exact total the server will pay for selling {@code qty}. */
        public long sellTotal(int qty) {
            return PriceModel.sell(inputs, factor, qty).total();
        }

        /** The exact total the server will charge for buying {@code qty}. */
        public long buyTotal(int qty) {
            return PriceModel.buy(inputs, factor, qty).total();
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
