package variableeconomy.market.catalog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DataResult;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Every catalog field, once. The loader, the class files, catalog JSON, the spreadsheet columns, the admin commands and
 * {@code /market admin info} all read this table, so a field added here reaches all of them. A field's value is
 * checked here for type and range; rules between fields are in {@link CatalogEntry}.
 * <p>
 * {@code unlimited_stock} is no longer a field of its own but an older name for {@code stock_policy}: see
 * {@link #normalise}.
 */
public final class Fields {
    /** How a value is written. */
    public enum Kind {
        /** A whole number that fits an {@code int}. */
        WHOLE,
        /** A whole number that fits a {@code long}. */
        LONG,
        DECIMAL,
        BOOLEAN,
        /** An item class name. */
        CLASS,
        /** One of a fixed set of names. */
        CHOICE,
        /** A JSON object: {@code pricing}, a provider and its settings. */
        OBJECT
    }

    /** Where a field's value comes from when no layer sets it. */
    public enum DefaultFrom {
        /** Every entry must have it. */
        REQUIRED,
        /** A fixed value in this table. */
        BUILT_IN,
        /** The server config. */
        SERVER_CONFIG,
        /** Another field: {@code min_buy_markup} follows {@code markup}. */
        DERIVED,
        /** Nothing: the field is simply not set. */
        NONE
    }

    /**
     * One field.
     *
     * @param classSettable whether an item class may set it
     * @param choices       the allowed names, for {@link Kind#CHOICE}
     */
    public record Field(String name, Kind kind, double min, double max, List<String> choices, DefaultFrom defaultFrom,
                        boolean classSettable) {
        /** What {@code info} says when no layer sets the field and no class does. */
        public String defaultLabel() {
            return switch (defaultFrom) {
                case SERVER_CONFIG -> "server config";
                case DERIVED -> "same as markup";
                default -> "default";
            };
        }
    }

    /** The old name of {@code stock_policy}: {@code true} means {@code unlimited}, {@code false} {@code finite}. */
    public static final String UNLIMITED_STOCK = "unlimited_stock";

    /** Every field, in the order {@code info} and the spreadsheet list them. */
    public static final List<Field> ALL = List.of(
            new Field("class", Kind.CLASS, 0, 0, List.of(), DefaultFrom.SERVER_CONFIG, false),
            new Field("base_price", Kind.WHOLE, 1, Integer.MAX_VALUE, List.of(), DefaultFrom.REQUIRED, false),
            decimal("markup", 0, 1000, DefaultFrom.SERVER_CONFIG),
            decimal("sell_fee", 0, 0.99, DefaultFrom.SERVER_CONFIG),
            bool("can_sell"),
            bool("can_buy"),
            new Field("stock_policy", Kind.CHOICE, 0, 0, Arrays.stream(StockPolicy.values()).map(StockPolicy::id).toList(),
                    DefaultFrom.SERVER_CONFIG, true),
            whole("start_stock", 0, DefaultFrom.SERVER_CONFIG),
            whole("min_stock", 0, DefaultFrom.SERVER_CONFIG),
            whole("max_stock", -1, DefaultFrom.SERVER_CONFIG),
            new Field("overflow", Kind.CHOICE, 0, 0, Arrays.stream(Overflow.values()).map(Overflow::id).toList(),
                    DefaultFrom.SERVER_CONFIG, true),
            whole("target_stock", 0, DefaultFrom.NONE),
            whole("restock", 0, DefaultFrom.BUILT_IN),
            new Field("pricing", Kind.OBJECT, 0, 0, List.of(), DefaultFrom.SERVER_CONFIG, true),
            decimal("min_price", 0, 1e15, DefaultFrom.NONE),
            decimal("max_price", 0, 1e15, DefaultFrom.NONE),
            bool("dynamic"),
            decimal("min_buy_markup", 0, 1000, DefaultFrom.DERIVED),
            decimal("sell_impact", 0, 0.5, DefaultFrom.SERVER_CONFIG),
            decimal("buy_impact", 0, 0.5, DefaultFrom.SERVER_CONFIG),
            decimal("recovery", 0, 1, DefaultFrom.SERVER_CONFIG),
            decimal("floor", 0.001, 1, DefaultFrom.SERVER_CONFIG),
            decimal("ceiling", 1, 1000, DefaultFrom.SERVER_CONFIG));

    private static final Map<String, Field> BY_NAME = new LinkedHashMap<>();

    static {
        ALL.forEach(field -> BY_NAME.put(field.name(), field));
    }

    private Fields() {
    }

    private static Field decimal(String name, double min, double max, DefaultFrom from) {
        return new Field(name, Kind.DECIMAL, min, max, List.of(), from, true);
    }

    private static Field whole(String name, long min, DefaultFrom from) {
        return new Field(name, Kind.LONG, min, Long.MAX_VALUE, List.of(), from, true);
    }

    private static Field bool(String name) {
        return new Field(name, Kind.BOOLEAN, 0, 0, List.of(), DefaultFrom.SERVER_CONFIG, true);
    }

    public static Optional<Field> get(String name) {
        return Optional.ofNullable(BY_NAME.get(name));
    }

    /** The fields an item class may set, by name, plus {@code unlimited_stock}. */
    public static List<String> classFields() {
        List<String> names = new ArrayList<>(ALL.stream().filter(Field::classSettable).map(Field::name).toList());
        names.add(UNLIMITED_STOCK);
        return List.copyOf(names);
    }

    /**
     * Rewrites {@code unlimited_stock} in one layer as {@code stock_policy}. A layer that sets both keeps
     * {@code stock_policy}, and {@code warn} is told. Changes {@code layer}; returns it.
     */
    public static JsonObject normalise(JsonObject layer, Consumer<String> warn) {
        JsonElement old = layer.remove(UNLIMITED_STOCK);
        if (old == null) {
            return layer;
        }
        if (layer.has("stock_policy")) {
            warn.accept("both unlimited_stock and stock_policy are set; unlimited_stock is ignored");
            return layer;
        }
        if (old.isJsonPrimitive() && old.getAsJsonPrimitive().isBoolean()) {
            layer.addProperty("stock_policy", (old.getAsBoolean() ? StockPolicy.UNLIMITED : StockPolicy.FINITE).id());
        } else {
            // Kept under the new name so the value is refused with the field's own message.
            layer.add("stock_policy", old);
        }
        return layer;
    }

    /**
     * Reads one field's value, checking its type and range: an {@code Integer}, {@code Long}, {@code Double},
     * {@code Boolean} or {@code String} (classes and choices).
     */
    public static DataResult<Object> read(Field field, JsonElement value) {
        String name = field.name();
        if (field.kind() == Kind.OBJECT) {
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                // A provider on its own may be written as just its name.
                JsonObject object = new JsonObject();
                object.add("provider", value);
                return DataResult.success(object);
            }
            if (!(value instanceof JsonObject object) || !(object.get("provider") instanceof JsonElement provider)
                    || !provider.isJsonPrimitive() || !provider.getAsJsonPrimitive().isString()) {
                return DataResult.error(() -> name + " must be an object naming a \"provider\", got " + value);
            }
            return DataResult.success(object.deepCopy());
        }
        if (!value.isJsonPrimitive()) {
            return DataResult.error(() -> name + " must be a single value, got " + value);
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        switch (field.kind()) {
            case BOOLEAN -> {
                return primitive.isBoolean() ? DataResult.success(primitive.getAsBoolean())
                        : DataResult.error(() -> name + " must be true or false, got " + value);
            }
            case CLASS -> {
                return primitive.isString() ? DataResult.success(primitive.getAsString())
                        : DataResult.error(() -> "class must be a name like \"rare_resource\", got " + value);
            }
            case CHOICE -> {
                return primitive.isString() && field.choices().contains(primitive.getAsString())
                        ? DataResult.success(primitive.getAsString())
                        : DataResult.error(() -> name + " must be one of " + String.join(", ", field.choices()) + ", got " + value);
            }
            case WHOLE, LONG -> {
                Optional<Long> whole = wholeNumber(primitive);
                if (whole.isEmpty() || whole.get() < field.min() || whole.get() > field.max()) {
                    return DataResult.error(() -> name + " must be a whole number from " + plain(field.min())
                            + (field.max() >= Long.MAX_VALUE ? " up" : " to " + plain(field.max())) + ", got " + value);
                }
                return DataResult.success(field.kind() == Kind.WHOLE ? (Object) whole.get().intValue() : whole.get());
            }
            case DECIMAL -> {
                // A range check also refuses NaN and infinities.
                if (!primitive.isNumber() || !(primitive.getAsDouble() >= field.min() && primitive.getAsDouble() <= field.max())) {
                    return DataResult.error(() -> name + " must be a number from " + plain(field.min()) + " to "
                            + plain(field.max()) + ", got " + value);
                }
                return DataResult.success(primitive.getAsDouble());
            }
            default -> throw new IllegalStateException("unknown kind " + field.kind());
        }
    }

    private static Optional<Long> wholeNumber(JsonPrimitive primitive) {
        if (!primitive.isNumber()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BigDecimal(primitive.getAsString()).longValueExact());
        } catch (ArithmeticException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** A value as JSON. */
    public static JsonElement json(Object value) {
        return switch (value) {
            case JsonElement element -> element.deepCopy();
            case Boolean b -> new JsonPrimitive(b);
            case Number n -> new JsonPrimitive(n);
            default -> new JsonPrimitive(value.toString());
        };
    }

    /** A number the shortest way: 0.5, 1000, not 1000.0. */
    public static String plain(double value) {
        return value >= Long.MAX_VALUE ? "no limit" : BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    /** The server config's value for a field whose default comes from it, as JSON; empty for others. */
    public static Optional<JsonElement> serverDefault(String field) {
        return Optional.ofNullable(switch (field) {
            case "markup" -> new JsonPrimitive(MarketSettings.markup());
            case "sell_fee" -> new JsonPrimitive(MarketSettings.sellFee());
            case "can_sell" -> new JsonPrimitive(MarketSettings.canSell());
            case "can_buy" -> new JsonPrimitive(MarketSettings.canBuy());
            case "dynamic" -> new JsonPrimitive(MarketSettings.dynamic());
            case "stock_policy" -> new JsonPrimitive(MarketSettings.stockPolicy().id());
            case "start_stock" -> new JsonPrimitive(MarketSettings.startStock());
            case "min_stock" -> new JsonPrimitive(MarketSettings.minStock());
            case "max_stock" -> new JsonPrimitive(MarketSettings.maxStock());
            case "overflow" -> new JsonPrimitive(MarketSettings.overflow().id());
            case "sell_impact" -> new JsonPrimitive(MarketSettings.sellImpact());
            case "buy_impact" -> new JsonPrimitive(MarketSettings.buyImpact());
            case "recovery" -> new JsonPrimitive(MarketSettings.recovery());
            case "floor" -> new JsonPrimitive(MarketSettings.floor());
            case "ceiling" -> new JsonPrimitive(MarketSettings.ceiling());
            case "pricing" -> {
                JsonObject object = new JsonObject();
                object.addProperty("provider", MarketSettings.pricingProvider());
                yield object;
            }
            default -> null;
        });
    }
}
