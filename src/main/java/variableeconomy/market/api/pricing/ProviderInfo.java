package variableeconomy.market.api.pricing;

import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Objects;

/**
 * What a {@link PricingProvider} is, for registration, the catalog's checks and admin commands.
 *
 * @param id            its ID, in its own mod's namespace; what the catalog's {@code pricing} names
 * @param name          a short name for admins
 * @param description   one sentence on how it prices
 * @param apiVersion    the {@link PricingApi#VERSION} it was built against: write {@code PricingApi.VERSION} in your
 *                      own code, so the number compiled into your mod is the one you built with
 * @param params        the settings it takes in an item's {@code pricing} object; any other is refused
 * @param readsStock    whether its prices depend on the item's stock
 * @param readsActivity whether its prices depend on recent trading ({@link PricingContext#history()})
 */
public record ProviderInfo(ResourceLocation id, String name, String description, int apiVersion, List<ProviderParam> params,
                           boolean readsStock, boolean readsActivity) {
    /**
     * Checks nothing is missing.
     *
     * @param id            its ID
     * @param name          a short name
     * @param description   how it prices
     * @param apiVersion    the API version it was built against
     * @param params        the settings it takes
     * @param readsStock    whether its prices depend on the stock
     * @param readsActivity whether its prices depend on recent trading
     */
    public ProviderInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        params = List.copyOf(params);
    }

    /**
     * A provider with no settings that reads neither the stock nor recent trading.
     *
     * @param id          its ID
     * @param name        a short name
     * @param description how it prices
     * @param apiVersion  {@code PricingApi.VERSION}, as compiled into your mod
     * @return the description
     */
    public static ProviderInfo of(ResourceLocation id, String name, String description, int apiVersion) {
        return new ProviderInfo(id, name, description, apiVersion, List.of(), false, false);
    }

    /**
     * A copy with these settings.
     *
     * @param settings the settings it takes
     * @return the copy
     */
    public ProviderInfo withParams(ProviderParam... settings) {
        return new ProviderInfo(id, name, description, apiVersion, List.of(settings), readsStock, readsActivity);
    }

    /**
     * A copy that says its prices depend on the stock.
     *
     * @return the copy
     */
    public ProviderInfo readingStock() {
        return new ProviderInfo(id, name, description, apiVersion, params, true, readsActivity);
    }

    /**
     * A copy that says its prices depend on recent trading.
     *
     * @return the copy
     */
    public ProviderInfo readingActivity() {
        return new ProviderInfo(id, name, description, apiVersion, params, readsStock, true);
    }
}
