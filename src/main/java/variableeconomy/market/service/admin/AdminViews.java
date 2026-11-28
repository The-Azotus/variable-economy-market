package variableeconomy.market.service.admin;

import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * What {@link MarketAdmin} answers with: plain data, never chat text, so the admin commands and a future admin screen
 * show the same thing. Each record's {@code describe}/{@code summary} gives the text the commands print.
 */
public final class AdminViews {
    private AdminViews() {
    }

    /**
     * The outcome of an admin action.
     *
     * @param ok       whether it was done; a refusal changed nothing
     * @param message  what was done, or why it was refused
     * @param warnings things worth knowing about a change that was done
     */
    public record AdminResult(boolean ok, String message, List<String> warnings) {
        public static AdminResult done(String message, String... warnings) {
            return new AdminResult(true, message, List.of(warnings));
        }

        public static AdminResult refused(String message) {
            return new AdminResult(false, message, List.of());
        }
    }

    // ---- Server config ----------------------------------------------------------------------------------------

    /**
     * One server config option.
     *
     * @param key     its key, such as {@code pricing.floor}
     * @param value   the value now, as {@code config set} takes it
     * @param def     the default, the same way
     * @param allowed the range, the choices or the form it takes
     * @param comment the option's comment in the file
     */
    public record ConfigOption(String key, String value, String def, boolean changed, String allowed, String comment) {
    }

    // ---- Items ------------------------------------------------------------------------------------------------

    /** A lower layer's value that the shown one overrides. */
    public record Overridden(String value, String layer) {
    }

    /**
     * One catalog field of a listed item: its value, the layer it comes from (a file, a tag rule, an item edit, the
     * item's class, the server config or the built-in default) and the lower layers' values it overrides, highest first.
     */
    public record FieldView(String field, String value, String layer, List<Overridden> overrides) {
        /** {@code markup = 0.75 [item edit; overrides 0.5 from file a:ores defaults]}. */
        public String describe() {
            StringBuilder line = new StringBuilder("%s = %s [%s".formatted(field, value, layer));
            for (int i = 0; i < overrides.size(); i++) {
                line.append(i == 0 ? "; overrides " : ", then ").append(overrides.get(i).value()).append(" from ")
                        .append(overrides.get(i).layer());
            }
            return line.append(']').toString();
        }
    }

    /**
     * Everything about an item's place in the catalog. For a listed item {@code fields} and {@code stock}; for an
     * unlisted one what each layer says ({@code fileEntry}, {@code tagRules}, {@code itemEdits}).
     *
     * @param problem an admin edit for the item that couldn't be applied
     */
    public record ItemView(ResourceLocation item, boolean listed, List<FieldView> fields, Optional<StockView> stock,
                           Optional<String> fileEntry, List<String> tagRules, Optional<JsonObject> itemEdits,
                           Optional<String> problem) {
    }

    // ---- Classes ----------------------------------------------------------------------------------------------

    /**
     * One value a class sets.
     *
     * @param inGame    set in game rather than by the class file
     * @param fileValue the file's value an in-game one replaces
     */
    public record ClassField(String field, String value, boolean inGame, Optional<String> fileValue) {
        public String describe() {
            String from = inGame ? fileValue.map(f -> "in game; overrides " + f + " from the file").orElse("in game") : "file";
            return "%s = %s [%s]".formatted(field, value, from);
        }
    }

    /** An item class: where it comes from, how many listed items use it, its values and its old names. */
    public record ClassView(ResourceLocation id, String name, ItemClasses.Origin origin, int members, String description,
                            List<ClassField> fields, List<String> oldNames) {
        public String heading() {
            return "%s (%s, %d listed)%s".formatted(name, switch (origin) {
                case FILE -> "from its class file";
                case EDITED_IN_GAME -> "class file with in-game edits";
                case CREATED_IN_GAME -> "made in game";
            }, members, description.isEmpty() ? "" : " - " + description);
        }
    }

    // ---- Stock ------------------------------------------------------------------------------------------------

    /**
     * A listed item's stock and stock settings.
     *
     * @param policyFrom      the layer that set its policy
     * @param stock           the stored stock (kept, but unused, while the item is unlimited)
     * @param minStock        the reserve players can't buy, in effect (0 unless finite)
     * @param available       what players can buy; empty when unlimited
     * @param room            what the market still takes before {@code max_stock}; empty for no limit
     * @param ticksToRestock  game ticks to the next restocking step, or -1 if it doesn't restock
     * @param bought          units bought in the last 4 hours
     * @param sold            units sold in the last 4 hours
     */
    public record StockView(ResourceLocation item, StockPolicy policy, String policyFrom, long stock, long minStock,
                            OptionalLong maxStock, OptionalLong targetStock, long restock, Overflow overflow,
                            OptionalLong available, OptionalLong room, long ticksToRestock, long bought, long sold) {
        public boolean unlimited() {
            return policy == StockPolicy.UNLIMITED;
        }

        public boolean restocks() {
            return ticksToRestock >= 0;
        }

        /** {@code Stock: 12 (finite; 10 for sale above min_stock 2; max_stock 64, overflow refuse)}. */
        public String summary() {
            if (unlimited()) {
                return "Stock: unlimited (stored %d, used if it stops being unlimited)".formatted(stock);
            }
            List<String> notes = new ArrayList<>();
            notes.add(policy.id());
            if (minStock > 0) {
                notes.add("%d for sale above min_stock %d".formatted(available.orElse(0), minStock));
            }
            maxStock.ifPresent(max -> notes.add(stock > max
                    ? "above max_stock %d".formatted(max)
                    : "max_stock %d, overflow %s".formatted(max, overflow.id())));
            if (restocks()) {
                notes.add("restocks %d per step up to %d".formatted(restock, targetStock.getAsLong()));
            }
            return "Stock: %d (%s)".formatted(stock, String.join("; ", notes));
        }
    }

