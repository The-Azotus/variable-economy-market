package variableeconomy.market.command;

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
        Optional<CatalogEntry> listed = MarketCatalog.INSTANCE.get(item);
        if (listed.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal(id + " is not listed"));
            return 0;
        }
        CatalogEntry entry = listed.get();
        MinecraftServer server = ctx.getSource().getServer();
        MarketStockData market = MarketStockData.get(server);
        long now = MarketStockData.now(server);
        List<String> lines = new ArrayList<>();
        List<FieldSource> layers = MarketCatalog.INSTANCE.sources(item).getOrDefault("pricing", List.of());
        String layer = layers.isEmpty() ? "the server config" : layers.get(layers.size() - 1).layer();
        PricingProvider provider = PricingEngine.providerFor(entry);
        String how = !entry.dynamic() ? "fixed (dynamic is false)"
                : PricingEngine.missingProvider(entry).map(missing -> Providers.shortName(provider.id()) + ", because "
                + missing + " (from " + layer + ") isn't installed")
                .orElse(Providers.shortName(provider.id()) + " (from " + layer + ")");
        lines.add(id + " is priced by " + how);
        if (entry.pricing().rawParams().size() > 0 && provider.id().equals(entry.pricing().provider())) {
            lines.add("  settings: " + entry.pricing().rawParams());
        }
        PricingEngine.Priced priced;
        try {
            priced = PricingEngine.at(market, MarketActivity.get(server), entry, now);
        } catch (PricingException e) {
            lines.add("  its pricing fails: " + e.getMessage());
            send(ctx, lines);
            return 0;
        }
        EngineContext c = priced.context();
        lines.add("  state: " + (priced.state().values().isEmpty() ? "none" : priced.state().values().toString())
                + (c.lastUpdate() >= 0 ? ", last written " + c.ticksSinceUpdate() + " ticks ago" : ", at rest"));
        String stock = c.stock().isPresent() ? c.stock().getAsLong() + " (" + entry.stock().policy().id() + ")" : "unlimited";
        long hour = 60 * MarketActivity.MINUTE;
        lines.add("  inputs: base %d, markup %s, sell fee %s, floor %s, ceiling %s, stock %s, last hour %d bought / %d sold"
                .formatted(entry.basePrice(), Fields.plain(entry.markup()), Fields.plain(entry.sellFee()), Fields.plain(c.floor()),
                        Fields.plain(c.ceiling()), stock, c.history().bought(hour), c.history().sold(hour)));
        try {
            PricingEngine.Explained explained = PricingEngine.explain(priced);
            lines.add("  provider gives: " + describe(explained.raw())
                    + (explained.raw().isReference() ? " (pays " + plain(explained.pays()) + ", charges " + plain(explained.charges()) + " with fees)" : ""));
            lines.add("  checks: " + (explained.applied().isEmpty() ? "none changed it" : String.join("; ", explained.applied())));
            lines.add("  next unit: the market pays %s, charges %s (exact; an order is rounded once)".formatted(
                    plain(PricingEngine.unitPays(priced)), plain(PricingEngine.unitCharges(priced))));
            lines.add("  index: " + Math.round(PricingEngine.index(priced) * 1000) / 10.0 + "% of normal; lowest charge for add-ons: "
                    + PricingEngine.lowestUnitCharge(priced).map(AdminPricingCommands::plain).orElse("none (not for sale)"));
            if (quantity > 0) {
                PricingEngine.Order sold = PricingEngine.sell(priced, quantity);
                PricingEngine.Order bought = PricingEngine.buy(priced, quantity);
                lines.add("  %d units: selling pays %s, buying costs %s (before stock and money checks)".formatted(quantity,
                        sold.overflow() ? "too much" : sold.total(), bought.overflow() ? "too much" : bought.total()));
            }
        } catch (PricingException e) {
            lines.add("  its pricing fails: " + e.getMessage() + " (trades are refused)");
        }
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
