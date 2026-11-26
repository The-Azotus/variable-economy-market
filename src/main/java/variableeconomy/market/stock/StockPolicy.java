package variableeconomy.market.stock;

import java.util.Locale;
import java.util.Optional;

/** How the market holds an item. Pricing never depends on this beyond whether the stock is unlimited. */
public enum StockPolicy {
    /** The market holds a stock: it starts at {@code start_stock}, may restock, and keeps above {@code min_stock}. */
    FINITE,
    /** Only what players sell is in stock; it never restocks. */
    PLAYER_SUPPLIED,
    /** Always in stock; what players sell leaves the game. */
    UNLIMITED;

    /** The name in catalog files: {@code finite}, {@code player_supplied}, {@code unlimited}. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<StockPolicy> byId(String id) {
        for (StockPolicy policy : values()) {
            if (policy.id().equals(id)) {
                return Optional.of(policy);
            }
        }
        return Optional.empty();
    }
}
