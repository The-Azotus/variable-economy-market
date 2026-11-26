package variableeconomy.market.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Catalog edits made in game with admin commands, saved with the world. They sit on top of the catalog files:
 * files, then tag rules (in the order they were first created), then per-item edits, so pricing one item by hand
 * always beats a tag rule. Each edit is a partial catalog entry in JSON, plus {@code "removed": true} to take items
 * off the market. Item classes changed in game are kept here too ({@link ClassEdit}), with renamed classes as aliases.
 * Editing never touches stock or price factors.
 */
public final class MarketOverrides extends SavedData {
    public static final String ID = "variable_economy_overrides";
    public static final String REMOVED = "removed";
    /** 2 added item class edits and aliases. */
    private static final int FORMAT_VERSION = 2;
    private static final SavedData.Factory<MarketOverrides> FACTORY =
            new SavedData.Factory<>(MarketOverrides::new, MarketOverrides::fromTag, null);

    /** A live tag rule: applies to every item in the tag each time the catalog is built. */
    public record TagRule(ResourceLocation tag, JsonObject patch) {
    }

    /**
     * An item class changed in game, laid field by field over the class file of the same ID (if there is one).
     *
     * @param values      the fields set in game
     * @param description set in game, or null to keep the file's
     * @param created     made in game: it needs no class file
     * @param deleted     the class is gone: items naming it load as if they named none
     */
    public record ClassEdit(JsonObject values, String description, boolean created, boolean deleted) {
        public ClassEdit copy() {
            return new ClassEdit(values.deepCopy(), description, created, deleted);
        }

        public JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.add("values", values.deepCopy());
            if (description != null) {
                json.addProperty("description", description);
            }
            json.addProperty("created", created);
            json.addProperty("deleted", deleted);
            return json;
        }

        public static ClassEdit fromJson(JsonObject json) {
            JsonObject values = json.get("values") instanceof JsonObject obj ? obj.deepCopy() : new JsonObject();
            String description = json.get("description") instanceof JsonElement d && d.isJsonPrimitive() ? d.getAsString() : null;
            return new ClassEdit(values, description, bool(json, "created"), bool(json, "deleted"));
        }

