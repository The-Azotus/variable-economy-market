package variableeconomy.market.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.neoforged.fml.loading.FMLPaths;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.MarketConfig;
import variableeconomy.market.MarketModule;
import variableeconomy.market.service.admin.AdminViews.ConfigExportResult;
import variableeconomy.market.service.admin.AdminViews.ConfigOption;
import variableeconomy.market.service.admin.MarketAdmin;

import java.io.IOException;
import java.util.Optional;

/**
 * {@code /market admin config}: the market's server config in game. Viewing needs {@code /market admin}'s level 2;
 * {@code set} and {@code reset} write the config file on the server's disk, so they need level 4, as {@code export}
 * and {@code import} do. Also {@code export config}, which hangs off {@code export}.
 */
final class AdminConfigCommands {
    private AdminConfigCommands() {
    }

    static void addTo(LiteralArgumentBuilder<CommandSourceStack> admin) {
        admin.then(Commands.literal("config")
                .executes(AdminConfigCommands::list)
                .then(Commands.literal("set")
                        .requires(source -> source.hasPermission(Commands.LEVEL_OWNERS))
                        .then(key().then(Commands.argument("value", StringArgumentType.greedyString())
                                .executes(ctx -> AdminOutput.result(ctx, MarketAdmin.setConfig(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "key"), StringArgumentType.getString(ctx, "value")))))))
                .then(Commands.literal("reset")
                        .requires(source -> source.hasPermission(Commands.LEVEL_OWNERS))
                        .then(key().executes(ctx -> AdminOutput.result(ctx, MarketAdmin.resetConfig(ctx.getSource(),
                                StringArgumentType.getString(ctx, "key"))))))
                .then(key().executes(AdminConfigCommands::show)));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> key() {
        return Commands.argument("key", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(MarketConfig.OPTIONS.keySet(), builder));
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        ctx.getSource().sendSuccess(() -> Component.literal("Market server config, config/%s (click an option to change it):"
                .formatted(MarketConfig.FILE)), false);
        for (ConfigOption option : MarketAdmin.config()) {
            String line = "  %s = %s%s".formatted(option.key(), option.value().isEmpty() ? "\"\"" : option.value(),
                    option.changed() ? " (default " + (option.def().isEmpty() ? "\"\"" : option.def()) + ")" : "");
            String command = "/market admin config set " + option.key() + " ";
            ctx.getSource().sendSuccess(() -> Component.literal(line).withStyle(Style.EMPTY
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(option.comment())))), false);
        }
        return MarketConfig.OPTIONS.size();
    }

    private static int show(CommandContext<CommandSourceStack> ctx) {
        String key = StringArgumentType.getString(ctx, "key");
        Optional<ConfigOption> found = MarketAdmin.option(key);
        if (found.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("There's no server option \"%s\"; /market admin config lists them".formatted(key)));
            return 0;
        }
        ConfigOption option = found.get();
        for (String line : new String[]{
                "%s = %s".formatted(option.key(), option.value().isEmpty() ? "\"\"" : option.value()),
                "  Default: " + (option.def().isEmpty() ? "\"\"" : option.def()),
                "  Allowed: " + option.allowed(),
                "  " + option.comment()}) {
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    static int exportConfig(CommandContext<CommandSourceStack> ctx) {
        try {
            ConfigExportResult result = MarketAdmin.exportConfig(ctx.getSource(),
                    FMLPaths.CONFIGDIR.get().resolve(MarketModule.DATA_NAMESPACE).resolve("exports"));
            String folder = "config/" + MarketModule.DATA_NAMESPACE + "/exports/" + result.folder().getFileName();
            ctx.getSource().sendSuccess(() -> Component.literal(("Exported the world's in-game catalog changes to %s: %d class(es), "
                    + "%d item(s). Copy its catalog folder into config/%s/catalog/; its README.txt says how")
                    .formatted(folder, result.classes().size(), result.items(), MarketModule.DATA_NAMESPACE)), true);
            result.notExported().forEach(line -> ctx.getSource().sendSuccess(() -> Component.literal("  Not exported: " + line), false));
            return 1;
        } catch (IOException e) {
            MarketModule.LOGGER.error("Market config export failed", e);
            CoreApi.audit().record(ctx.getSource(), "export", "config", "failed: " + e.getMessage(), null, null);
            ctx.getSource().sendFailure(Component.literal("Export failed: " + e.getMessage()));
            return 0;
        }
    }
}
