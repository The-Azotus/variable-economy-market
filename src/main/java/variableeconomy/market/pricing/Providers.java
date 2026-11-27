package variableeconomy.market.pricing;

import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.pricing.providers.ExpressionProvider;
import variableeconomy.market.pricing.providers.FixedProvider;
import variableeconomy.market.pricing.providers.PriceFactorProvider;
import variableeconomy.market.pricing.providers.StockBasedProvider;
import variableeconomy.market.pricing.providers.SupplyDemandProvider;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The pricing providers the catalog can name, by ID. The market's own are always there; other mods add theirs through
 * {@link variableeconomy.market.api.pricing.RegisterPricingProvidersEvent}, checked by {@link #accept}.
 */
public final class Providers {
    public static final PricingProvider FIXED = new FixedProvider();
    public static final PricingProvider PRICE_FACTOR = new PriceFactorProvider();
    public static final PricingProvider STOCK_BASED = new StockBasedProvider();
    public static final PricingProvider SUPPLY_DEMAND = new SupplyDemandProvider();
    public static final PricingProvider EXPRESSION = new ExpressionProvider();
    /** The market's own providers whose round trips are proven not to pay; formulas aren't. */
    private static final Set<PricingProvider> PROVEN = Set.of(FIXED, PRICE_FACTOR, STOCK_BASED, SUPPLY_DEMAND);
    private static final Set<PricingProvider> BUILT_IN = Set.of(FIXED, PRICE_FACTOR, STOCK_BASED, SUPPLY_DEMAND, EXPRESSION);

    private static final Map<ResourceLocation, PricingProvider> PROVIDERS = new LinkedHashMap<>();

    static {
        BUILT_IN.stream().sorted(java.util.Comparator.comparing(p -> p.id().getPath())).forEach(p -> PROVIDERS.put(p.id(), p));
    }

    /** Fires the registration event once, so other mods add their providers. Called during common setup. */
    public static void fireRegistration() {
        net.neoforged.fml.ModLoader.postEvent(new variableeconomy.market.api.pricing.RegisterPricingProvidersEvent(Providers::accept));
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

    /** Whether round trips on it are proven not to pay, so the market needn't simulate them. */
    public static boolean isProven(PricingProvider provider) {
        return PROVEN.contains(provider);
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

    /** Adds a provider without the checks another mod's gets; for tests. Refused (false) if its ID is taken. */
    public static synchronized boolean register(PricingProvider provider) {
        return PROVIDERS.putIfAbsent(provider.id(), provider) == null;
    }

    /**
     * Registers another mod's provider, refusing it with a log line when its ID is taken or in the market's namespace,
     * it was built against a newer API version than this market's, or its description or settings are malformed.
     */
    public static synchronized boolean accept(PricingProvider provider) {
        Optional<String> problem = problem(provider);
        if (problem.isPresent()) {
            MarketModule.LOGGER.error("Pricing provider {} was not registered: {}", describe(provider), problem.get());
            return false;
        }
        PROVIDERS.put(provider.id(), provider);
        MarketModule.LOGGER.info("Registered pricing provider {} ({})", provider.id(), provider.info().name());
        return true;
    }

    /** Why a provider can't be registered, or empty. */
    public static synchronized Optional<String> problem(PricingProvider provider) {
        ProviderInfo info;
        try {
            info = provider.info();
        } catch (RuntimeException e) {
            return Optional.of("its info() failed: " + e);
        }
        if (info == null || info.id() == null) {
            return Optional.of("it has no ID");
        }
        if (info.id().getNamespace().equals(MarketModule.MOD_ID)) {
            return Optional.of("its ID is in the market's own namespace");
        }
        if (PROVIDERS.containsKey(info.id())) {
            return Optional.of("the ID " + info.id() + " is already taken");
        }
        if (info.apiVersion() > PricingApi.VERSION) {
            return Optional.of("it was built for pricing API version " + info.apiVersion() + ", newer than this market's ("
                    + PricingApi.VERSION + "); update the market");
        }
        if (info.apiVersion() < 1) {
            return Optional.of("its API version " + info.apiVersion() + " isn't one (write PricingApi.VERSION)");
        }
        Set<String> names = new java.util.HashSet<>();
        for (ProviderParam param : info.params()) {
            if (param == null || param.name().isBlank() || param.name().equals("provider") || !names.add(param.name())) {
                return Optional.of("a setting's name is blank, repeated or \"provider\"");
            }
            if (param.kind() == ProviderParam.Kind.NUMBER && (!(param.min() <= param.max())
                    || (!Double.isNaN(param.fallback()) && !(param.fallback() >= param.min() && param.fallback() <= param.max())))) {
                return Optional.of("the setting " + param.name() + " has a range or default that doesn't hold");
            }
        }
        return Optional.empty();
    }

    private static String describe(PricingProvider provider) {
        try {
            return String.valueOf(provider.info().id());
        } catch (RuntimeException e) {
            return provider.getClass().getName();
        }
    }

    /** Removes a provider that isn't one of the market's own; for tests. */
    public static synchronized void unregister(ResourceLocation id) {
        PricingProvider provider = PROVIDERS.get(id);
        if (provider != null && !isBuiltIn(provider)) {
            PROVIDERS.remove(id);
        }
    }
}
