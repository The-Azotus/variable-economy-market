package variableeconomy.market.service;

import variableeconomy.market.data.TradeHistory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * How the market screen's History tab shows a player's trades: which ones each sub-tab lists, the unit price, and the
 * date. Display only. Kept out of the client package so GameTests can check it.
 */
public final class TradeLog {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ROOT);

    private TradeLog() {
    }

    /** The History tab's sub-tabs. */
    public enum Kind {
        ALL, BOUGHT, SOLD;

        public boolean shows(TradeHistory.Trade trade) {
            return switch (this) {
                case ALL -> true;
                case BOUGHT -> trade.buy();
                case SOLD -> !trade.buy();
            };
        }
    }

    /** The trades a sub-tab lists, in the order given (newest first). */
    public static List<TradeHistory.Trade> filter(List<TradeHistory.Trade> trades, Kind kind) {
        return trades.stream().filter(kind::shows).toList();
    }

    /** The average price of one unit: the total over the quantity, to two decimals (half up), zero for no units. */
    public static BigDecimal unitPrice(TradeHistory.Trade trade) {
        if (trade.quantity() <= 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(trade.total()).divide(BigDecimal.valueOf(trade.quantity()), 2, RoundingMode.HALF_UP);
    }

    /** When a trade happened, in {@code zone}: "26 Nov, 14:05". */
    public static String when(TradeHistory.Trade trade, ZoneId zone) {
        return WHEN.format(Instant.ofEpochMilli(trade.time()).atZone(zone));
    }
}
