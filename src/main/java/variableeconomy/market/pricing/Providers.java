package variableeconomy.market.pricing;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.MarketModule;
import variableeconomy.market.pricing.providers.FixedProvider;
import variableeconomy.market.pricing.providers.PriceFactorProvider;
import variableeconomy.market.pricing.providers.StockBasedProvider;
import variableeconomy.market.pricing.providers.SupplyDemandProvider;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The pricing providers the catalog can name, by ID. The market's own are always there. */
public final class Providers {
    public static final PricingProvider FIXED = new FixedProvider();
    public static final PricingProvider PRICE_FACTOR = new PriceFactorProvider();
    public static final PricingProvider STOCK_BASED = new StockBasedProvider();
    public static final PricingProvider SUPPLY_DEMAND = new SupplyDemandProvider();
    private static final Set<PricingProvider> BUILT_IN = Set.of(FIXED, PRICE_FACTOR, STOCK_BASED, SUPPLY_DEMAND);

    private static final Map<ResourceLocation, PricingProvider> PROVIDERS = new LinkedHashMap<>();

    static {
        BUILT_IN.stream().sorted(java.util.Comparator.comparing(p -> p.id().getPath())).forEach(p -> PROVIDERS.put(p.id(), p));
    }

    private Providers() {
    }

    /** An ID in the market's namespace, for its own providers. */
    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MarketModule.MOD_ID, path);
    }

    public static synchronized Optional<PricingProvider> get(ResourceLocation id) {
        return Optional.ofNullable(PROVIDERS.get(id));
    }

    public static synchronized Map<ResourceLocation, PricingProvider> all() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(PROVIDERS));
    }

    public static boolean isBuiltIn(PricingProvider provider) {
        return BUILT_IN.contains(provider);
    }

    /** {@code stock_based} → the market's {@code stock_based}; empty if it isn't a valid ID. */
    public static Optional<ResourceLocation> parseId(String text) {
        String full = text.indexOf(':') < 0 ? MarketModule.MOD_ID + ":" + text : text;
        return Optional.ofNullable(ResourceLocation.tryParse(full));
    }

    /** The name to show or write: {@code stock_based} for the market's own, the full ID otherwise. */
    public static String shortName(ResourceLocation id) {
        return id.getNamespace().equals(MarketModule.MOD_ID) ? id.getPath() : id.toString();
    }

    /** Adds a provider. Refused (false) if its ID is taken. */
    public static synchronized boolean register(PricingProvider provider) {
        return PROVIDERS.putIfAbsent(provider.id(), provider) == null;
    }

    /** Removes a provider that isn't one of the market's own; for tests. */
    public static synchronized void unregister(ResourceLocation id) {
        PricingProvider provider = PROVIDERS.get(id);
        if (provider != null && !isBuiltIn(provider)) {
            PROVIDERS.remove(id);
        }
    }
}
