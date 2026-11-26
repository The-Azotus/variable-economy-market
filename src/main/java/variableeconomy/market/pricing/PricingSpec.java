package variableeconomy.market.pricing;

import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;

/**
 * Which provider prices an item, and its settings: an item's {@code pricing} field, resolved.
 *
 * @param params the settings in the {@code pricing} object, without {@code provider}
 */
public record PricingSpec(ResourceLocation provider, JsonObject params) {
    public PricingSpec {
        params = params.deepCopy();
    }

    @Override
    public JsonObject params() {
        return params.deepCopy();
    }

    /** The {@code pricing} object as catalog JSON, with the provider's short name for the market's own. */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("provider", Providers.shortName(provider));
        params.entrySet().forEach(field -> json.add(field.getKey(), field.getValue().deepCopy()));
        return json;
    }
}
