package variableeconomy.market.service.admin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.common.ModConfigSpec;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.CatalogJson;
import variableeconomy.market.catalog.CatalogOverlay;
import variableeconomy.market.catalog.FieldSource;
import variableeconomy.market.catalog.Fields;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.io.ConfigExport;
import variableeconomy.market.network.MarketSync;
import variableeconomy.market.pricing.EngineContext;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.PriceModel;
import variableeconomy.market.service.admin.AdminViews.AdminResult;
import variableeconomy.market.service.admin.AdminViews.ClassField;
import variableeconomy.market.service.admin.AdminViews.ClassView;
import variableeconomy.market.service.admin.AdminViews.ConfigExportResult;
import variableeconomy.market.service.admin.AdminViews.ConfigOption;
import variableeconomy.market.service.admin.AdminViews.FieldView;
import variableeconomy.market.service.admin.AdminViews.ItemView;
import variableeconomy.market.service.admin.AdminViews.Overridden;
import variableeconomy.market.service.admin.AdminViews.PricingAnswer;
import variableeconomy.market.service.admin.AdminViews.PricingInputs;
import variableeconomy.market.service.admin.AdminViews.PricingReport;
import variableeconomy.market.service.admin.AdminViews.ReloadSummary;
import variableeconomy.market.service.admin.AdminViews.StockFilter;
import variableeconomy.market.service.admin.AdminViews.StockView;
import variableeconomy.market.stock.StockLedger;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.stream.Collectors;

/**
 * The market's administration, as data: what the admin commands show and do, so an admin screen could show and do
 * the same. Server thread only. Views change nothing. Actions check everything first, change nothing on a refusal,
 * and write one line to core's audit log for each change; none moves money or posts a trade event.
 * <p>
 * Permission is the caller's to check ({@code /market admin} needs level 2, and {@code config set}/{@code reset} and
 * {@code export} level 4); a screen would check it again on the server for every action.
 */
public final class MarketAdmin {
    private MarketAdmin() {
    }

    // ---- Server config ----------------------------------------------------------------------------------------

    /** Every server option, in the file's order. */
    public static List<ConfigOption> config() {
        return MarketConfig.OPTIONS.keySet().stream().map(key -> option(key).orElseThrow()).toList();
    }

    /** One server option, or empty if there's none by that key. */
    public static Optional<ConfigOption> option(String key) {
        ModConfigSpec.ConfigValue<?> value = MarketConfig.OPTIONS.get(key);
        if (value == null) {
            return Optional.empty();
        }
        String now = display(MarketConfig.get(value));
        String def = display(value.getDefault());
        String comment = Optional.ofNullable(value.getSpec().getComment()).orElse("").replace('\n', ' ');
        return Optional.of(new ConfigOption(key, now, def, !now.equals(def), allowed(key, value), comment));
    }

    /**
     * Sets a server option from text as {@code config set} takes it, saves the file and applies it at once, as saving
     * the file does (prices recalculated, round trips checked again, players sent the new prices).
     */
    public static AdminResult setConfig(CommandSourceStack source, String key, String text) {
        ModConfigSpec.ConfigValue<?> value = MarketConfig.OPTIONS.get(key);
        if (value == null) {
            return AdminResult.refused("There's no server option \"%s\"; /market admin config lists them".formatted(key));
        }
        Object parsed;
        try {
            parsed = parse(key, value, text);
        } catch (IllegalArgumentException e) {
            return AdminResult.refused("%s can't be %s: %s".formatted(key, text, e.getMessage()));
        }
        return apply(source, key, value, parsed, "Set");
    }

    /** Puts a server option back to its default. */
    public static AdminResult resetConfig(CommandSourceStack source, String key) {
        ModConfigSpec.ConfigValue<?> value = MarketConfig.OPTIONS.get(key);
        if (value == null) {
            return AdminResult.refused("There's no server option \"%s\"; /market admin config lists them".formatted(key));
        }
        return apply(source, key, value, value.getDefault(), "Reset");
    }

