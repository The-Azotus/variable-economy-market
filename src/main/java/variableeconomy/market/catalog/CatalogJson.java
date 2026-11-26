package variableeconomy.market.catalog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Catalog entries as catalog-file JSON, so edits can be laid over an entry and re-checked with the loader's rules. */
public final class CatalogJson {
    private CatalogJson() {
    }

    /**
     * Every field of the entry with the value in effect, written out explicitly; optional fields only when set. This
     * loses which values came from the entry's class or a built-in default: to lay edits over an entry, start from
     * {@link #explicit} instead, so a changed class still fills the fields nothing sets.
     */
    public static JsonObject toJson(CatalogEntry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("item", entry.itemId().toString());
        for (Fields.Field field : Fields.ALL) {
            value(entry, field.name()).ifPresent(value -> json.add(field.name(), value));
        }
        return json;
    }

    /**
     * One field's value in effect, as JSON; empty for an optional field the entry doesn't set (a class, a
     * supply-and-demand override, {@code min_buy_markup}, {@code target_stock}). {@code max_stock} without a limit is -1.
     */
    public static Optional<JsonElement> value(CatalogEntry entry, String field) {
        CatalogEntry.Overrides o = entry.overrides();
        Object value = switch (field) {
            case "class" -> entry.itemClass().map(ResourceLocation::toString).orElse(null);
            case "base_price" -> entry.basePrice();
            case "markup" -> entry.markup();
            case "sell_fee" -> entry.sellFee();
            case "can_sell" -> entry.canSell();
            case "can_buy" -> entry.canBuy();
            case "stock_policy" -> entry.stock().policy().id();
            case "start_stock" -> entry.stock().startStock();
            case "min_stock" -> entry.stock().minStock();
            case "max_stock" -> entry.stock().maxStock().orElse(-1);
            case "overflow" -> entry.stock().overflow().id();
            case "target_stock" -> entry.stock().targetStock().isPresent() ? entry.stock().targetStock().getAsLong() : null;
            case "restock" -> entry.stock().restock();
            case "pricing" -> entry.pricing().toJson();
            case "min_price" -> entry.minPrice().orElse(null);
            case "max_price" -> entry.maxPrice().orElse(null);
            case "dynamic" -> entry.dynamic();
            case "min_buy_markup" -> entry.minBuyMarkup().orElse(null);
            case "sell_impact" -> o.sellImpact().orElse(null);
            case "buy_impact" -> o.buyImpact().orElse(null);
            case "recovery" -> o.recovery().orElse(null);
            case "floor" -> o.floor().orElse(null);
            case "ceiling" -> o.ceiling().orElse(null);
            default -> throw new IllegalArgumentException("unknown catalog field " + field);
        };
        return Optional.ofNullable(value).map(Fields::json);
    }

    /** Only the fields some catalog layer set, each with its newest value: the entry as the layers wrote it. */
    public static JsonObject explicit(ResourceLocation item, Map<String, List<FieldSource>> sources) {
        JsonObject json = new JsonObject();
        json.addProperty("item", item.toString());
        sources.forEach((field, layers) -> {
            if (!layers.isEmpty()) {
                json.add(field, layers.get(layers.size() - 1).value().deepCopy());
            }
        });
        return json;
    }

    /** A copy of {@code base} with every field of {@code patch} laid over it. */
    public static JsonObject merge(JsonObject base, JsonObject patch) {
        JsonObject merged = base.deepCopy();
        for (Map.Entry<String, JsonElement> field : patch.entrySet()) {
            merged.add(field.getKey(), field.getValue().deepCopy());
        }
        return merged;
    }
}
