package variableeconomy.market.catalog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;
import variableeconomy.market.stock.StockRules;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * One listed item, with every value resolved: what no catalog layer or class sets comes from the server config or a
 * built-in default ({@link Fields}). Prices are in bits.
 *
 * @param basePrice    what the market pays per unit before the supply/demand factor and fee
 * @param markup       extra fraction charged when the market sells, e.g. 0.5 means buyers pay 150%
 * @param sellFee      fraction kept back from what the market pays (a money sink)
 * @param dynamic      whether the supply/demand factor moves for this item; if false it stays at 1.0
 * @param minBuyMarkup unlimited items only: the lowest markup the buy price can fall to; empty means {@code markup}
 * @param overrides    per-item replacements for the server config's supply-and-demand settings
 * @param stock        the stock policy and its settings
 * @param itemClass    the item class whose values filled the fields no catalog layer set, if any
 * @param pricing      the pricing provider and its settings ({@code dynamic: false} prices with {@code fixed} anyway)
 * @param minPrice     the least one unit may pay or cost, in bits; empty for no limit
 * @param maxPrice     the most one unit may pay or cost, in bits; empty for no limit
 */
public record CatalogEntry(Item item, ResourceLocation itemId, int basePrice, double markup, boolean canSell,
                           boolean canBuy, double sellFee, boolean dynamic, Optional<Double> minBuyMarkup,
                           Overrides overrides, StockRules stock, Optional<ResourceLocation> itemClass,
                           PricingSpec pricing, Optional<Double> minPrice, Optional<Double> maxPrice) {

    /** The built-in markup, also the server config's default. */
    public static final double DEFAULT_MARKUP = 0.5;

    /** Supply-and-demand settings an entry may override; empty means "use the server config". */
    public record Overrides(Optional<Double> sellImpact, Optional<Double> buyImpact, Optional<Double> recovery,
                            Optional<Double> floor, Optional<Double> ceiling) {
        public static final Overrides NONE =
                new Overrides(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    /**
     * An entry with a finite or unlimited stock and the server config's other stock settings, as entries were before
     * stock policies.
     */
    public CatalogEntry(Item item, ResourceLocation itemId, int basePrice, double markup, long startStock, boolean canSell,
                        boolean canBuy, boolean unlimitedStock, double sellFee, boolean dynamic,
                        Optional<Double> minBuyMarkup, Overrides overrides, Optional<ResourceLocation> itemClass) {
        this(item, itemId, basePrice, markup, canSell, canBuy, sellFee, dynamic, minBuyMarkup, overrides,
                defaultStock(unlimitedStock ? StockPolicy.UNLIMITED : StockPolicy.FINITE, startStock), itemClass);
    }

    /** An entry priced by the server config's provider, with no price limits. */
    public CatalogEntry(Item item, ResourceLocation itemId, int basePrice, double markup, boolean canSell, boolean canBuy,
                        double sellFee, boolean dynamic, Optional<Double> minBuyMarkup, Overrides overrides, StockRules stock,
                        Optional<ResourceLocation> itemClass) {
        this(item, itemId, basePrice, markup, canSell, canBuy, sellFee, dynamic, minBuyMarkup, overrides, stock, itemClass,
                defaultPricing(), Optional.empty(), Optional.empty());
    }

    /** The server config's pricing provider, with no settings; {@code price_factor} if the config names none that exists. */
    public static PricingSpec defaultPricing() {
        ResourceLocation id = Providers.parseId(MarketSettings.pricingProvider()).filter(p -> Providers.get(p).isPresent())
                .orElse(Providers.PRICE_FACTOR.id());
        return new PricingSpec(id, new JsonObject());
    }

    /** Stock settings with this policy and start stock, and the server config's other values. */
    public static StockRules defaultStock(StockPolicy policy, long startStock) {
        long max = MarketSettings.maxStock();
        return new StockRules(policy, startStock, MarketSettings.minStock(), max < 0 ? OptionalLong.empty() : OptionalLong.of(max),
                OptionalLong.empty(), 0, MarketSettings.overflow());
    }

    /** Whether the market always has this item: its stock policy is {@code unlimited}. */
    public boolean unlimitedStock() {
        return stock.unlimited();
    }

    /** Stock given the first time the item appears in the market's saved data. */
    public long startStock() {
        return stock.startStock();
    }

    /** A copy with a different unlimited flag: {@code unlimited}, or else {@code finite}. */
    public CatalogEntry withUnlimitedStock(boolean unlimited) {
        return withStock(stock.withPolicy(unlimited ? StockPolicy.UNLIMITED : StockPolicy.FINITE));
    }

    /** A copy with different stock settings. */
    public CatalogEntry withStock(StockRules rules) {
        return new CatalogEntry(item, itemId, basePrice, markup, canSell, canBuy, sellFee, dynamic, minBuyMarkup, overrides,
                rules, itemClass, pricing, minPrice, maxPrice);
    }

    /** A copy priced by another provider, with these price limits. */
    public CatalogEntry withPricingProvider(PricingSpec spec, Optional<Double> min, Optional<Double> max) {
        return new CatalogEntry(item, itemId, basePrice, markup, canSell, canBuy, sellFee, dynamic, minBuyMarkup, overrides,
                stock, itemClass, spec, min, max);
    }

    /** A copy with different supply/demand settings. */
    public CatalogEntry withPricing(double sellFee, boolean dynamic, Optional<Double> minBuyMarkup, Overrides overrides) {
        return new CatalogEntry(item, itemId, basePrice, markup, canSell, canBuy, sellFee, dynamic, minBuyMarkup, overrides,
                stock, itemClass, pricing, minPrice, maxPrice);
    }

    /**
     * Builds an entry from catalog JSON whose class values, if any, are already merged in. Every field is checked with
     * {@link Fields#read}, then the rules between fields. Unknown fields are ignored. {@code entry} isn't changed.
     */
    static DataResult<CatalogEntry> fromJson(JsonObject entry, Item item, ResourceLocation itemId, Optional<ResourceLocation> itemClass) {
        JsonObject json = Fields.normalise(entry.deepCopy(), warning -> { });
        Map<String, Object> values = new HashMap<>();
        for (Fields.Field field : Fields.ALL) {
            JsonElement value = json.get(field.name());
            if (value == null || field.kind() == Fields.Kind.CLASS) {
                continue;
            }
            DataResult<Object> read = Fields.read(field, value);
            if (read.error().isPresent()) {
                return DataResult.error(read.error().get().messageSupplier());
            }
            values.put(field.name(), read.result().orElseThrow());
        }
        if (!values.containsKey("base_price")) {
            return DataResult.error(() -> "base_price is missing");
        }
        double markup = (Double) values.getOrDefault("markup", MarketSettings.markup());
        Optional<Double> minBuyMarkup = Optional.ofNullable((Double) values.get("min_buy_markup"));
        // Checked only when set explicitly: the default (= markup) is fine even when markup is 0.
        if (minBuyMarkup.isPresent() && (minBuyMarkup.get() <= 0 || minBuyMarkup.get() > markup)) {
            return DataResult.error(() -> "min_buy_markup must be > 0 and <= markup (" + markup + "), got " + minBuyMarkup.get());
        }

        StockPolicy policy = StockPolicy.byId((String) values.getOrDefault("stock_policy", MarketSettings.stockPolicy().id()))
                .orElseThrow();
        long maxValue = (Long) values.getOrDefault("max_stock", MarketSettings.maxStock());
        OptionalLong max = maxValue < 0 ? OptionalLong.empty() : OptionalLong.of(maxValue);
        OptionalLong target = values.containsKey("target_stock") ? OptionalLong.of((Long) values.get("target_stock")) : OptionalLong.empty();
        StockRules stock = new StockRules(policy,
                (Long) values.getOrDefault("start_stock", MarketSettings.startStock()),
                (Long) values.getOrDefault("min_stock", MarketSettings.minStock()),
                max, target, (Long) values.getOrDefault("restock", 0L),
                Overflow.byId((String) values.getOrDefault("overflow", MarketSettings.overflow().id())).orElseThrow());
        Optional<String> stockProblem = stockProblem(stock);
        if (stockProblem.isPresent()) {
            return DataResult.error(stockProblem::get);
        }
        DataResult<PricingSpec> pricing = values.containsKey("pricing") ? pricing((JsonObject) values.get("pricing"))
                : DataResult.success(defaultPricing());
        if (pricing.error().isPresent()) {
            return DataResult.error(pricing.error().get().messageSupplier());
        }
        Optional<Double> minPrice = Optional.ofNullable((Double) values.get("min_price"));
        Optional<Double> maxPrice = Optional.ofNullable((Double) values.get("max_price"));
        if (minPrice.isPresent() && maxPrice.isPresent() && minPrice.get() > maxPrice.get()) {
            return DataResult.error(() -> "min_price (" + minPrice.get() + ") must be no more than max_price (" + maxPrice.get() + ")");
        }

        return DataResult.success(new CatalogEntry(item, itemId, (Integer) values.get("base_price"), markup,
                (Boolean) values.getOrDefault("can_sell", MarketSettings.canSell()),
                (Boolean) values.getOrDefault("can_buy", MarketSettings.canBuy()),
                (Double) values.getOrDefault("sell_fee", MarketSettings.sellFee()),
                (Boolean) values.getOrDefault("dynamic", MarketSettings.dynamic()),
                minBuyMarkup,
                new Overrides(Optional.ofNullable((Double) values.get("sell_impact")), Optional.ofNullable((Double) values.get("buy_impact")),
                        Optional.ofNullable((Double) values.get("recovery")), Optional.ofNullable((Double) values.get("floor")),
                        Optional.ofNullable((Double) values.get("ceiling"))),
                stock, itemClass, pricing.result().orElseThrow(), minPrice, maxPrice));
    }

    /**
     * A {@code pricing} object checked against its provider: only its settings, of the right kind and in range, and
     * whatever the provider checks itself. A name in the market's namespace that isn't one of its providers is a
     * mistake and refused; another mod's provider that isn't installed is kept as written (its settings unchecked), and
     * the engine prices the item with the server's default provider until it is ({@link PricingEngine#providerFor}).
     */
    static DataResult<PricingSpec> pricing(JsonObject json) {
        String name = json.get("provider").getAsString();
        Optional<ResourceLocation> id = Providers.parseId(name);
        if (id.isEmpty()) {
            return DataResult.error(() -> "pricing names \"" + name + "\", which isn't a valid provider ID");
        }
        Optional<PricingProvider> provider = Providers.get(id.get());
        JsonObject params = new JsonObject();
        json.entrySet().stream().filter(field -> !field.getKey().equals("provider"))
                .forEach(field -> params.add(field.getKey(), field.getValue().deepCopy()));
        if (provider.isEmpty()) {
            if (id.get().getNamespace().equals(variableeconomy.market.MarketModule.MOD_ID)) {
                return DataResult.error(() -> "pricing names an unknown provider \"" + name + "\" (known: "
                        + String.join(", ", Providers.all().keySet().stream().map(Providers::shortName).toList()) + ")");
            }
            return DataResult.success(new PricingSpec(id.get(), params));
        }
        List<ProviderParam> takes = provider.get().info().params();
        for (Map.Entry<String, JsonElement> field : params.entrySet()) {
            Optional<ProviderParam> param = takes.stream().filter(p -> p.name().equals(field.getKey())).findFirst();
            if (param.isEmpty()) {
                String names = takes.stream().map(ProviderParam::name).reduce((a, b) -> a + ", " + b).orElse("none");
                return DataResult.error(() -> "pricing: " + Providers.shortName(provider.get().id()) + " has no setting \""
                        + field.getKey() + "\" (it takes: " + names + ")");
            }
            JsonElement value = field.getValue();
            if (param.get().kind() == ProviderParam.Kind.TEXT) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                    return DataResult.error(() -> "pricing: " + param.get().name() + " must be a text, got " + value);
                }
            } else if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                    || !(value.getAsDouble() >= param.get().min() && value.getAsDouble() <= param.get().max())) {
                return DataResult.error(() -> "pricing: " + param.get().name() + " must be a number from "
                        + Fields.plain(param.get().min()) + " to " + Fields.plain(param.get().max()) + ", got " + value);
            }
        }
        List<String> problems;
        try {
            problems = provider.get().validate(params.deepCopy());
        } catch (RuntimeException e) {
            problems = List.of("its provider's check failed: " + e);
        }
        if (!problems.isEmpty()) {
            String why = String.join("; ", problems);
            return DataResult.error(() -> "pricing: " + why);
        }
        return DataResult.success(new PricingSpec(provider.get().id(), params));
    }

    /**
     * The rules between stock fields, checked only where the policy uses them, so changing the policy never makes an
     * entry fail. Each message starts with the field at fault, then names {@code max_stock}.
     */
    static Optional<String> stockProblem(StockRules stock) {
        if (stock.unlimited() || stock.maxStock().isEmpty()) {
            return Optional.empty();
        }
        long max = stock.maxStock().getAsLong();
        if (stock.policy() == StockPolicy.FINITE && stock.minStock() > max) {
            return Optional.of("min_stock (" + stock.minStock() + ") must be no more than max_stock (" + max + ")");
        }
        if (stock.policy() == StockPolicy.FINITE && stock.targetStock().isPresent() && stock.targetStock().getAsLong() > max) {
            return Optional.of("target_stock (" + stock.targetStock().getAsLong() + ") must be no more than max_stock (" + max + ")");
        }
        if (stock.startStock() > max) {
            return Optional.of("start_stock (" + stock.startStock() + ") must be no more than max_stock (" + max + ")");
        }
        return Optional.empty();
    }

    /**
     * A stack can be sold only if it is a plain copy: the item's default components, apart from those the server config
     * ignores ({@link variableeconomy.core.api.CoreApi#isPlain}).
     */
    public boolean matches(ItemStack stack) {
        return CoreApi.isPlain(stack, item);
    }
}