    @SuppressWarnings("unchecked")
    private static AdminResult apply(CommandSourceStack source, String key, ModConfigSpec.ConfigValue<?> value, Object parsed,
                                     String verb) {
        if (!MarketConfig.SPEC.isLoaded()) {
            return AdminResult.refused("The market's server config isn't loaded");
        }
        String before = display(value.get());
        String after = display(parsed);
        if (before.equals(after)) {
            return AdminResult.refused("%s is already %s".formatted(key, show(after)));
        }
        ((ModConfigSpec.ConfigValue<Object>) value).set(parsed);
        MarketConfig.SPEC.save();
        MarketModule.configChanged(source.getServer());
        CoreApi.audit().record(source, "config", key, "ok", new JsonPrimitive(before), new JsonPrimitive(after));
        List<String> warnings = new ArrayList<>();
        if (value == MarketConfig.INTERVAL_TICKS) {
            warnings.add("Prices away from normal jump once to where the new interval would have brought them");
        }
        return new AdminResult(true, "%s %s to %s (was %s), saved to config/%s".formatted(verb, key, show(after), show(before),
                MarketConfig.FILE), List.copyOf(warnings));
    }

    private static String show(String value) {
        return value.isEmpty() ? "\"\"" : value;
    }

    /** A value as {@code config set} takes it: lists comma-separated, {@code []} for an empty one. */
    static String display(Object value) {
        if (value instanceof List<?> list) {
            return list.isEmpty() ? "[]" : list.stream().map(String::valueOf).collect(Collectors.joining(","));
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof Double d) {
            return Fields.plain(d);
        }
        return String.valueOf(value);
    }

    private static String allowed(String key, ModConfigSpec.ConfigValue<?> value) {
        Object def = value.getDefault();
        ModConfigSpec.ValueSpec spec = value.getSpec();
        if (value == MarketConfig.PRICING_PROVIDER) {
            return "a pricing provider: " + Providers.all().keySet().stream().map(Providers::shortName).sorted()
                    .collect(Collectors.joining(", "));
        }
        if (value == MarketConfig.DEFAULT_CLASS) {
            return "a class name, or \"\" for none";
        }
        if (value == MarketConfig.CATEGORIES) {
            return "category names or tag IDs, comma-separated; [] for none";
        }
        if (value == MarketConfig.CREATIVE_TAB_FALLBACK) {
            return "category=creative_tab_id entries, comma-separated; [] for none";
        }
        if (def instanceof Boolean) {
            return "true or false";
        }
        if (def instanceof Enum<?> e) {
            return java.util.Arrays.stream(e.getDeclaringClass().getEnumConstants()).map(Enum::name).collect(Collectors.joining(", "));
        }
        if (spec.getRange() != null) {
            return display(spec.getRange().getMin()) + " to " + display(spec.getRange().getMax());
        }
        return "text";
    }

