package variableeconomy.market.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.MarketModule;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.Fields;
import variableeconomy.market.catalog.ItemClasses;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketOverrides;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * {@code /market admin class create|set|unset|rename|delete|info}: item classes changed in game. Edits are saved with
 * the world ({@link MarketOverrides.ClassEdit}) and laid field by field over the class files. Every change is checked
 * by rebuilding the catalog with it: a change that would take any listed item off the market (an entry no longer
 * passing the catalog rules) is undone and the items named.
 */
final class AdminClassCommands {
    private static final int SHOWN = 5;

    private AdminClassCommands() {
    }

    static void addTo(LiteralArgumentBuilder<CommandSourceStack> admin) {
        LiteralArgumentBuilder<CommandSourceStack> cls = Commands.literal("class");
        cls.then(Commands.literal("create").then(name("name")
                .executes(ctx -> create(ctx, null))
                .then(Commands.argument("description", StringArgumentType.greedyString())
                        .executes(ctx -> create(ctx, StringArgumentType.getString(ctx, "description"))))));

        RequiredArgumentBuilder<CommandSourceStack, ResourceLocation> set = name("name");
        List<AdminCatalogCommands.Field> settable = new ArrayList<>();
        for (AdminCatalogCommands.Field field : AdminCatalogCommands.FIELDS) {
            if (Fields.get(field.name()).map(Fields.Field::classSettable).orElse(false)) {
                settable.add(field);
            }
        }
        settable.add(AdminCatalogCommands.UNLIMITED_STOCK);
        for (AdminCatalogCommands.Field field : settable) {
            var value = Commands.argument("value", field.type())
                    .executes(ctx -> setField(ctx, field.storedAs(), field.read().apply(ctx, "value")));
            if (field.suggestions() != null) {
                value.suggests(field.suggestions());
            }
            set.then(Commands.literal(field.name()).then(value));
        }
        cls.then(Commands.literal("set").then(set));

        RequiredArgumentBuilder<CommandSourceStack, ResourceLocation> unset = name("name");
        for (AdminCatalogCommands.Field field : settable) {
            if (field != AdminCatalogCommands.UNLIMITED_STOCK) {
                unset.then(Commands.literal(field.name()).executes(ctx -> unsetField(ctx, field.name())));
            }
        }
        cls.then(Commands.literal("unset").then(unset));

        cls.then(Commands.literal("rename").then(name("name").then(Commands.argument("new_name", ResourceLocationArgument.id())
                .executes(AdminClassCommands::rename))));
        cls.then(Commands.literal("delete").then(name("name")
                .executes(ctx -> delete(ctx, false))
                .then(Commands.literal("confirm").executes(ctx -> delete(ctx, true)))));
        cls.then(Commands.literal("info").then(name("name").executes(AdminClassCommands::info)));
        admin.then(cls);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, ResourceLocation> name(String argument) {
        return Commands.argument(argument, ResourceLocationArgument.id())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                        ItemClasses.all().keySet().stream().map(ItemClasses::shortName), builder));
    }

    /** The class an argument names, as typed (a short name means this mod's namespace), aliases followed. */
    private static Optional<ResourceLocation> classId(CommandContext<CommandSourceStack> ctx, String argument, boolean followAliases) {
        String typed = AdminCatalogCommands.typed(ctx, argument);
        Optional<ResourceLocation> id = ItemClasses.parseId(typed);
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("\"" + typed + "\" is not a valid class name"));
        }
        return followAliases ? id.map(ItemClasses::resolve) : id;
    }

    /** A class in use, or a message saying there's none. */
    private static Optional<ItemClasses.ItemClass> existing(CommandContext<CommandSourceStack> ctx, ResourceLocation id) {
        Optional<ItemClasses.ItemClass> found = ItemClasses.get(id);
        if (found.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("There's no class " + ItemClasses.shortName(id)
                    + "; /market admin classes lists them"));
        }
        return found;
    }

    private static int create(CommandContext<CommandSourceStack> ctx, String description) {
        Optional<ResourceLocation> parsed = classId(ctx, "name", false);
        if (parsed.isEmpty()) {
            return 0;
        }
        ResourceLocation id = parsed.get();
        if (ItemClasses.get(id).isPresent()) {
            ctx.getSource().sendFailure(Component.literal("The class " + ItemClasses.shortName(id) + " already exists"));
            return 0;
        }
        MarketOverrides data = MarketOverrides.get(ctx.getSource().getServer());
        boolean fromFile = ItemClasses.fromFile(id).isPresent();
        boolean wasAlias = ItemClasses.aliases().containsKey(id);
        return change(ctx, id, "class create", d -> {
            if (wasAlias) {
                d.putAlias(id, null);
            }
            // A deleted class file comes back as it is; a new class starts empty.
            d.putClassEdit(id, fromFile && description == null ? null
                    : new MarketOverrides.ClassEdit(new JsonObject(), description, !fromFile, false));
        }, (fromFile ? "Restored the class %s from its file" : "Created the class %s. Set its fields with /market admin class set")
                .formatted(ItemClasses.shortName(id))
                + (wasAlias ? "; the name no longer points to the class it was renamed to" : ""));
    }

    private static int setField(CommandContext<CommandSourceStack> ctx, String field, JsonElement value) {
        Optional<ResourceLocation> parsed = classId(ctx, "name", true);
        if (parsed.isEmpty() || existing(ctx, parsed.get()).isEmpty()) {
            return 0;
        }
        ResourceLocation id = parsed.get();
        JsonObject values = ItemClasses.get(id).orElseThrow().values();
        values.add(field, value);
        Optional<String> bad = ItemClasses.check(values);
        if (bad.isPresent()) {
            ctx.getSource().sendFailure(Component.literal("Not changed: " + bad.get()));
            return 0;
        }
        MarketOverrides.ClassEdit edit = MarketOverrides.get(ctx.getSource().getServer()).classEdit(id)
                .orElse(new MarketOverrides.ClassEdit(new JsonObject(), null, false, false));
        JsonObject editValues = edit.values();
        editValues.add(field, value);
        return change(ctx, id, "class set " + field,
                d -> d.putClassEdit(id, new MarketOverrides.ClassEdit(editValues, edit.description(), edit.created(), false)),
                "Set %s for the class %s to %s".formatted(field, ItemClasses.shortName(id), AdminCatalogCommands.show(value)));
    }

    private static int unsetField(CommandContext<CommandSourceStack> ctx, String field) {
        Optional<ResourceLocation> parsed = classId(ctx, "name", true);
        if (parsed.isEmpty() || existing(ctx, parsed.get()).isEmpty()) {
            return 0;
        }
        ResourceLocation id = parsed.get();
        Optional<MarketOverrides.ClassEdit> edit = MarketOverrides.get(ctx.getSource().getServer()).classEdit(id);
        if (edit.isEmpty() || !edit.get().values().has(field)) {
            ctx.getSource().sendFailure(Component.literal("The class %s has no in-game value for %s".formatted(ItemClasses.shortName(id), field)));
            return 0;
        }
        JsonObject values = edit.get().values();
        values.remove(field);
        boolean empty = values.size() == 0 && edit.get().description() == null && !edit.get().created();
        return change(ctx, id, "class unset " + field,
                d -> d.putClassEdit(id, empty ? null : new MarketOverrides.ClassEdit(values, edit.get().description(), edit.get().created(), false)),
                "Removed the in-game %s of the class %s; %s".formatted(field, ItemClasses.shortName(id),
                        ItemClasses.fromFile(id).map(c -> c.sets(field) ? "its file's value applies again" : "the class no longer sets it")
                                .orElse("the class no longer sets it")));
    }

    private static int rename(CommandContext<CommandSourceStack> ctx) {
        Optional<ResourceLocation> from = classId(ctx, "name", true);
        Optional<ResourceLocation> to = classId(ctx, "new_name", false);
        if (from.isEmpty() || to.isEmpty() || existing(ctx, from.get()).isEmpty()) {
            return 0;
        }
        ResourceLocation oldId = from.get();
        ResourceLocation newId = to.get();
        if (ItemClasses.get(newId).isPresent() || ItemClasses.fromFile(newId).isPresent() || ItemClasses.aliases().containsKey(newId)) {
            ctx.getSource().sendFailure(Component.literal("The name " + ItemClasses.shortName(newId) + " is already used by a class"));
            return 0;
        }
        ItemClasses.ItemClass old = ItemClasses.get(oldId).orElseThrow();
        boolean fromFile = ItemClasses.fromFile(oldId).isPresent();
        int[] rewritten = new int[1];
        int result = change(ctx, newId, "class rename " + ItemClasses.shortName(oldId), d -> {
            d.putClassEdit(newId, new MarketOverrides.ClassEdit(old.values(), old.description(), true, false));
            // A class file can't be removed from here: mark it deleted. The alias, looked up first, still finds the class.
            d.putClassEdit(oldId, fromFile ? new MarketOverrides.ClassEdit(new JsonObject(), null, false, true) : null);
            d.putAlias(oldId, newId);
            rewritten[0] = d.renameClassReferences(oldId, ItemClasses.shortName(oldId), ItemClasses.shortName(newId));
        }, "Renamed the class %s to %s. Catalog files naming %s still find it".formatted(ItemClasses.shortName(oldId),
                ItemClasses.shortName(newId), ItemClasses.shortName(oldId)));
        if (result > 0) {
            ctx.getSource().sendSuccess(() -> Component.literal("  %d tag rule(s) and item edit(s) now name %s".formatted(rewritten[0],
                    ItemClasses.shortName(newId))), false);
            ctx.getSource().sendSuccess(() -> Component.literal("  Items in it now report the class " + newId
                    + ": anything else that asks for " + oldId + " by name, such as a contract definition, needs changing"), false);
        }
        return result;
    }

    private static int delete(CommandContext<CommandSourceStack> ctx, boolean confirm) {
        Optional<ResourceLocation> parsed = classId(ctx, "name", true);
        if (parsed.isEmpty() || existing(ctx, parsed.get()).isEmpty()) {
            return 0;
        }
        ResourceLocation id = parsed.get();
        long members = members(id).size();
        if (members > 0 && !confirm) {
            ctx.getSource().sendFailure(Component.literal(("%d listed item(s) are in the class %s. Deleted, they load as if they named "
                    + "no class. Add \"confirm\" to delete it anyway").formatted(members, ItemClasses.shortName(id))));
            return 0;
        }
        return change(ctx, id, "class delete", d -> d.putClassEdit(id, new MarketOverrides.ClassEdit(new JsonObject(), null, false, true)),
                "Deleted the class %s; %d item(s) now have no class%s".formatted(ItemClasses.shortName(id), members,
                        ItemClasses.fromFile(id).isPresent() ? ". /market admin class create " + ItemClasses.shortName(id) + " brings it back" : ""));
    }

    private static int info(CommandContext<CommandSourceStack> ctx) {
        Optional<ResourceLocation> parsed = classId(ctx, "name", true);
        if (parsed.isEmpty() || existing(ctx, parsed.get()).isEmpty()) {
            return 0;
        }
        ResourceLocation id = parsed.get();
        ItemClasses.ItemClass itemClass = ItemClasses.get(id).orElseThrow();
        List<String> lines = new ArrayList<>();
        lines.add("%s (%s, %d listed)%s".formatted(ItemClasses.shortName(id), switch (itemClass.origin()) {
            case FILE -> "from its class file";
            case EDITED_IN_GAME -> "class file with in-game edits";
            case CREATED_IN_GAME -> "made in game";
        }, members(id).size(), itemClass.description().isEmpty() ? "" : " - " + itemClass.description()));
        JsonObject edits = MarketOverrides.get(ctx.getSource().getServer()).classEdit(id).map(MarketOverrides.ClassEdit::values)
                .orElse(new JsonObject());
        Optional<ItemClasses.ItemClass> file = ItemClasses.fromFile(id);
        for (Fields.Field field : Fields.ALL) {
            if (!itemClass.sets(field.name())) {
                continue;
            }
            String value = AdminCatalogCommands.show(itemClass.values().get(field.name()));
            String from = edits.has(field.name())
                    ? file.filter(f -> f.sets(field.name())).map(f -> "in game; overrides " + AdminCatalogCommands.show(f.values().get(field.name()))
                    + " from the file").orElse("in game")
                    : "file";
            lines.add("  %s = %s [%s]".formatted(field.name(), value, from));
        }
        ItemClasses.aliases().forEach((alias, target) -> {
            if (ItemClasses.resolve(alias).equals(id)) {
                lines.add("  Also found by its old name " + ItemClasses.shortName(alias));
            }
        });
        lines.forEach(line -> ctx.getSource().sendSuccess(() -> Component.literal(line), false));
        return 1;
    }

    private static Set<Item> members(ResourceLocation id) {
        return MarketCatalog.INSTANCE.entries().stream().filter(entry -> entry.itemClass().equals(Optional.of(id)))
                .map(CatalogEntry::item).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Makes a class change and rebuilds the catalog. If an item that was listed no longer is, undoes it and says which
     * items and why. Audited either way.
     */
    private static int change(CommandContext<CommandSourceStack> ctx, ResourceLocation id, String action,
                              Consumer<MarketOverrides> edit, String success) {
        MinecraftServer server = ctx.getSource().getServer();
        MarketOverrides data = MarketOverrides.get(server);
        MarketOverrides.Snapshot before = data.snapshot();
        Set<Item> listedBefore = MarketCatalog.INSTANCE.entries().stream().map(CatalogEntry::item).collect(Collectors.toSet());
        JsonElement stateBefore = data.classEdit(id).map(MarketOverrides.ClassEdit::toJson).orElse(null);
        edit.accept(data);
        MarketModule.catalogReloaded(server);
        List<Item> lost = listedBefore.stream().filter(item -> MarketCatalog.INSTANCE.get(item).isEmpty()).toList();
        if (!lost.isEmpty()) {
            List<String> reasons = lost.stream().limit(SHOWN).map(item -> {
                String itemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
                return MarketCatalog.INSTANCE.files().problems().stream().map(MarketCatalog.Problem::message)
                        .filter(message -> message.contains(itemId)).findFirst().orElse(itemId + " would no longer be listed");
            }).toList();
            data.restore(before);
            MarketModule.catalogReloaded(server);
            CoreApi.audit().record(ctx.getSource(), action, "class " + id, "refused: " + reasons.get(0), stateBefore, null);
            ctx.getSource().sendFailure(Component.literal("Not changed: %d listed item(s) would break the catalog rules:".formatted(lost.size())));
            reasons.forEach(reason -> ctx.getSource().sendFailure(Component.literal("  " + reason)));
            return 0;
        }
        CoreApi.audit().record(ctx.getSource(), action, "class " + id, "ok", stateBefore,
                data.classEdit(id).map(MarketOverrides.ClassEdit::toJson).orElse(null));
        ctx.getSource().sendSuccess(() -> Component.literal(success), true);
        return 1;
    }
}
