package variableeconomy.market.stock;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.service.MarketService;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * The market's stock rules, apart from pricing: what players can buy, whether a sale fits, and what a trade or a
 * restocking step does to the stock. Trades ask here and never look at the policy themselves. The checks change
 * nothing; the {@code apply} methods can't fail once their check has passed. Server thread only, like all stock.
 */
public final class StockLedger {
    private StockLedger() {
    }

    /** How many players can buy now: empty for unlimited stock, otherwise the stock above the minimum. */
    public static OptionalLong available(CatalogEntry entry, long stock) {
        StockRules rules = entry.stock();
        if (rules.unlimited()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.max(0, stock - rules.minStockInEffect()));
    }

    public static OptionalLong available(CatalogEntry entry, MarketStockData market) {
        return available(entry, market.getStock(entry.itemId()));
    }

    /**
     * How many more the market takes before a sale is refused: empty when there's no such limit (unlimited stock, no
     * maximum, or an overflow that destroys).
     */
    public static OptionalLong room(CatalogEntry entry, long stock) {
        StockRules rules = entry.stock();
        if (rules.unlimited() || rules.maxStock().isEmpty() || rules.overflow() == Overflow.DESTROY) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.max(0, rules.maxStock().getAsLong() - stock));
    }

    public static OptionalLong room(CatalogEntry entry, MarketStockData market) {
        return room(entry, market.getStock(entry.itemId()));
    }

    /** Whether a sale of {@code qty} fits: {@code OK}, {@code STOCK_FULL}, or {@code TOO_LARGE} if the stock would overflow. */
    public static MarketService.Result checkSale(CatalogEntry entry, long stock, int qty) {
        if (entry.stock().unlimited()) {
            return MarketService.Result.OK;
        }
        OptionalLong room = room(entry, stock);
        if (room.isPresent() && room.getAsLong() < qty) {
            return MarketService.Result.STOCK_FULL;
        }
        return stockAfterSale(entry, stock, qty).isPresent() ? MarketService.Result.OK : MarketService.Result.TOO_LARGE;
    }

    /** The stock after selling one unit, for pricing an order unit by unit (unchanged if it would overflow). */
    public static long afterOneSale(CatalogEntry entry, long stock) {
        return afterSale(entry, stock, 1);
    }

    /** The stock after selling {@code qty}, for pricing (unchanged if it would overflow). */
    public static long afterSale(CatalogEntry entry, long stock, int qty) {
        return stockAfterSale(entry, stock, qty).orElse(stock);
    }

    /** The stock after a sale; empty if it would overflow. Unlimited stock is never changed. */
    private static OptionalLong stockAfterSale(CatalogEntry entry, long stock, int qty) {
        StockRules rules = entry.stock();
        if (rules.unlimited()) {
            return OptionalLong.of(stock);
        }
        if (rules.maxStock().isPresent() && rules.overflow() == Overflow.DESTROY) {
            // Never lowers a stock an admin set above the maximum.
            long max = rules.maxStock().getAsLong();
            return OptionalLong.of(stock >= max ? stock : stock + Math.min(qty, max - stock));
        }
        return stock > Long.MAX_VALUE - qty ? OptionalLong.empty() : OptionalLong.of(stock + qty);
    }

    /** Records a sale that {@link #checkSale} allowed. */
    public static void applySale(CatalogEntry entry, MarketStockData market, int qty) {
        if (entry.stock().unlimited()) {
            return;
        }
        long stock = market.getStock(entry.itemId());
        market.setStock(entry.itemId(), stockAfterSale(entry, stock, qty).orElseThrow());
    }

    /** Whether {@code qty} can be bought: {@code OK} or {@code NO_STOCK}. */
    public static MarketService.Result checkPurchase(CatalogEntry entry, long stock, int qty) {
        OptionalLong available = available(entry, stock);
        return available.isPresent() && available.getAsLong() < qty ? MarketService.Result.NO_STOCK : MarketService.Result.OK;
    }

    /** Records a purchase that {@link #checkPurchase} allowed. */
    public static void applyPurchase(CatalogEntry entry, MarketStockData market, int qty) {
        if (!entry.stock().unlimited()) {
            market.setStock(entry.itemId(), market.getStock(entry.itemId()) - qty);
        }
    }

    /**
     * One restocking step for every listed finite item that restocks: adds its {@code restock}, up to its
     * {@code target_stock}. Never lowers a stock. Creates items, never money. Returns the items whose stock changed.
     */
    public static List<Item> restockStep(MinecraftServer server) {
        MarketStockData market = MarketStockData.get(server);
        List<Item> changed = new ArrayList<>();
        for (CatalogEntry entry : MarketCatalog.INSTANCE.entries()) {
            StockRules rules = entry.stock();
            if (!rules.restocks()) {
                continue;
            }
            long stock = market.getStock(entry.itemId());
            long target = rules.targetStock().getAsLong();
            if (stock < target) {
                market.setStock(entry.itemId(), stock + Math.min(rules.restock(), target - stock));
                changed.add(entry.item());
            }
        }
        return changed;
    }
}
