package variableeconomy.market.catalog;

import variableeconomy.market.MarketModule;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.data.MarketOverrides;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Item classes: named sets of catalog defaults, so groups of items share pricing and stock behaviour (rare items
 * volatile and slow to recover, common ones stable). They're loaded from {@code data/<namespace>/market_classes/<name>.json}
 * and changed in game by admins ({@link MarketOverrides.ClassEdit}). An entry names its class with
 * {@code "class": "rare_resource"}; the class supplies only the fields no layer of the catalog sets, so precedence is
 * server config < class < file defaults < entry < tag rules < admin edits. A name without a namespace means
 * {@code variable_economy:}. As with any datapack file, a higher-priority pack replaces a whole class file; an in-game
 * edit changes only the fields it sets.
 * <p>
 * A renamed class leaves an alias, so files naming the old name still find it. Items naming a deleted class load as
 * if they named none.
 */
public final class ItemClasses {
    /** The class file field holding its description. */
    public static final String DESCRIPTION = "description";

    /** Where a class comes from. */
    public enum Origin { FILE, EDITED_IN_GAME, CREATED_IN_GAME }

    /**
     * @param values      the catalog fields the class sets
     * @param description optional text for admins
     */
    public record ItemClass(ResourceLocation id, JsonObject values, String description, Origin origin) {
        public ItemClass(ResourceLocation id, JsonObject values, String description) {
            this(id, values, description, Origin.FILE);
        }

        /** A copy of the values, so callers can't change the class. */
        @Override
        public JsonObject values() {
            return values.deepCopy();
        }

        public boolean sets(String field) {
            return values.has(field);
        }
    }

    /** Classes as loaded, sorted by ID, with what went wrong. */
    public record Loaded(Map<ResourceLocation, ItemClass> classes, List<MarketCatalog.Problem> problems) {
        public static final Loaded EMPTY = new Loaded(Map.of(), List.of());
    }

    /** The classes in use: the files with the in-game edits applied, the aliases, and the deleted IDs. */
    private record State(Loaded files, Loaded classes, Map<ResourceLocation, ResourceLocation> aliases, Set<ResourceLocation> deleted) {
        static final State EMPTY = new State(Loaded.EMPTY, Loaded.EMPTY, Map.of(), Set.of());
    }

    private static volatile State current = State.EMPTY;

    private ItemClasses() {
    }

    public static Map<ResourceLocation, ItemClass> all() {
        return current.classes().classes();
    }

    public static Optional<ItemClass> get(ResourceLocation id) {
        return Optional.ofNullable(current.classes().classes().get(id));
    }

    /** The class as its file has it, before in-game edits. */
    public static Optional<ItemClass> fromFile(ResourceLocation id) {
        return Optional.ofNullable(current.files().classes().get(id));
    }

    /** Renamed classes: old ID to new ID. */
    public static Map<ResourceLocation, ResourceLocation> aliases() {
        return current.aliases();
    }

    /** Classes deleted in game. */
    public static Set<ResourceLocation> deleted() {
        return current.deleted();
    }

    static Loaded loaded() {
        return current.classes();
    }

    /** Makes these the classes entries are decoded against, with no in-game edits. Call before loading the catalog files. */
    static void use(Loaded classes) {
        current = new State(classes, classes, Map.of(), Set.of());
    }

    /** Makes these the classes, with the in-game edits applied. Returns what went wrong applying the edits. */
    static List<MarketCatalog.Problem> use(Loaded files, Map<ResourceLocation, MarketOverrides.ClassEdit> edits,
                                           Map<ResourceLocation, ResourceLocation> aliases) {
        // Classes must exist before entries can be checked against them; edits are checked one class at a time.
        Map<ResourceLocation, ItemClass> classes = new TreeMap<>(files.classes());
        Set<ResourceLocation> deleted = new LinkedHashSet<>();
        List<MarketCatalog.Problem> problems = new ArrayList<>(files.problems());
        edits.forEach((id, edit) -> {
            if (edit.deleted()) {
                classes.remove(id);
                deleted.add(id);
                return;
            }
            ItemClass file = files.classes().get(id);
            if (file == null && !edit.created()) {
                problem(problems, false, "Market class %s: edited in game, but its class file is gone; edits ignored".formatted(id));
                return;
            }
            JsonObject values = file == null ? new JsonObject() : file.values();
            edit.values().entrySet().forEach(field -> values.add(field.getKey(), field.getValue().deepCopy()));
            Fields.normalise(values, warning -> { });
            Optional<String> bad = check(values);
            if (bad.isPresent()) {
                problem(problems, true, "Market class %s: in-game edits %s; %s".formatted(id, bad.get(),
                        file == null ? "class skipped" : "the class file's values are used"));
                return;
            }
            String description = edit.description() != null ? edit.description() : file == null ? "" : file.description();
            classes.put(id, new ItemClass(id, values, description, file == null ? Origin.CREATED_IN_GAME : Origin.EDITED_IN_GAME));
        });
        current = new State(files, new Loaded(Collections.unmodifiableMap(new LinkedHashMap<>(classes)), List.copyOf(problems)),
                Map.copyOf(aliases), Set.copyOf(deleted));
        return problems.subList(files.problems().size(), problems.size());
    }

