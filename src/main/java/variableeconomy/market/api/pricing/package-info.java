/**
 * The pricing provider API: how another mod adds a way of pricing market items. Implement
 * {@link variableeconomy.market.api.pricing.PricingProvider}, describe it with
 * {@link variableeconomy.market.api.pricing.ProviderInfo}, and register it in
 * {@link variableeconomy.market.api.pricing.RegisterPricingProvidersEvent}. Admins then name it in the catalog's
 * {@code pricing} field. The add-on guide ({@code docs/api.md}) has a complete example.
 * <p>
 * <b>Versioning.</b> {@link variableeconomy.market.api.pricing.PricingApi#VERSION} is the contract's version; a provider
 * says which it was built against, and the market refuses one built against a newer version than its own.
 * <p>
 * <b>Stability.</b> Experimental until 1.0, like the rest of the market's API: every change is listed in the add-on
 * guide's changelog, and a change that breaks providers raises the version.
 */
@ApiStatus.Experimental
package variableeconomy.market.api.pricing;

import org.jetbrains.annotations.ApiStatus;
