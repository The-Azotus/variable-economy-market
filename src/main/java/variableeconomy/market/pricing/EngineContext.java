package variableeconomy.market.pricing;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import variableeconomy.market.api.pricing.PriceHistoryView;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.service.PriceModel;
import variableeconomy.market.stock.StockRules;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * The engine's {@link PricingContext}: one item, its resolved settings, and the market as it would be at this unit of
 * an order. The market's own providers may read its internals ({@link #of}).
 *
 * @param entry       the item's resolved catalog entry
 * @param inputs      its supply-and-demand settings, with the server config's defaults filled in
 * @param stock       the stock at this unit; empty for unlimited stock
 * @param side        which way this unit trades
 * @param now         the current game tick
 * @param lastUpdate  the tick the item's state was last written; -1 if never
 * @param activity    recent trading, with the order's earlier units counted
 * @param settings    the provider's settings from the item's {@code pricing}; empty when the item is priced by a
 *                    fallback provider rather than the one it names
 */
public record EngineContext(CatalogEntry entry, PriceModel.Inputs inputs, OptionalLong stock, Side side, long now,
                            long lastUpdate, Activity activity, JsonObject settings) implements PricingContext {
    /** The engine's own context behind a provider's view; the market's own providers use it to read internals. */
    public static EngineContext of(PricingContext ctx) {
        return (EngineContext) ctx;
    }

    public EngineContext withStock(OptionalLong next) {
        return new EngineContext(entry, inputs, next, side, now, lastUpdate, activity, settings);
    }

    public EngineContext withSide(Side next) {
        return new EngineContext(entry, inputs, stock, next, now, lastUpdate, activity, settings);
    }

    public EngineContext withActivity(Activity next) {
        return new EngineContext(entry, inputs, stock, side, now, lastUpdate, next, settings);
    }

    @Override
    public ResourceLocation itemId() {
        return entry.itemId();
    }

    @Override
    public Item item() {
        return entry.item();
    }

    @Override
    public Optional<ResourceLocation> itemClass() {
        return entry.itemClass();
    }

    @Override
    public BigDecimal basePrice() {
        return BigDecimal.valueOf(entry.basePrice());
    }

    @Override
    public double markup() {
        return entry.markup();
    }

    @Override
    public double sellFee() {
        return entry.sellFee();
    }

    @Override
    public double floor() {
        return inputs.floor();
    }

    @Override
    public double ceiling() {
        return inputs.ceiling();
    }

    @Override
    public double recovery() {
        return inputs.recovery();
    }

    @Override
    public OptionalDouble minPrice() {
        return entry.minPrice().map(OptionalDouble::of).orElse(OptionalDouble.empty());
    }

    @Override
    public OptionalDouble maxPrice() {
        return entry.maxPrice().map(OptionalDouble::of).orElse(OptionalDouble.empty());
    }

    @Override
    public StockPolicy stockPolicy() {
        return switch (entry.stock().policy()) {
            case FINITE -> StockPolicy.FINITE;
            case PLAYER_SUPPLIED -> StockPolicy.PLAYER_SUPPLIED;
            case UNLIMITED -> StockPolicy.UNLIMITED;
        };
    }

    private StockRules rules() {
        return entry.stock();
    }

    @Override
    public long startStock() {
        return rules().startStock();
    }

    @Override
    public long minStock() {
        return rules().minStock();
    }

    @Override
    public OptionalLong maxStock() {
        return rules().maxStock();
    }

    @Override
    public OptionalLong targetStock() {
        return rules().targetStock();
    }

    @Override
    public long ticksSinceUpdate() {
        return lastUpdate < 0 ? 0 : Math.max(0, now - lastUpdate);
    }

    @Override
    public OptionalDouble number(String name) {
        JsonElement value = settings().get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                ? OptionalDouble.of(value.getAsDouble()) : OptionalDouble.empty();
    }

    @Override
    public Optional<String> text(String name) {
        JsonElement value = settings().get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? Optional.of(value.getAsString()) : Optional.empty();
    }

    @Override
    public PriceHistoryView history() {
        return activity;
    }
}
