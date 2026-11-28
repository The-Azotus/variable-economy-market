package variableeconomy.market.command;

import variableeconomy.market.service.admin.AdminViews;
import variableeconomy.market.service.admin.AdminViews.PricingReport;
import variableeconomy.market.service.admin.MarketAdmin;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import variableeconomy.market.api.pricing.PricingException;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.FieldSource;
import variableeconomy.market.catalog.Fields;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketActivity;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.pricing.EngineContext;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.expr.Formula;
import variableeconomy.market.pricing.expr.FormulaException;
import variableeconomy.market.pricing.providers.ExpressionProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * {@code /market admin pricing}: how an item is priced, step by step ({@code pricing <item> [quantity]}), the pricing
 * providers installed ({@code pricing providers}), and trying a formula against an item without changing anything
 * ({@code pricing test <item> <formula>}). Nothing here changes the market.
 */
final class AdminPricingCommands {
    private AdminPricingCommands() {
    }

    static void addTo(LiteralArgumentBuilder<CommandSourceStack> admin, CommandBuildContext context) {
        admin.then(Commands.literal("pricing")
                .then(Commands.literal("providers").executes(AdminPricingCommands::providers))
                .then(Commands.literal("test")
                        .then(Commands.argument("item", ItemArgument.item(context))
                                .then(Commands.argument("formula", StringArgumentType.greedyString())
                                        .executes(AdminPricingCommands::test))))
                .then(Commands.argument("item", ItemArgument.item(context))
                        .executes(ctx -> explain(ctx, 0))
                        .then(Commands.argument("quantity", IntegerArgumentType.integer(1, 1_000_000))
                                .executes(ctx -> explain(ctx, IntegerArgumentType.getInteger(ctx, "quantity"))))));
    }

    private static void send(CommandContext<CommandSourceStack> ctx, List<String> lines) {
        lines.forEach(line -> ctx.getSource().sendSuccess(() -> Component.literal(line), false));
    }

    private static int providers(CommandContext<CommandSourceStack> ctx) {
        List<String> lines = new ArrayList<>();
        lines.add("Pricing providers (the server default is " + Providers.shortName(PricingEngine.fallbackProvider().id()) + "):");
        for (PricingProvider provider : Providers.all().values()) {
            String settings = provider.info().params().stream().map(ProviderParam::name).collect(Collectors.joining(", "));
            lines.add("  %s — %s: %s%s".formatted(Providers.shortName(provider.id()), provider.info().name(), provider.info().description(),
                    settings.isEmpty() ? "" : " (settings: " + settings + ")"));
        }
        send(ctx, lines);
        return lines.size() - 1;
    }

    private static String plain(BigDecimal value) {
        BigDecimal rounded = value.setScale(4, RoundingMode.HALF_EVEN).stripTrailingZeros();
        return rounded.scale() < 0 ? rounded.setScale(0).toPlainString() : rounded.toPlainString();
    }

    private static String describe(UnitPrices prices) {
        return prices.isReference() ? "a price of " + plain(prices.reference()) + " before fees"
                : "pays " + plain(prices.pays()) + ", charges " + plain(prices.charges());
    }