        private static boolean bool(JsonObject json, String key) {
            return json.get(key) instanceof JsonElement e && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
        }
    }

    /**
     * An immutable copy of every edit, for building the catalog and for undoing a rejected command.
     *
     * @param classes class edits by class ID
     * @param aliases renamed classes: old ID to new ID
     */
    public record Snapshot(Map<ResourceLocation, JsonObject> items, List<TagRule> tags, Map<ResourceLocation, ClassEdit> classes,
                           Map<ResourceLocation, ResourceLocation> aliases) {
        public static final Snapshot EMPTY = new Snapshot(Map.of(), List.of());

        /** Item edits and tag rules, without class edits. */
        public Snapshot(Map<ResourceLocation, JsonObject> items, List<TagRule> tags) {
            this(items, tags, Map.of(), Map.of());
        }
    }

    private final Map<ResourceLocation, JsonObject> items = new LinkedHashMap<>();
    private final List<TagRule> tags = new ArrayList<>();
    private final Map<ResourceLocation, ClassEdit> classes = new LinkedHashMap<>();
    private final Map<ResourceLocation, ResourceLocation> aliases = new LinkedHashMap<>();

    public static MarketOverrides get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, ID);
    }

    public Snapshot snapshot() {
        Map<ResourceLocation, JsonObject> itemCopy = new LinkedHashMap<>();
        items.forEach((id, patch) -> itemCopy.put(id, patch.deepCopy()));
        List<TagRule> tagCopy = new ArrayList<>();
        tags.forEach(rule -> tagCopy.add(new TagRule(rule.tag(), rule.patch().deepCopy())));
        Map<ResourceLocation, ClassEdit> classCopy = new LinkedHashMap<>();
        classes.forEach((id, edit) -> classCopy.put(id, edit.copy()));
        return new Snapshot(Collections.unmodifiableMap(itemCopy), Collections.unmodifiableList(tagCopy),
                Collections.unmodifiableMap(classCopy), Collections.unmodifiableMap(new LinkedHashMap<>(aliases)));
    }

    /** Puts every edit back as it was in {@code snapshot}, e.g. after a command turned out to be invalid. */
    public void restore(Snapshot snapshot) {
        items.clear();
        snapshot.items().forEach((id, patch) -> items.put(id, patch.deepCopy()));
        tags.clear();
        snapshot.tags().forEach(rule -> tags.add(new TagRule(rule.tag(), rule.patch().deepCopy())));
        classes.clear();
        snapshot.classes().forEach((id, edit) -> classes.put(id, edit.copy()));
        aliases.clear();
        aliases.putAll(snapshot.aliases());
        setDirty();
    }

    // ---- Item classes -----------------------------------------------------------------------------------------

    /** The class's in-game edit, if any. */
    public java.util.Optional<ClassEdit> classEdit(ResourceLocation id) {
        return java.util.Optional.ofNullable(classes.get(id)).map(ClassEdit::copy);
    }

    /** Replaces a class's in-game edit; null drops it. */
    public void putClassEdit(ResourceLocation id, ClassEdit edit) {
        if (edit == null) {
            classes.remove(id);
        } else {
            classes.put(id, edit.copy());
        }
        setDirty();
    }

    /** Makes {@code from} an alias of {@code to}; null {@code to} drops the alias. Aliases to {@code from} follow it. */
    public void putAlias(ResourceLocation from, ResourceLocation to) {
        if (to == null) {
            aliases.remove(from);
        } else {
            aliases.replaceAll((old, target) -> target.equals(from) ? to : target);
            aliases.put(from, to);
        }
        setDirty();
    }

    /**
     * Rewrites every {@code class} field in item edits and tag rules that names {@code from} (by full ID or short name)
     * to {@code to}. Returns how many were rewritten.
     */
    public int renameClassReferences(ResourceLocation from, String fromShort, String to) {
        int count = 0;
        List<JsonObject> patches = new ArrayList<>(items.values());
        tags.forEach(rule -> patches.add(rule.patch()));
        for (JsonObject patch : patches) {
            if (patch.get("class") instanceof JsonElement value && value.isJsonPrimitive()
                    && (value.getAsString().equals(from.toString()) || value.getAsString().equals(fromShort))) {
                patch.addProperty("class", to);
                count++;
            }
        }
        if (count > 0) {
            setDirty();
        }
        return count;
    }

    // ---- Per-item edits ---------------------------------------------------------------------------------------

    /** Sets one field for an item. Setting anything also lists the item again if it was removed. */
    public void setItemField(ResourceLocation item, String field, JsonElement value) {
        JsonObject patch = items.computeIfAbsent(item, id -> new JsonObject());
        patch.remove(REMOVED);
        patch.add(field, value);
        setDirty();
    }

    /** Drops one field from an item's edits, so the catalog files (or a tag rule) decide it again. */
    public boolean unsetItemField(ResourceLocation item, String field) {
        JsonObject patch = items.get(item);
        if (patch == null || patch.remove(field) == null) {
            return false;
        }
        if (patch.size() == 0) {
            items.remove(item);
        }
        setDirty();
        return true;
    }

    /** Takes an item off the market. Its other edits are kept, so {@code revert} or listing it again restores them. */
    public void removeItem(ResourceLocation item) {
        items.computeIfAbsent(item, id -> new JsonObject()).addProperty(REMOVED, true);
        setDirty();
    }

    /** Drops every edit for an item. Returns whether there were any. */
    public boolean revertItem(ResourceLocation item) {
        boolean had = items.remove(item) != null;
        if (had) {
            setDirty();
        }
        return had;
    }

    public JsonObject itemPatch(ResourceLocation item) {
        JsonObject patch = items.get(item);
        return patch == null ? null : patch.deepCopy();
    }

    // ---- Tag rules --------------------------------------------------------------------------------------------

    /** A copy of a tag rule's fields, or null if there's no rule for the tag. */
    public JsonObject tagRulePatch(ResourceLocation tag) {
        JsonObject patch = tagPatch(tag, false);
        return patch == null ? null : patch.deepCopy();
    }

    /** Sets one field on a tag rule, creating the rule at the end of the order if it's new. */
    public void setTagField(ResourceLocation tag, String field, JsonElement value) {
        JsonObject patch = tagPatch(tag, true);
        patch.remove(REMOVED);
        patch.add(field, value);
        setDirty();
    }

    public boolean unsetTagField(ResourceLocation tag, String field) {
        JsonObject patch = tagPatch(tag, false);
        if (patch == null || patch.remove(field) == null) {
            return false;
        }
        if (patch.size() == 0) {
            tags.removeIf(rule -> rule.tag().equals(tag));
        }
        setDirty();
        return true;
    }

    /** Takes every item in the tag off the market, except items with their own edits. */
    public void removeTag(ResourceLocation tag) {
        tagPatch(tag, true).addProperty(REMOVED, true);
        setDirty();
    }

    public boolean revertTag(ResourceLocation tag) {
        boolean had = tags.removeIf(rule -> rule.tag().equals(tag));
        if (had) {
            setDirty();
        }
        return had;
    }

    private JsonObject tagPatch(ResourceLocation tag, boolean create) {
        for (TagRule rule : tags) {
            if (rule.tag().equals(tag)) {
                return rule.patch();
            }
        }
        if (!create) {
            return null;
        }
        TagRule rule = new TagRule(tag, new JsonObject());
        tags.add(rule);
        return rule.patch();
    }

    // ---- Saving -----------------------------------------------------------------------------------------------

    public static MarketOverrides fromTag(CompoundTag tag, HolderLookup.Provider registries) {
        MarketOverrides data = new MarketOverrides();
        CompoundTag itemTag = tag.getCompound("items");
        for (String key : itemTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            JsonObject patch = parse(itemTag.getString(key));
            if (id != null && patch != null) {
                data.items.put(id, patch);
            }
        }
        ListTag tagList = tag.getList("tags", Tag.TAG_COMPOUND);
        for (int i = 0; i < tagList.size(); i++) {
            CompoundTag rule = tagList.getCompound(i);
            ResourceLocation id = ResourceLocation.tryParse(rule.getString("tag"));
            JsonObject patch = parse(rule.getString("patch"));
            if (id != null && patch != null) {
                data.tags.add(new TagRule(id, patch));
            }
        }
        // Absent before format 2.
        CompoundTag classTag = tag.getCompound("classes");
        for (String key : classTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            JsonObject edit = parse(classTag.getString(key));
            if (id != null && edit != null) {
                data.classes.put(id, ClassEdit.fromJson(edit));
            }
        }
        CompoundTag aliasTag = tag.getCompound("aliases");
        for (String key : aliasTag.getAllKeys()) {
            ResourceLocation from = ResourceLocation.tryParse(key);
            ResourceLocation to = ResourceLocation.tryParse(aliasTag.getString(key));
            if (from != null && to != null) {
                data.aliases.put(from, to);
            }
        }
        return data;
    }

    private static JsonObject parse(String json) {
        try {
            JsonElement parsed = JsonParser.parseString(json);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag itemTag = new CompoundTag();
        items.forEach((id, patch) -> itemTag.putString(id.toString(), patch.toString()));
        ListTag tagList = new ListTag();
        for (TagRule rule : tags) {
            CompoundTag entry = new CompoundTag();
            entry.putString("tag", rule.tag().toString());
            entry.putString("patch", rule.patch().toString());
            tagList.add(entry);
        }
        tag.putInt("version", FORMAT_VERSION);
        tag.put("items", itemTag);
        tag.put("tags", tagList);
        CompoundTag classTag = new CompoundTag();
        classes.forEach((id, edit) -> classTag.putString(id.toString(), edit.toJson().toString()));
        tag.put("classes", classTag);
        CompoundTag aliasTag = new CompoundTag();
        aliases.forEach((from, to) -> aliasTag.putString(from.toString(), to.toString()));
        tag.put("aliases", aliasTag);
        return tag;
    }
}
