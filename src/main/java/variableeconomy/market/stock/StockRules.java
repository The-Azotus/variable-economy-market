package variableeconomy.market.stock;

import java.util.OptionalLong;

/**
 * An item's resolved stock settings. Fields that don't apply to the policy are kept as set (so changing the policy
 * back restores them) but ignored: see {@link #minStockInEffect()} and {@link #restocks()}.
 *
 * @param startStock  stock given the first time the item appears in the market's saved data
 * @param minStock    finite only: players can't buy the stock below this
 * @param maxStock    the most the market holds; empty for no limit
 * @param targetStock finite only: restocking stops here; empty for no restocking
 * @param restock     finite only: units added at each recovery step, up to {@code targetStock}
 * @param overflow    what a sale above {@code maxStock} does
 */
public record StockRules(StockPolicy policy, long startStock, long minStock, OptionalLong maxStock,
                         OptionalLong targetStock, long restock, Overflow overflow) {

    public boolean unlimited() {
        return policy == StockPolicy.UNLIMITED;
    }

    /** The minimum players can't buy below: 0 unless the policy is finite. */
    public long minStockInEffect() {
        return policy == StockPolicy.FINITE ? minStock : 0;
    }

    /** Whether the item restocks at each recovery step. */
    public boolean restocks() {
        return policy == StockPolicy.FINITE && restock > 0 && targetStock.isPresent();
    }

    /** A copy with a different policy. */
    public StockRules withPolicy(StockPolicy next) {
        return new StockRules(next, startStock, minStock, maxStock, targetStock, restock, overflow);
    }
}
