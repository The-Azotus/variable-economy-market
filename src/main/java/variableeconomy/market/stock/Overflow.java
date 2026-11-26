package variableeconomy.market.stock;

import java.util.Locale;
import java.util.Optional;

/** What a sale does when it would take the stock above {@code max_stock}. */
public enum Overflow {
    /** The sale is refused ({@code STOCK_FULL}) and nothing changes. */
    REFUSE,
    /** The sale goes ahead and is paid in full; the stock stops at the maximum and the rest leaves the game. */
    DESTROY;

    /** The name in catalog files: {@code refuse}, {@code destroy}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Overflow> byId(String id) {
        for (Overflow overflow : values()) {
            if (overflow.id().equals(id)) {
                return Optional.of(overflow);
            }
        }
        return Optional.empty();
    }
}