    /** Text to the option's type, checked by the option's own validator and, for names, against what's installed. */
    private static Object parse(String key, ModConfigSpec.ConfigValue<?> value, String raw) {
        String text = raw.trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        Object def = value.getDefault();
        Object parsed;
        try {
            if (def instanceof Boolean) {
                if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")) {
                    throw new IllegalArgumentException("it's true or false");
                }
                parsed = Boolean.parseBoolean(text.toLowerCase(Locale.ROOT));
            } else if (def instanceof Integer) {
                parsed = Integer.parseInt(text);
            } else if (def instanceof Long) {
                parsed = Long.parseLong(text);
            } else if (def instanceof Double) {
                double d = Double.parseDouble(text);
                if (!Double.isFinite(d)) {
                    throw new NumberFormatException();
                }
                parsed = d;
            } else if (def instanceof Enum<?> e) {
                String wanted = text;
                parsed = java.util.Arrays.stream(e.getDeclaringClass().getEnumConstants())
                        .filter(c -> c.name().equalsIgnoreCase(wanted)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("it's one of " + allowed(key, value)));
            } else if (def instanceof List<?>) {
                List<String> list = text.equals("[]") || text.isEmpty() ? List.of()
                        : java.util.Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
                for (String entry : list) {
                    boolean ok = value == MarketConfig.CATEGORIES ? MarketConfig.validCategory(entry) : MarketConfig.validFallback(entry);
                    if (!ok) {
                        throw new IllegalArgumentException("\"%s\" isn't a valid entry (%s)".formatted(entry, allowed(key, value)));
                    }
                }
                parsed = new ArrayList<>(list);
            } else {
                parsed = text;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("it's a number from " + allowed(key, value));
        }
        if (!value.getSpec().test(parsed)) {
            throw new IllegalArgumentException("it must be " + allowed(key, value));
        }
        if (value == MarketConfig.PRICING_PROVIDER) {
            Optional<ResourceLocation> id = Providers.parseId((String) parsed);
            if (id.isEmpty() || Providers.get(id.get()).isEmpty()) {
                throw new IllegalArgumentException("no installed provider has that name; it must be " + allowed(key, value));
            }
        }
        if (value == MarketConfig.DEFAULT_CLASS && !((String) parsed).isEmpty()) {
            Optional<ResourceLocation> id = ItemClasses.parseId((String) parsed);
            if (id.isEmpty() || ItemClasses.get(ItemClasses.resolve(id.get())).isEmpty()) {
                throw new IllegalArgumentException("there's no class by that name; /market admin classes lists them");
            }
        }
        return parsed;
    }

    // ---- Items ------------------------------------------------------------------------------------------------

    /** Catalog fields in the order {@code info} lists them. */
    private static final List<String> FIELDS = Fields.ALL.stream().map(Fields.Field::name).toList();