    /** {@code rare_resource} → {@code variable_economy:rare_resource}; empty if it isn't a valid ID. */
    public static Optional<ResourceLocation> parseId(String text) {
        String full = text.indexOf(':') < 0 ? MarketModule.DATA_NAMESPACE + ":" + text : text;
        return Optional.ofNullable(ResourceLocation.tryParse(full));
    }

    /** The name to show or write for a class: {@code rare_resource} for this mod's own, the full ID otherwise. */
    public static String shortName(ResourceLocation id) {
        return id.getNamespace().equals(MarketModule.DATA_NAMESPACE) ? id.getPath() : id.toString();
    }

    /** An ID with its aliases followed: what a renamed class is called now. */
    public static ResourceLocation resolve(ResourceLocation id) {
        ResourceLocation at = id;
        for (int i = 0; i < 16 && current.aliases().containsKey(at); i++) {
            at = current.aliases().get(at);
        }
        return at;
    }

    /**
     * The class a catalog entry's {@code class} field names, or why it can't be used. Empty for a class deleted in
     * game: the entry then loads as if it named none.
     */
    static DataResult<Optional<ItemClass>> lookup(JsonElement name) {
        if (!name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) {
            return DataResult.error(() -> "class must be a name like \"rare_resource\", got " + name);
        }
        String text = name.getAsString();
        Optional<ResourceLocation> id = parseId(text);
        if (id.isEmpty()) {
            return DataResult.error(() -> "\"" + text + "\" is not a valid class name");
        }
        ResourceLocation resolved = resolve(id.get());
        if (current.deleted().contains(resolved)) {
            return DataResult.success(Optional.empty());
        }
        ItemClass found = current.classes().classes().get(resolved);
        return found != null ? DataResult.success(Optional.of(found)) : DataResult.error(() -> "unknown class " + resolved);
    }

    /** The server config's {@code default_class}, if it's set and names a class in use. */
    static Optional<ItemClass> defaultClass() {
        String name = MarketSettings.defaultClass();
        if (name.isEmpty()) {
            return Optional.empty();
        }
        return parseId(name).map(ItemClasses::resolve).map(id -> current.classes().classes().get(id));
    }

    /**
     * Turns class files into classes, checking each one's values with the catalog's own rules. A bad class is left
     * out (entries naming it are then skipped as naming an unknown class); unknown fields are ignored with a warning.
     * Pure apart from logging.
     */
    public static Loaded parse(Map<ResourceLocation, JsonElement> files) {
        Map<ResourceLocation, ItemClass> classes = new TreeMap<>();
        List<MarketCatalog.Problem> problems = new ArrayList<>();
        List<String> fields = Fields.classFields();
        for (Map.Entry<ResourceLocation, JsonElement> file : files.entrySet()) {
            ResourceLocation id = file.getKey();
            if (!(file.getValue() instanceof JsonObject obj)) {
                problem(problems, true, "Market class %s must be an object; skipped".formatted(id));
                continue;
            }
            JsonObject values = new JsonObject();
            String description = "";
            for (Map.Entry<String, JsonElement> field : obj.entrySet()) {
                if (field.getKey().equals(DESCRIPTION)) {
                    description = field.getValue().isJsonPrimitive() ? field.getValue().getAsString() : field.getValue().toString();
                } else if (fields.contains(field.getKey())) {
                    values.add(field.getKey(), field.getValue().deepCopy());
                } else {
                    problem(problems, false, "Market class %s: unknown field \"%s\" ignored%s".formatted(id, field.getKey(),
                            field.getKey().equals("base_price") || field.getKey().equals("item") || field.getKey().equals("class")
                                    ? " (it's set per item, not per class)" : ""));
                }
            }
            Fields.normalise(values, warning -> problem(problems, false, "Market class %s: %s".formatted(id, warning)));
            Optional<String> bad = check(values);
            if (bad.isPresent()) {
                problem(problems, true, "Market class %s: %s; skipped".formatted(id, bad.get()));
                continue;
            }
            classes.put(id, new ItemClass(id, values, description));
        }
        return new Loaded(Collections.unmodifiableMap(new LinkedHashMap<>(classes)), List.copyOf(problems));
    }

    /** Checks class values the way an entry using only this class would be checked; the problem, or empty. */
    public static Optional<String> check(JsonObject values) {
        JsonObject probe = values.deepCopy();
        probe.addProperty("item", "minecraft:stone");
        probe.addProperty("base_price", 1);
        DataResult<CatalogEntry> check = MarketCatalog.decodeWithoutClass(probe, Optional.empty());
        return check.error().map(DataResult.Error::message);
    }

    private static void problem(List<MarketCatalog.Problem> problems, boolean skipped, String message) {
        MarketModule.LOGGER.warn(message);
        problems.add(new MarketCatalog.Problem(skipped, message));
    }
}
