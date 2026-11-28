package variableeconomy.market.io;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.FieldSource;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.service.admin.AdminViews.ConfigExportResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * {@code /market admin export config}: the world's in-game catalog work as files, laid out like the config folder
 * ({@code config/variable_economy/catalog/}), so copying the export's {@code catalog} folder into another server's
 * config folder gives it the same market:
 * <ul>
 *     <li>{@code catalog/market_classes/<name>.json}: each class made or edited in game, as it now resolves;</li>
 *     <li>{@code catalog/market/world_edits.json}: one catalog file with the fields item edits and tag rules set on
 *     listed items (a tag rule becomes an entry per member, since a catalog file has no tag rules);</li>
 *     <li>{@code server.json}: the server options that differ from their defaults, for reference;</li>
 *     <li>{@code README.txt}: what the files are, and what couldn't be exported.</li>
 * </ul>
 * In-game changes a file can't hold (deleted and renamed classes, items taken off the market, classes outside the
 * {@code variable_economy} namespace) are listed instead. Writes only into a new folder; changes nothing else.
 */
public final class ConfigExport {
    /** The catalog file the export writes item edits to. */
    public static final String EDITS_FILE = "world_edits";

    private ConfigExport() {
    }

    public static ConfigExportResult export(Path exportsRoot, MarketOverrides.Snapshot overrides, JsonObject changedOptions)
            throws IOException {
        Path folder = CatalogExport.newFolder(exportsRoot);
        Path catalog = folder.resolve("catalog");
        Path market = Files.createDirectories(catalog.resolve("market"));
        Path classFolder = Files.createDirectories(catalog.resolve("market_classes"));
        List<String> notExported = new ArrayList<>();

        List<ResourceLocation> classes = new ArrayList<>();
        for (ItemClasses.ItemClass itemClass : ItemClasses.all().values()) {
            if (itemClass.origin() == ItemClasses.Origin.FILE) {
                continue;
            }
            ResourceLocation id = itemClass.id();
            if (!id.getNamespace().equals(MarketModule.DATA_NAMESPACE)) {
                notExported.add("class %s: the config folder holds only classes in the %s namespace; put it in a datapack, at data/%s/market_classes/%s.json"
                        .formatted(id, MarketModule.DATA_NAMESPACE, id.getNamespace(), id.getPath()));
                continue;
            }
            JsonObject json = new JsonObject();
            if (!itemClass.description().isEmpty()) {
                json.addProperty(ItemClasses.DESCRIPTION, itemClass.description());
            }
            itemClass.values().entrySet().forEach(field -> json.add(field.getKey(), field.getValue().deepCopy()));
            Path file = classFolder.resolve(id.getPath() + ".json");
            Files.createDirectories(file.getParent());
            Files.writeString(file, CatalogExport.GSON.toJson(json), StandardCharsets.UTF_8);
            classes.add(id);
        }
        ItemClasses.deleted().stream().sorted(Comparator.comparing(ResourceLocation::toString)).forEach(id -> notExported.add(
                "class %s was deleted in game: delete its file instead".formatted(ItemClasses.shortName(id))));
        ItemClasses.aliases().entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::toString)))
                .forEach(alias -> notExported.add("class %s was renamed to %s in game: files that name %s need the new name"
                        .formatted(ItemClasses.shortName(alias.getKey()), ItemClasses.shortName(alias.getValue()),
                                ItemClasses.shortName(alias.getKey()))));

        JsonArray entries = new JsonArray();
        List<CatalogEntry> listed = new ArrayList<>(MarketCatalog.INSTANCE.entries());
        listed.sort(Comparator.comparing(entry -> entry.itemId().toString()));
        for (CatalogEntry entry : listed) {
            JsonObject edited = editedFields(entry.item());
            if (edited.size() > 0) {
                JsonObject json = new JsonObject();
                json.addProperty("item", entry.itemId().toString());
                edited.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
                entries.add(json);
            }
        }
        long removed = overrides.items().values().stream().filter(patch -> patch.has(MarketOverrides.REMOVED)).count();
        if (removed > 0) {
            notExported.add("%d item(s) taken off the market with /market admin remove: a catalog file can't unlist an item; leave it out of the files that list it"
                    .formatted(removed));
        }
        overrides.tags().stream().filter(rule -> rule.patch().has(MarketOverrides.REMOVED)).forEach(rule -> notExported.add(
                "tag rule #%s takes its members off the market: a catalog file can't unlist items".formatted(rule.tag())));
        JsonObject file = new JsonObject();
        file.add("entries", entries);
        Files.writeString(market.resolve(EDITS_FILE + ".json"), CatalogExport.GSON.toJson(file), StandardCharsets.UTF_8);

        Files.writeString(folder.resolve("server.json"), CatalogExport.GSON.toJson(changedOptions), StandardCharsets.UTF_8);

        List<String> readme = new ArrayList<>(List.of(
                "Variable Economy market: this world's in-game catalog changes, as files.",
                "",
                "catalog/ is laid out like config/" + MarketModule.DATA_NAMESPACE + "/catalog/. Copy its contents there, on this",
                "server or another, and run /market admin reload. Then, on this server, revert the in-game edits",
                "(/market admin revert <item>, /market admin tag <tag> revert, /market admin class unset ...)",
                "so they don't hide the files' values.",
                "",
                "catalog/market_classes/: each class made or edited in game, with all its values.",
                "catalog/market/" + EDITS_FILE + ".json: the fields item edits and tag rules set on listed items (a tag",
                "rule becomes an entry for each item it covered at the time of the export).",
                "server.json: server options that differ from their defaults; set them in",
                "variable_economy_market-server.toml or with /market admin config set."));
        if (!notExported.isEmpty()) {
            readme.add("");
            readme.add("Not exported:");
            notExported.forEach(line -> readme.add("- " + line));
        }
        Files.write(folder.resolve("README.txt"), readme, StandardCharsets.UTF_8);
        return new ConfigExportResult(folder, List.copyOf(classes), entries.size(), List.copyOf(notExported));
    }

    /** The fields of a listed item whose value comes from an item edit or a tag rule, with that value. */
    public static JsonObject editedFields(Item item) {
        JsonObject edited = new JsonObject();
        for (Map.Entry<String, List<FieldSource>> field : MarketCatalog.INSTANCE.sources(item).entrySet()) {
            List<FieldSource> layers = field.getValue();
            if (layers.isEmpty()) {
                continue;
            }
            FieldSource top = layers.get(layers.size() - 1);
            if (top.layer().equals("item edit") || top.layer().startsWith("tag rule")) {
                edited.add(field.getKey(), top.value().deepCopy());
            }
        }
        return edited;
    }
}
