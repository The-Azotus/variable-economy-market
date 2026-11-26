package variableeconomy.market.pricing;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.service.PriceModel;

import java.math.BigDecimal;
import java.util.OptionalLong;

/**
 * What a provider may read about the item it prices. Read-only: a copy for every unit, never the market itself.
 *
 * @param entry  the item's resolved catalog entry
 * @param inputs its supply-and-demand settings, with the server config's defaults filled in
 * @param stock  the market's stock of the item as it would be at this unit of the order; empty for unlimited stock
 * @param side   which way this unit trades
 * @param now    the current game tick
 */
public record PricingContext(CatalogEntry entry, PriceModel.Inputs inputs, OptionalLong stock, Side side, long now) {
    /** Which way a unit trades. */
    public enum Side {
        /** The market buys the unit from a player: its payout counts. */
        SELL,
        /** The market sells the unit to a player: its charge counts. */
        BUY,
        /** Neither: a price for display or a check. */
        NONE
    }

    public BigDecimal basePrice() {
        return BigDecimal.valueOf(entry.basePrice());
    }

    /** One of the item's {@code pricing} settings, or {@code fallback} when it doesn't set it. */
    public double param(String name, double fallback) {
        JsonObject params = entry.pricing().params();
        JsonElement value = params.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsDouble() : fallback;
    }

    public PricingContext withStock(OptionalLong next) {
        return new PricingContext(entry, inputs, next, side, now);
    }

    public PricingContext withSide(Side next) {
        return new PricingContext(entry, inputs, stock, next, now);
    }
}
