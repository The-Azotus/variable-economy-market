package variableeconomy.market.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.Item;
import variableeconomy.market.service.admin.AdminViews.StockFilter;
import variableeconomy.market.service.admin.AdminViews.StockView;
import variableeconomy.market.service.admin.MarketAdmin;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * {@code /market admin stock <item>}, {@code addstock}, {@code takestock}, {@code restock} and {@code stocks}: an
 * item's stock in full, changing it by an amount, one restocking step now, and the items that are empty, low or full.
 * ({@code setstock} and {@code clearstock} are with the other commands.) None of them moves money.
 */
final class AdminStockCommands {
    private static final int PER_PAGE = 10;

    private AdminStockCommands() {
    }

    static void addTo(LiteralArgumentBuilder<CommandSourceStack> admin, CommandBuildContext context) {
        admin.then(Commands.literal("stock").then(Commands.argument("item", ItemArgument.item(context))
                .executes(AdminStockCommands::show)));
        admin.then(Commands.literal("addstock").then(Commands.argument("item", ItemArgument.item(context))
                .then(Commands.argument("qty", LongArgumentType.longArg(1))
                        .executes(ctx -> AdminOutput.result(ctx, MarketAdmin.addStock(ctx.getSource(), item(ctx),
                                LongArgumentType.getLong(ctx, "qty")))))));
        admin.then(Commands.literal("takestock").then(Commands.argument("item", ItemArgument.item(context))
                .then(Commands.argument("qty", LongArgumentType.longArg(1))
                        .executes(ctx -> AdminOutput.result(ctx, MarketAdmin.addStock(ctx.getSource(), item(ctx),
                                -LongArgumentType.getLong(ctx, "qty")))))));
        admin.then(Commands.literal("restock").then(Commands.argument("item", ItemArgument.item(context))
                .executes(ctx -> AdminOutput.result(ctx, MarketAdmin.restock(ctx.getSource(), item(ctx))))));
        LiteralArgumentBuilder<CommandSourceStack> stocks = Commands.literal("stocks");
        for (StockFilter filter : StockFilter.values()) {
            String name = filter.name().toLowerCase(Locale.ROOT);
            stocks.then(Commands.literal(name).executes(ctx -> list(ctx, filter, 1))
                    .then(Commands.argument("page", IntegerArgumentType.integer(1))
                            .executes(ctx -> list(ctx, filter, IntegerArgumentType.getInteger(ctx, "page")))));
        }
        admin.then(stocks);
    }

    private static Item item(CommandContext<CommandSourceStack> ctx) {
        return ItemArgument.getItem(ctx, "item").getItem();
    }

    private static void send(CommandContext<CommandSourceStack> ctx, String line) {
        ctx.getSource().sendSuccess(() -> Component.literal(line), false);
    }

    private static String limit(java.util.OptionalLong value) {
        return value.isPresent() ? String.valueOf(value.getAsLong()) : "none";
    }

    private static int show(CommandContext<CommandSourceStack> ctx) {
        Item item = item(ctx);
        Optional<StockView> found = MarketAdmin.stock(ctx.getSource().getServer(), item);
        if (found.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal(BuiltInRegistries.ITEM.getKey(item) + " is not listed"));
            return 0;
        }
        StockView view = found.get();
        send(ctx, "%s: stock policy %s [%s]".formatted(view.item(), view.policy().id(), view.policyFrom()));
        if (view.unlimited()) {
            send(ctx, "  Always in stock; what players sell leaves the game (stored %d, used if it stops being unlimited)".formatted(view.stock()));
        } else {
            send(ctx, "  Stock %d: players can buy %d; %s".formatted(view.stock(), view.available().orElse(0),
                    view.room().isPresent() ? "room for %d more".formatted(view.room().getAsLong())
                            : view.maxStock().isPresent() ? "sales past the maximum are destroyed" : "no maximum"));
            send(ctx, "  min_stock %d, max_stock %s, overflow %s, target_stock %s, restock %d".formatted(view.minStock(),
                    limit(view.maxStock()), view.overflow().id(), limit(view.targetStock()), view.restock()));
            send(ctx, view.restocks()
                    ? "  Next restocking step in %d ticks (%d s)".formatted(view.ticksToRestock(), view.ticksToRestock() / 20)
                    : "  Doesn't restock");
        }
        send(ctx, "  Last 4 h: %d bought, %d sold".formatted(view.bought(), view.sold()));
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> ctx, StockFilter filter, int page) {
        List<StockView> views = MarketAdmin.stocks(ctx.getSource().getServer(), filter);
        String name = filter.name().toLowerCase(Locale.ROOT);
        if (views.isEmpty()) {
            send(ctx, "No listed item is " + name);
            return 0;
        }
        int pages = (views.size() + PER_PAGE - 1) / PER_PAGE;
        int shown = Math.min(page, pages);
        send(ctx, "Listed items that are %s: %d (page %d of %d; click one for its stock)".formatted(name, views.size(), shown, pages));
        for (StockView view : views.subList((shown - 1) * PER_PAGE, Math.min(views.size(), shown * PER_PAGE))) {
            String line = "  %s: %d (%s%s%s)".formatted(view.item(), view.stock(), view.policy().id(),
                    view.minStock() > 0 ? ", min " + view.minStock() : "",
                    view.maxStock().isPresent() ? ", max " + view.maxStock().getAsLong() : "");
            String command = "/market admin stock " + view.item();
            ctx.getSource().sendSuccess(() -> Component.literal(line).withStyle(Style.EMPTY
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(command)))), false);
        }
        if (shown < pages) {
            send(ctx, "  More: /market admin stocks %s %d".formatted(name, shown + 1));
        }
        return views.size();
    }
}
