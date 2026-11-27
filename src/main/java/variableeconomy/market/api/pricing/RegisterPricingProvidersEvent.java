package variableeconomy.market.api.pricing;

import net.neoforged.bus.api.Event;
import net.neoforged.fml.event.IModBusEvent;

import java.util.function.Predicate;

/**
 * Fired once on the mod event bus during common setup: register your {@link PricingProvider}s here. It is the only way
 * to add one. The market is optional, so add the listener only when {@code ModList.get().isLoaded("variable_economy_market")},
 * from a class that loads only then.
 * <pre>{@code
 * modBus.addListener(RegisterPricingProvidersEvent.class, event -> event.register(new MyProvider()));
 * }</pre>
 */
public final class RegisterPricingProvidersEvent extends Event implements IModBusEvent {
    private final Predicate<PricingProvider> registry;

    /**
     * Made by the market.
     *
     * @param registry what registers a provider and says whether it was accepted
     */
    public RegisterPricingProvidersEvent(Predicate<PricingProvider> registry) {
        this.registry = registry;
    }

    /**
     * Registers a provider. Refused, with a line in the server log saying why, when its ID is already taken, when it
     * uses the market's namespace ({@code variable_economy_market}), when it was built against a newer
     * {@link PricingApi#VERSION} than this market's, or when its settings are malformed (a blank or repeated name, or
     * a number whose range or default doesn't hold).
     *
     * @param provider the provider
     * @return whether it was registered
     */
    public boolean register(PricingProvider provider) {
        return registry.test(provider);
    }
}