    /** Every field of a listed item with where it comes from, or what each layer says about an unlisted one. */
    public static ItemView item(MinecraftServer server, Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        Optional<String> problem = Optional.ofNullable(MarketCatalog.INSTANCE.problems().get(id));
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isPresent()) {
            CatalogEntry entry = listed.get();
            JsonObject values = CatalogJson.toJson(entry);
            PriceModel.Inputs inputs = PricingEngine.inputs(entry);
            Map<String, List<FieldSource>> sources = MarketCatalog.INSTANCE.sources(item);
            Optional<ItemClasses.ItemClass> itemClass = entry.itemClass().flatMap(ItemClasses::get);
            List<FieldView> fields = FIELDS.stream().map(field -> field(field, values, inputs, sources.get(field), itemClass)).toList();
            return new ItemView(id, true, fields, Optional.of(stockOf(server, entry)), Optional.empty(), List.of(), Optional.empty(), problem);
        }
        MarketOverrides.Snapshot overrides = MarketOverrides.get(server).snapshot();
        Optional<String> fileEntry = MarketCatalog.INSTANCE.fileEntry(item).map(entry -> {
            JsonObject json = CatalogJson.toJson(entry);
            json.remove("item");
            return json.toString();
        });
        List<String> rules = overrides.tags().stream()
                .filter(rule -> CatalogOverlay.registryTag(rule.tag()).contains(item))
                .map(rule -> "#" + rule.tag() + " " + rule.patch())
                .toList();
        return new ItemView(id, false, List.of(), Optional.empty(), fileEntry, rules,
                Optional.ofNullable(overrides.items().get(id)).map(JsonObject::deepCopy), problem);
    }

    /**
     * A field no layer sets shows the value from the item's class, its built-in default, the server config value, or
     * (for min_buy_markup) the markup it follows.
     */
    private static FieldView field(String field, JsonObject values, PriceModel.Inputs inputs, List<FieldSource> layers,
                                   Optional<ItemClasses.ItemClass> itemClass) {
        String value = field.equals("class") && values.has(field)
                ? ItemClasses.parseId(values.get(field).getAsString()).map(ItemClasses::shortName).orElse("?")
                : values.has(field) ? show(values.get(field)) : switch (field) {
            case "sell_impact" -> Fields.plain(inputs.sellImpact());
            case "buy_impact" -> Fields.plain(inputs.buyImpact());
            case "recovery" -> Fields.plain(inputs.recovery());
            case "floor" -> Fields.plain(inputs.floor());
            case "ceiling" -> Fields.plain(inputs.ceiling());
            case "min_buy_markup" -> Fields.plain(inputs.minBuyMarkup());
            default -> "none";
        };
        if (layers == null || layers.isEmpty()) {
            if (itemClass.isPresent() && itemClass.get().sets(field)) {
                return new FieldView(field, value, "class " + ItemClasses.shortName(itemClass.get().id()), List.of());
            }
            String from = field.equals("class")
                    ? values.has("class") ? "server config default_class" : "default"
                    : Fields.get(field).map(Fields.Field::defaultLabel).orElse("default");
            return new FieldView(field, value, from, List.of());
        }
        List<Overridden> overrides = new ArrayList<>();
        for (int i = layers.size() - 2; i >= 0; i--) {
            overrides.add(new Overridden(show(layers.get(i).value()), layers.get(i).layer()));
        }
        return new FieldView(field, value, layers.get(layers.size() - 1).layer(), List.copyOf(overrides));
    }

    /** Numbers in plain form (0.0005, not 5.0E-4; 16, not 16.0); text as it is; anything else as JSON. */
    public static String show(JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            return new BigDecimal(value.getAsString()).stripTrailingZeros().toPlainString();
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            return value.getAsString();
        }
        return value.toString();
    }

    // ---- Classes ----------------------------------------------------------------------------------------------

    /** A class and its values, with which were set in game; empty if there's no such class. */
    public static Optional<ClassView> itemClass(MinecraftServer server, ResourceLocation id) {
        Optional<ItemClasses.ItemClass> found = ItemClasses.get(id);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ItemClasses.ItemClass itemClass = found.get();
        JsonObject edits = MarketOverrides.get(server).classEdit(id).map(MarketOverrides.ClassEdit::values).orElse(new JsonObject());
        Optional<ItemClasses.ItemClass> file = ItemClasses.fromFile(id);
        List<ClassField> fields = new ArrayList<>();
        for (Fields.Field field : Fields.ALL) {
            if (!itemClass.sets(field.name())) {
                continue;
            }
            boolean inGame = edits.has(field.name());
            Optional<String> fileValue = inGame ? file.filter(f -> f.sets(field.name())).map(f -> show(f.values().get(field.name())))
                    : Optional.empty();
            fields.add(new ClassField(field.name(), show(itemClass.values().get(field.name())), inGame, fileValue));
        }
        List<String> oldNames = new ArrayList<>();
        ItemClasses.aliases().forEach((alias, target) -> {
            if (ItemClasses.resolve(alias).equals(id)) {
                oldNames.add(ItemClasses.shortName(alias));
            }
        });
        int members = (int) MarketCatalog.INSTANCE.entries().stream().filter(entry -> entry.itemClass().equals(Optional.of(id))).count();
        return Optional.of(new ClassView(id, ItemClasses.shortName(id), itemClass.origin(), members, itemClass.description(),
                List.copyOf(fields), List.copyOf(oldNames)));
    }

    // ---- Stock ------------------------------------------------------------------------------------------------

    /** A listed item's stock and stock settings; empty if it isn't listed. */
    public static Optional<StockView> stock(MinecraftServer server, Item item) {
        return MarketCatalog.INSTANCE.get(item).map(entry -> stockOf(server, entry));
    }

    private static StockView stockOf(MinecraftServer server, CatalogEntry entry) {
        StockRules rules = entry.stock();
        long stored = MarketStockData.get(server).getStock(entry.itemId());
        List<FieldSource> layers = MarketCatalog.INSTANCE.sources(entry.item()).getOrDefault("stock_policy", List.of());
        String policyFrom = !layers.isEmpty() ? layers.get(layers.size() - 1).layer()
                : entry.itemClass().flatMap(ItemClasses::get).filter(c -> c.sets("stock_policy"))
                .map(c -> "class " + ItemClasses.shortName(c.id()))
                .orElse(Fields.get("stock_policy").map(Fields.Field::defaultLabel).orElse("default"));
        long now = MarketStockData.now(server);
        long interval = variableeconomy.market.MarketSettings.intervalTicks();
        long toRestock = rules.restocks() ? interval - Math.floorMod(now, interval) : -1;
        long from = MarketActivity.minute(now) - MarketActivity.KEPT_MINUTES + 1;
        Optional<MarketActivity.Item> activity = MarketActivity.get(server).item(entry.itemId());
        long bought = activity.map(a -> a.count(true, from)).orElse(0L);
        long sold = activity.map(a -> a.count(false, from)).orElse(0L);
        return new StockView(entry.itemId(), rules.policy(), policyFrom, stored, rules.minStockInEffect(), rules.maxStock(),
                rules.targetStock(), rules.restock(), rules.overflow(), StockLedger.available(entry, stored),
                StockLedger.room(entry, stored), toRestock, bought, sold);
    }

    /** Listed items in a stock state, by item ID. Unlimited items are never empty, low or full. */
    public static List<StockView> stocks(MinecraftServer server, StockFilter filter) {
        return MarketCatalog.INSTANCE.entries().stream()
                .filter(entry -> !entry.stock().unlimited())
                .map(entry -> stockOf(server, entry))
                .filter(view -> switch (filter) {
                    case EMPTY -> view.stock() == 0;
                    case LOW -> (view.minStock() > 0 && view.stock() < view.minStock())
                            || (view.targetStock().isPresent() && view.stock() * 10 < view.targetStock().getAsLong());
                    case FULL -> view.maxStock().isPresent() && view.stock() >= view.maxStock().getAsLong();
                })
                .sorted(Comparator.comparing(view -> view.item().toString()))
                .toList();
    }

    /**
     * Sets an item's stock. Refused for unlimited items; allowed for an unlisted item (kept for if it's listed) and
     * above {@code max_stock}, each with a warning in the message.
     */
    public static AdminResult setStock(CommandSourceStack source, Item item, long qty) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        Optional<CatalogEntry> entry = MarketCatalog.INSTANCE.get(item);
        if (entry.map(CatalogEntry::unlimitedStock).orElse(false)) {
            return AdminResult.refused(("%s has unlimited stock in the market catalog, so its stock can't be set. "
                    + "Give it another stock_policy first, such as /market admin set %s stock_policy finite.").formatted(id, id));
        }
        if (qty < 0) {
            return AdminResult.refused("A stock can't be negative");
        }
        long before = changeStock(source, item, "setstock", qty);
        OptionalLong max = entry.map(e -> e.stock().maxStock()).orElse(OptionalLong.empty());
        String note = entry.isEmpty() ? " (warning: not listed in the catalog)"
                : max.isPresent() && qty > max.getAsLong()
                ? " (above its max_stock %d: no sale adds to it until players buy it below that)".formatted(max.getAsLong()) : "";
        return AdminResult.done("Set %s stock to %d%s".formatted(id, qty, note));
    }

    /** Empties an item's stock; it stays listed. Refused for unlimited items. */
    public static AdminResult clearStock(CommandSourceStack source, Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        if (MarketCatalog.INSTANCE.get(item).map(CatalogEntry::unlimitedStock).orElse(false)) {
            return AdminResult.refused(id + " has unlimited stock, so there's nothing to clear");
        }
        long before = changeStock(source, item, "clearstock", 0);
        return AdminResult.done("Cleared %s stock (was %d). It stays listed".formatted(id, before));
    }

    /**
     * Adds to (positive {@code delta}) or takes from (negative) a listed item's stock. Refused for unlisted and
     * unlimited items, below 0 and past a {@code long}; above {@code max_stock} or below {@code min_stock} is allowed,
     * with a warning.
     */
    public static AdminResult addStock(CommandSourceStack source, Item item, long delta) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isEmpty()) {
            return AdminResult.refused(id + " isn't listed; /market admin setstock sets the stock of an unlisted item");
        }
        if (listed.get().unlimitedStock()) {
            return AdminResult.refused(("%s has unlimited stock, so its stock can't change. Give it another stock_policy first, "
                    + "such as /market admin set %s stock_policy finite.").formatted(id, id));
        }
        long before = MarketStockData.get(source.getServer()).getStock(id);
        long after;
        try {
            after = Math.addExact(before, delta);
        } catch (ArithmeticException e) {
            return AdminResult.refused("That would be more stock than the market can count");
        }
        if (after < 0) {
            return AdminResult.refused("%s has only %d in stock, so %d can't be taken".formatted(id, before, -delta));
        }
        changeStock(source, item, delta >= 0 ? "addstock" : "takestock", after);
        StockRules rules = listed.get().stock();
        List<String> warnings = new ArrayList<>();
        rules.maxStock().ifPresent(max -> {
            if (after > max) {
                warnings.add("above its max_stock %d: no sale adds to it until players buy it below that".formatted(max));
            }
        });
        if (after < rules.minStockInEffect()) {
            warnings.add("below its min_stock %d: players can't buy any until it's above that".formatted(rules.minStockInEffect()));
        }
        return new AdminResult(true, "%s %d %s %s's stock: %d → %d".formatted(delta >= 0 ? "Added" : "Took", Math.abs(delta),
                delta >= 0 ? "to" : "from", id, before, after), List.copyOf(warnings));
    }

    /** One restocking step now for a listed item that restocks, as the recovery step would make it. */
    public static AdminResult restock(CommandSourceStack source, Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isEmpty()) {
            return AdminResult.refused(id + " isn't listed");
        }
        StockRules rules = listed.get().stock();
        if (!rules.restocks()) {
            String why = rules.policy() != StockPolicy.FINITE ? "its stock policy is " + rules.policy().id() + ", not finite"
                    : rules.targetStock().isEmpty() ? "it has no target_stock" : "its restock is 0";
            return AdminResult.refused("%s doesn't restock: %s".formatted(id, why));
        }
        long before = MarketStockData.get(source.getServer()).getStock(id);
        long target = rules.targetStock().getAsLong();
        if (before >= target) {
            return AdminResult.refused("%s already has %d, at or above its target_stock %d".formatted(id, before, target));
        }
        long after = before + Math.min(rules.restock(), target - before);
        changeStock(source, item, "restock", after);
        return AdminResult.done("Restocked %s: %d → %d (target_stock %d)".formatted(id, before, after, target));
    }

    /** Sets the stock, then records a chart point, updates open screens and writes the audit line. Returns the old stock. */
    private static long changeStock(CommandSourceStack source, Item item, String action, long after) {
        MinecraftServer server = source.getServer();
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        MarketStockData market = MarketStockData.get(server);
        long before = market.getStock(id);
        market.setStock(id, after);
        MarketCatalog.INSTANCE.get(item).filter(CatalogEntry::dynamic).ifPresent(entry -> MarketService.recordHistoryPoint(server, entry));
        MarketSync.broadcastRow(server, item);
        CoreApi.audit().record(source, action, id.toString(), "ok", new JsonPrimitive(before), new JsonPrimitive(after));
        return before;
    }

    // ---- Pricing ----------------------------------------------------------------------------------------------

    /**
     * How a listed item is priced, step by step, with the totals for {@code quantity} units (0 for none); empty if it
     * isn't listed. Changes nothing.
     */
    public static Optional<PricingReport> pricing(MinecraftServer server, Item item, int quantity) {
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isEmpty()) {
            return Optional.empty();
        }
        CatalogEntry entry = listed.get();
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        List<FieldSource> layers = MarketCatalog.INSTANCE.sources(item).getOrDefault("pricing", List.of());
        String layer = layers.isEmpty() ? "the server config" : layers.get(layers.size() - 1).layer();
        PricingProvider provider = PricingEngine.providerFor(entry);
        Optional<ResourceLocation> missing = PricingEngine.missingProvider(entry);
        Optional<JsonObject> settings = entry.pricing().rawParams().size() > 0 && provider.id().equals(entry.pricing().provider())
                ? Optional.of(entry.pricing().rawParams().deepCopy()) : Optional.empty();
        PricingEngine.Priced priced;
        try {
            priced = PricingEngine.at(market, MarketActivity.get(server), entry, now);
        } catch (PricingException e) {
            return Optional.of(new PricingReport(entry.itemId(), entry.dynamic(), provider.id(), layer, missing, settings,
                    Optional.of(e.getMessage()), variableeconomy.market.api.pricing.ProviderState.EMPTY, -1, Optional.empty(),
                    Optional.empty(), Optional.empty()));
        }
        EngineContext c = priced.context();
        long hour = 60 * MarketActivity.MINUTE;
        PricingInputs inputs = new PricingInputs(entry.basePrice(), entry.markup(), entry.sellFee(), c.floor(), c.ceiling(), c.stock(),
                entry.stock().policy(), c.history().bought(hour), c.history().sold(hour));
        long since = c.lastUpdate() >= 0 ? c.ticksSinceUpdate() : -1;
        Optional<PricingAnswer> answer = Optional.empty();
        Optional<String> failure = Optional.empty();
        try {
            PricingEngine.Explained explained = PricingEngine.explain(priced);
            Optional<Long> sellTotal = Optional.empty();
            Optional<Long> buyTotal = Optional.empty();
            if (quantity > 0) {
                PricingEngine.Order sold = PricingEngine.sell(priced, quantity);
                PricingEngine.Order bought = PricingEngine.buy(priced, quantity);
                sellTotal = sold.overflow() ? Optional.empty() : Optional.of(sold.total());
                buyTotal = bought.overflow() ? Optional.empty() : Optional.of(bought.total());
            }
            answer = Optional.of(new PricingAnswer(explained.raw(), explained.pays(), explained.charges(), List.copyOf(explained.applied()),
                    PricingEngine.unitPays(priced), PricingEngine.unitCharges(priced), PricingEngine.index(priced),
                    PricingEngine.lowestUnitCharge(priced), quantity, sellTotal, buyTotal));
        } catch (PricingException e) {
            failure = Optional.of(e.getMessage());
        }
        return Optional.of(new PricingReport(entry.itemId(), entry.dynamic(), provider.id(), layer, missing, settings, Optional.empty(),
                priced.state(), since, Optional.of(inputs), answer, failure));
    }

    // ---- Reload -----------------------------------------------------------------------------------------------

    /** The live catalog as of the last {@link #catalogChanged}; server thread only. */
    private static Map<Item, CatalogEntry> seen = Map.of();
    private static ReloadSummary lastSummary = ReloadSummary.NONE;

    /**
     * Called each time the live catalog is rebuilt ({@code MarketModule.catalogReloaded}): works out what changed since
     * the last time. The first call after a server starts has nothing to compare with.
     */
    public static ReloadSummary catalogChanged() {
        Map<Item, CatalogEntry> now = new LinkedHashMap<>();
        MarketCatalog.INSTANCE.entries().forEach(entry -> now.put(entry.item(), entry));
        Map<Item, CatalogEntry> before = seen;
        List<ResourceLocation> added = new ArrayList<>();
        List<ResourceLocation> removed = new ArrayList<>();
        List<ResourceLocation> price = new ArrayList<>();
        List<ResourceLocation> provider = new ArrayList<>();
        List<ResourceLocation> policy = new ArrayList<>();
        now.forEach((item, entry) -> {
            CatalogEntry old = before.get(item);
            if (old == null) {
                added.add(entry.itemId());
                return;
            }
            if (old.basePrice() != entry.basePrice()) {
                price.add(entry.itemId());
            }
            if (!PricingEngine.providerFor(old).id().equals(PricingEngine.providerFor(entry).id()) || old.dynamic() != entry.dynamic()) {
                provider.add(entry.itemId());
            }
            if (old.stock().policy() != entry.stock().policy()) {
                policy.add(entry.itemId());
            }
        });
        before.forEach((item, entry) -> {
            if (!now.containsKey(item)) {
                removed.add(entry.itemId());
            }
        });
        Comparator<ResourceLocation> byId = Comparator.comparing(ResourceLocation::toString);
        List.of(added, removed, price, provider, policy).forEach(list -> list.sort(byId));
        MarketCatalog.Loaded files = MarketCatalog.INSTANCE.files();
        int skipped = (int) files.problems().stream().filter(MarketCatalog.Problem::skipped).count();
        ReloadSummary summary = new ReloadSummary(before.isEmpty(), now.size(), List.copyOf(added), List.copyOf(removed),
                List.copyOf(price), List.copyOf(provider), List.copyOf(policy), skipped, files.unpriced());
        seen = Map.copyOf(now);
        lastSummary = summary;
        return summary;
    }

    /** What the last rebuild of the catalog changed. */
    public static ReloadSummary lastReload() {
        return lastSummary;
    }

    /** When the server stops: the next start compares with nothing. */
    public static void forgetCatalog() {
        seen = Map.of();
        lastSummary = ReloadSummary.NONE;
    }

    /** Re-reads the catalog files and says what changed. */
    public static ReloadSummary reload(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        int count = MarketCatalog.INSTANCE.reloadNow(server.getResourceManager());
        MarketModule.catalogReloaded(server);
        ReloadSummary summary = lastSummary;
        CoreApi.audit().record(source, "reload", "catalog", "ok: %d entries".formatted(count), null, null);
        return summary;
    }

    // ---- Export -----------------------------------------------------------------------------------------------

    /**
     * Writes the world's in-game catalog work (classes made or edited in game, item edits and tag rules) as files laid
     * out like the config folder, and the server options that differ from their defaults, to a new folder under
     * {@code exportsRoot}.
     */
    public static ConfigExportResult exportConfig(CommandSourceStack source, Path exportsRoot) throws IOException {
        MinecraftServer server = source.getServer();
        JsonObject changed = new JsonObject();
        for (ConfigOption option : config()) {
            if (option.changed()) {
                Object value = MarketConfig.get(MarketConfig.OPTIONS.get(option.key()));
                if (value instanceof List<?> list) {
                    JsonArray array = new JsonArray();
                    list.forEach(e -> array.add(String.valueOf(e)));
                    changed.add(option.key(), array);
                } else if (value instanceof Number n) {
                    changed.addProperty(option.key(), n);
                } else if (value instanceof Boolean b) {
                    changed.addProperty(option.key(), b);
                } else {
                    changed.addProperty(option.key(), display(value));
                }
            }
        }
        ConfigExportResult result = ConfigExport.export(exportsRoot, MarketOverrides.get(server).snapshot(), changed);
        CoreApi.audit().record(source, "export", "config", "ok: %d classes, %d items to %s".formatted(result.classes().size(),
                result.items(), result.folder().getFileName()), null, null);
        return result;
    }
}