    private static int explain(CommandContext<CommandSourceStack> ctx, int quantity) {
        Item item = ItemArgument.getItem(ctx, "item").getItem();
        String id = BuiltInRegistries.ITEM.getKey(item).toString();
        Optional<PricingReport> found = MarketAdmin.pricing(ctx.getSource().getServer(), item, quantity);
        if (found.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal(id + " is not listed"));
            return 0;
        }
        PricingReport report = found.get();
        List<String> lines = new ArrayList<>();
        String provider = Providers.shortName(report.provider());
        String how = !report.dynamic() ? "fixed (dynamic is false)"
                : report.missingProvider().map(missing -> provider + ", because " + missing + " (from " + report.layer() + ") isn't installed")
                .orElse(provider + " (from " + report.layer() + ")");
        lines.add(id + " is priced by " + how);
        report.settings().ifPresent(settings -> lines.add("  settings: " + settings));
        if (report.readFailure().isPresent()) {
            lines.add("  its pricing fails: " + report.readFailure().get());
            send(ctx, lines);
            return 0;
        }
        lines.add("  state: " + (report.state().values().isEmpty() ? "none" : report.state().values().toString())
                + (report.ticksSinceUpdate() >= 0 ? ", last written " + report.ticksSinceUpdate() + " ticks ago" : ", at rest"));
        AdminViews.PricingInputs in = report.inputs().orElseThrow();
        String stock = in.stock().isPresent() ? in.stock().getAsLong() + " (" + in.policy().id() + ")" : "unlimited";
        lines.add("  inputs: base %d, markup %s, sell fee %s, floor %s, ceiling %s, stock %s, last hour %d bought / %d sold"
                .formatted(in.basePrice(), Fields.plain(in.markup()), Fields.plain(in.sellFee()), Fields.plain(in.floor()),
                        Fields.plain(in.ceiling()), stock, in.boughtLastHour(), in.soldLastHour()));
        if (report.answer().isPresent()) {
            AdminViews.PricingAnswer answer = report.answer().get();
            lines.add("  provider gives: " + describe(answer.raw())
                    + (answer.raw().isReference() ? " (pays " + plain(answer.pays()) + ", charges " + plain(answer.charges()) + " with fees)" : ""));
            lines.add("  checks: " + (answer.applied().isEmpty() ? "none changed it" : String.join("; ", answer.applied())));
            lines.add("  next unit: the market pays %s, charges %s (exact; an order is rounded once)".formatted(
                    plain(answer.unitPays()), plain(answer.unitCharges())));
            lines.add("  index: " + Math.round(answer.index() * 1000) / 10.0 + "% of normal; lowest charge for add-ons: "
                    + answer.lowestCharge().map(AdminPricingCommands::plain).orElse("none (not for sale)"));
            if (answer.quantity() > 0) {
                lines.add("  %d units: selling pays %s, buying costs %s (before stock and money checks)".formatted(answer.quantity(),
                        answer.sellTotal().map(String::valueOf).orElse("too much"), answer.buyTotal().map(String::valueOf).orElse("too much")));
            }
        }
        report.priceFailure().ifPresent(failure -> lines.add("  its pricing fails: " + failure + " (trades are refused)"));
        send(ctx, lines);
        return 1;
    }

    private static int test(CommandContext<CommandSourceStack> ctx) {
        Item item = ItemArgument.getItem(ctx, "item").getItem();
        String id = BuiltInRegistries.ITEM.getKey(item).toString();
        String text = StringArgumentType.getString(ctx, "formula").trim();
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal(id + " is not listed; a formula is tried against a listed item"));
            return 0;
        }
        Formula formula;
        try {
            formula = Formula.parse(text);
        } catch (FormulaException e) {
            ctx.getSource().sendFailure(Component.literal("The formula doesn't parse: " + e.getMessage()));
            return 0;
        }
        MinecraftServer server = ctx.getSource().getServer();
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        CatalogEntry entry = listed.get();
        PricingEngine.Priced priced;
        try {
            // Tried as if the item were priced by a formula, so price_factor is the item's own factor if it has one.
            CatalogEntry asFormula = entry.withPricingProvider(new variableeconomy.market.pricing.PricingSpec(Providers.EXPRESSION.id(),
                    new com.google.gson.JsonObject()), entry.minPrice(), entry.maxPrice());
            priced = PricingEngine.at(market, MarketActivity.get(server), asFormula, now);
        } catch (PricingException e) {
            ctx.getSource().sendFailure(Component.literal("Couldn't read " + id + ": " + e.getMessage()));
            return 0;
        }
        // price_factor is the item's formula factor if it's priced by a formula, else its price_factor factor.
        boolean byFormula = PricingEngine.providerFor(entry) == Providers.EXPRESSION;
        variableeconomy.market.api.pricing.ProviderState state = byFormula ? priced.state()
                : variableeconomy.market.api.pricing.ProviderState.of("s", market.price(entry.itemId(), Providers.PRICE_FACTOR.id())
                .map(stored -> stored.state().get("s", 1.0)).orElse(1.0));
        double value = ExpressionProvider.test(formula, priced.context(), state);
        List<String> lines = new ArrayList<>();
        lines.add("For %s now (as a sale): %s".formatted(id, Double.isFinite(value) ? Fields.plain(value) : value + " — not a price; a trade would be refused"));
        if (Double.isFinite(value) && value < 0) {
            lines.add("  negative: a trade would be refused");
        }
        if (!formula.names().isEmpty()) {
            lines.add("  uses: " + String.join(", ", formula.names()));
        }
        send(ctx, lines);
        return Double.isFinite(value) && value >= 0 ? 1 : 0;
    }
}