    /** Which items {@code /market admin stocks} lists. */
    public enum StockFilter {
        /** Nothing in stock. */
        EMPTY,
        /** Below {@code min_stock}, or under a tenth of {@code target_stock}. */
        LOW,
        /** At or above {@code max_stock}. */
        FULL
    }

    // ---- Pricing ----------------------------------------------------------------------------------------------

    /**
     * The inputs the engine gave the provider.
     *
     * @param stock empty when unlimited
     */
    public record PricingInputs(int basePrice, double markup, double sellFee, double floor, double ceiling, OptionalLong stock,
                                StockPolicy policy, long boughtLastHour, long soldLastHour) {
    }

    /**
     * What the provider answered and what the engine made of it.
     *
     * @param raw            the provider's answer before any check
     * @param pays           the payout with fees, before checks (for a reference price)
     * @param charges        the charge with fees, before checks
     * @param applied        each check that changed the answer
     * @param unitPays       the next unit's payout, exact
     * @param unitCharges    the next unit's charge, exact
     * @param index          the price index, 1.0 at normal
     * @param lowestCharge   the lowest charge add-ons may rely on; empty when not for sale
     * @param quantity       the quantity the totals are for; 0 for none
     * @param sellTotal      selling {@code quantity}: the payout, or empty if too large
     * @param buyTotal       buying {@code quantity}: the cost, or empty if too large
     */
    public record PricingAnswer(UnitPrices raw, BigDecimal pays, BigDecimal charges, List<String> applied, BigDecimal unitPays,
                                BigDecimal unitCharges, double index, Optional<BigDecimal> lowestCharge, int quantity,
                                Optional<Long> sellTotal, Optional<Long> buyTotal) {
    }

    /**
     * How an item is priced, step by step.
     *
     * @param dynamic         false for an item whose price never moves
     * @param provider        the provider in use
     * @param layer           the layer that chose the provider
     * @param missingProvider the provider the item names that isn't installed (so a fallback is in use)
     * @param settings        the provider's settings, when the item's own provider is in use
     * @param readFailure     why the item's pricing state couldn't be read; nothing below is then known
     * @param ticksSinceUpdate game ticks since the state was last written, or -1 at rest
     * @param priceFailure    why the provider's answer failed (trades are refused)
     */
    public record PricingReport(ResourceLocation item, boolean dynamic, ResourceLocation provider, String layer,
                                Optional<ResourceLocation> missingProvider, Optional<JsonObject> settings,
                                Optional<String> readFailure, ProviderState state, long ticksSinceUpdate,
                                Optional<PricingInputs> inputs, Optional<PricingAnswer> answer, Optional<String> priceFailure) {
    }

    // ---- Reload and export ------------------------------------------------------------------------------------

    /**
     * What a catalog reload changed, against the catalog before it.
     *
     * @param first    the first load since the server started (nothing to compare with)
     * @param skipped  entries and files left out (see {@code diagnose})
     * @param unpriced entries left out for a {@code base_price} of 0 or below
     */
    public record ReloadSummary(boolean first, int listed, List<ResourceLocation> added, List<ResourceLocation> removed,
                                List<ResourceLocation> priceChanged, List<ResourceLocation> providerChanged,
                                List<ResourceLocation> policyChanged, int skipped, int unpriced) {
        public static final ReloadSummary NONE = new ReloadSummary(true, 0, List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0);

        public boolean changedAnything() {
            return !added.isEmpty() || !removed.isEmpty() || !priceChanged.isEmpty() || !providerChanged.isEmpty()
                    || !policyChanged.isEmpty();
        }

        /** One line per kind of change, each naming up to five items. */
        public List<String> describe() {
            List<String> lines = new ArrayList<>();
            add(lines, "Newly listed", added);
            add(lines, "No longer listed", removed);
            add(lines, "Base price changed", priceChanged);
            add(lines, "Pricing provider changed", providerChanged);
            add(lines, "Stock policy changed", policyChanged);
            if (!changedAnything()) {
                lines.add("No listed item changed");
            }
            if (skipped > 0 || unpriced > 0) {
                lines.add("Left out: %d entries or files with problems, %d with no price; see /market admin diagnose"
                        .formatted(skipped, unpriced));
            }
            return lines;
        }

        private static void add(List<String> lines, String label, List<ResourceLocation> items) {
            if (!items.isEmpty()) {
                String names = String.join(", ", items.stream().limit(5).map(ResourceLocation::toString).toList());
                lines.add("%s: %d (%s%s)".formatted(label, items.size(), names, items.size() > 5 ? ", …" : ""));
            }
        }
    }

    /**
     * What {@code export config} wrote.
     *
     * @param folder      the export's folder
     * @param classes     the classes written
     * @param items       how many items {@code world_edits.json} holds
     * @param notExported in-game changes a file can't hold, each with why
     */
    public record ConfigExportResult(Path folder, List<ResourceLocation> classes, int items, List<String> notExported) {
    }
}
