package variableeconomy.market.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import variableeconomy.market.MarketModule;
import variableeconomy.market.api.pricing.PricingApi;
import variableeconomy.market.api.pricing.PricingContext;
import variableeconomy.market.api.pricing.PricingProvider;
import variableeconomy.market.api.pricing.ProviderInfo;
import variableeconomy.market.api.pricing.ProviderParam;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.api.pricing.RegisterPricingProvidersEvent;
import variableeconomy.market.api.pricing.UnitPrices;
import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.catalog.FieldSource;
import variableeconomy.market.catalog.MarketCatalog;
import variableeconomy.market.data.MarketOverrides;
import variableeconomy.market.data.MarketStockData;
import variableeconomy.market.pricing.PricingEngine;
import variableeconomy.market.pricing.PricingSpec;
import variableeconomy.market.pricing.Providers;
import variableeconomy.market.pricing.RoundTrips;
import variableeconomy.market.service.MarketDiagnostics;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.MarketService.Result;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import variableeconomy.market.gametest.examples.RecentDemandProvider;
import static variableeconomy.market.gametest.CoreTestSupport.*;
import static variableeconomy.market.gametest.FormulaTests.formula;
import static variableeconomy.market.gametest.FormulaTests.iron;
import static variableeconomy.market.gametest.MarketTestSupport.*;

/** The Java provider API: registration and its checks, another mod's provider trading, fallback, diagnostics, commands. */
@GameTestHolder(MarketModule.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProviderApiTests {
    private ProviderApiTests() {
    }

    /** A provider described by {@code info} that prices at base. */
    private record Simple(ProviderInfo info) implements PricingProvider {
        @Override
        public UnitPrices price(PricingContext ctx, ProviderState state) {
            return UnitPrices.reference(ctx.basePrice());
        }
    }

    private static ProviderInfo info(String namespace, String path, int version) {
        return ProviderInfo.of(ResourceLocation.fromNamespaceAndPath(namespace, path), "Test", "a provider for tests", version);
    }

    private static void withExample(Runnable body) {
        RegisterPricingProvidersEvent event = new RegisterPricingProvidersEvent(Providers::accept);
        boolean registered = event.register(new RecentDemandProvider());
        try {
            if (!registered) {
                throw new IllegalStateException("the example provider wasn't registered");
            }
            body.run();
        } finally {
            Providers.unregister(RecentDemandProvider.ID);
        }
    }

    @GameTest(template = EMPTY)
    public static void registrationChecksEveryProvider(GameTestHelper helper) {
        RegisterPricingProvidersEvent event = new RegisterPricingProvidersEvent(Providers::accept);
        withExample(() -> {
            helper.assertTrue(Providers.get(RecentDemandProvider.ID).isPresent(), "registered through the event");
            helper.assertTrue(!event.register(new RecentDemandProvider()), "an ID already taken is refused");
            helper.assertTrue(!event.register(new Simple(info(MarketModule.MOD_ID, "mine", PricingApi.VERSION))),
                    "the market's namespace is its own");
            helper.assertTrue(!event.register(new Simple(info("examplemod", "future", PricingApi.VERSION + 1))),
                    "built against a newer API version than this market's");
            helper.assertTrue(!event.register(new Simple(info("examplemod", "zero", 0))), "version 0 isn't one");
            helper.assertTrue(!event.register(new Simple(info("examplemod", "bad_range", PricingApi.VERSION)
                    .withParams(ProviderParam.number("depth", 5, 1, 3, "upside down")))), "a range that doesn't hold");
            helper.assertTrue(!event.register(new Simple(info("examplemod", "twice", PricingApi.VERSION)
                    .withParams(ProviderParam.text("a", "x"), ProviderParam.text("a", "y")))), "a setting named twice");
            helper.assertTrue(Providers.get(ResourceLocation.fromNamespaceAndPath("examplemod", "future")).isEmpty(), "none of those got in");
        });
        helper.assertTrue(Providers.get(RecentDemandProvider.ID).isEmpty(), "unregistered after the test");
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void anotherModsProviderTrades(GameTestHelper helper) {
        withExample(() -> {
            MarketCatalog.Loaded loaded = loadOne("""
                    { "entries": [
                        { "item": "minecraft:stone", "base_price": 10, "pricing": { "provider": "examplemod:recent_demand", "depth": 50 } },
                        { "item": "minecraft:dirt", "base_price": 10, "pricing": { "provider": "examplemod:recent_demand", "depth": 0 } },
                        { "item": "minecraft:sand", "base_price": 10, "pricing": { "provider": "examplemod:recent_demand", "speed": 2 } } ] }""");
            helper.assertTrue(loaded.entries().containsKey(Items.STONE), "its settings are checked like the market's own");
            helper.assertTrue(!loaded.entries().containsKey(Items.DIRT) && !loaded.entries().containsKey(Items.SAND), "bad settings refused");
            helper.assertTrue(loaded.problems().stream().anyMatch(p -> p.message().contains("depth must be a number from 1 to 1000000")),
                    "says why: " + loaded.problems());

            CatalogEntry entry = iron(new PricingSpec(RecentDemandProvider.ID, JsonParser.parseString("{\"depth\": 50}").getAsJsonObject()),
                    Optional.empty(), Optional.empty());
            helper.assertValueEqual(RoundTrips.check(entry), Optional.empty(), "the example's round trips can't pay");
            PricingEngine.Priced priced = PricingEngine.simulated(entry, ProviderState.EMPTY, OptionalLong.of(100));
            helper.assertTrue(PricingEngine.lowestUnitCharge(priced).orElseThrow().signum() > 0, "it gives add-ons a lowest price");
            withEntry(entry, () -> {
                MarketFixture f = new MarketFixture(helper);
                // The provider reads the last hour's trading in iron, which other tests in this world add to: start
                // from none, or iron may already sit at its floor.
                variableeconomy.market.data.MarketActivity.get(f.player.server).forget(key(Items.IRON_INGOT));
                f.setStock(Items.IRON_INGOT, 1_000);
                f.deposit(100_000);
                long before = f.quote(Items.IRON_INGOT).buyPrice();
                f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 20, ANY_PRICE), Result.OK);
                helper.assertTrue(f.quote(Items.IRON_INGOT).buyPrice() > before, "buying raised its price");
                f.assertResult(MarketService.trySell(f.player, Items.IRON_INGOT, 20, ANY_PRICE), Result.OK);
                helper.assertTrue(f.balance() <= 100_000, "selling them back doesn't pay: " + f.balance());
            });
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void aMissingProviderFallsBackAndKeepsItsState(GameTestHelper helper) {
        ResourceLocation missing = ResourceLocation.fromNamespaceAndPath("examplemod", "not_installed");
        MarketCatalog.Loaded loaded = loadOne("""
                { "entries": [ { "item": "minecraft:stone", "base_price": 10,
                                 "pricing": { "provider": "examplemod:not_installed", "depth": 5 } } ] }""");
        helper.assertTrue(loaded.entries().containsKey(Items.STONE), "an item naming another mod's provider stays listed");
        CatalogEntry entry = iron(new PricingSpec(missing, JsonParser.parseString("{\"depth\": 5}").getAsJsonObject()), Optional.empty(), Optional.empty());
        helper.assertValueEqual(PricingEngine.missingProvider(entry), Optional.of(missing), "known to be missing");
        helper.assertTrue(PricingEngine.providerFor(entry) == PricingEngine.fallbackProvider(), "priced with the server default");
        withEntry(entry, () -> {
            MarketFixture f = new MarketFixture(helper);
            f.setStock(Items.IRON_INGOT, 100);
            f.deposit(10_000);
            long now = MarketStockData.now(f.player.server);
            f.market.setPrice(key(Items.IRON_INGOT), new MarketStockData.StoredPrice(missing, ProviderState.of("x", 3), now));
            f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 5, ANY_PRICE), Result.OK);
            helper.assertValueEqual(f.market.price(key(Items.IRON_INGOT), missing).map(MarketStockData.StoredPrice::state),
                    Optional.of(ProviderState.of("x", 3)), "the missing provider's state waits for it");
            f.market.resetFactor(key(Items.IRON_INGOT));
        });
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void switchingBackFindsTheOldState(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        f.setStock(Items.IRON_INGOT, 1_000);
        f.deposit(100_000);
        f.market.setFactor(key(Items.IRON_INGOT), 0.6, MarketStockData.now(f.player.server));
        withEntry(iron(new PricingSpec(Providers.SUPPLY_DEMAND.id(), new JsonObject()), Optional.empty(), Optional.empty()), () ->
                f.assertResult(MarketService.tryBuy(f.player, Items.IRON_INGOT, 5, ANY_PRICE), Result.OK));
        helper.assertValueEqual(f.market.price(key(Items.IRON_INGOT)).orElseThrow().provider(), Providers.SUPPLY_DEMAND.id(),
                "supply_demand traded and wrote its state");
        helper.assertTrue(Math.abs(f.quote(Items.IRON_INGOT).factor() - 0.6) < 0.01, "price_factor picks up its kept state: "
                + f.quote(Items.IRON_INGOT).factor());
        f.market.resetFactor(key(Items.IRON_INGOT));
        helper.assertTrue(f.market.price(key(Items.IRON_INGOT), Providers.SUPPLY_DEMAND.id()).isEmpty()
                && f.market.price(key(Items.IRON_INGOT), Providers.PRICE_FACTOR.id()).isEmpty(), "a reset clears both");
        helper.succeed();
    }

    private static List<String> diagnose(MarketFixture f, CatalogEntry entry) {
        return MarketDiagnostics.run(loadOne("{ \"entries\": [] }"), List.of(entry), item -> FieldSource.NONE, Map.of(),
                MarketOverrides.Snapshot.EMPTY, f.market, MarketStockData.now(f.player.server), tag -> List.of())
                .stream().map(MarketDiagnostics.Finding::message).toList();
    }

    @GameTest(template = EMPTY)
    public static void diagnoseNamesPricingProblems(GameTestHelper helper) {
        MarketFixture f = new MarketFixture(helper);
        List<String> noBound = diagnose(f, iron(formula("{\"formula\": \"base_price\"}"), Optional.empty(), Optional.empty()));
        helper.assertTrue(noBound.stream().anyMatch(m -> m.contains("gives no lowest price")), "a formula has no lowest price: " + noBound);
        CatalogEntry bounded = iron(formula("{\"formula\": \"base_price\"}"), Optional.of(5.0), Optional.empty());
        helper.assertTrue(diagnose(f, bounded).stream().noneMatch(m -> m.contains("gives no lowest price")), "min_price gives it one");
        helper.assertValueEqual(PricingEngine.lowestUnitCharge(PricingEngine.simulated(bounded, ProviderState.EMPTY, OptionalLong.of(10)))
                .orElseThrow().compareTo(BigDecimal.valueOf(5)), 0, "add-ons get min_price");

        List<String> upsideDown = diagnose(f, iron(formula("{\"buy_formula\": \"base_price\", \"sell_formula\": \"base_price * 1.5\"}"),
                Optional.empty(), Optional.empty()));
        helper.assertTrue(upsideDown.stream().anyMatch(m -> m.contains("pays more for a unit than it charges")), "warned: " + upsideDown);

        ResourceLocation missing = ResourceLocation.fromNamespaceAndPath("examplemod", "not_installed");
        List<String> gone = diagnose(f, iron(new PricingSpec(missing, new JsonObject()), Optional.empty(), Optional.empty()));
        helper.assertTrue(gone.stream().anyMatch(m -> m.contains("isn't installed")), "a missing provider: " + gone);

        List<String> broken = diagnose(f, iron(formula("{\"formula\": \"base_price / (stock - stock)\"}"), Optional.empty(), Optional.empty()));
        helper.assertTrue(broken.stream().anyMatch(m -> m.contains("round trip") && m.contains("pricing fails")), "a failing formula: " + broken);
        helper.succeed();
    }

    @GameTest(template = EMPTY)
    public static void theAdminCanSeeHowAnItemIsPriced(GameTestHelper helper) {
        String iron = "minecraft:iron_ingot";
        List<String> explained = runCommand(helper, "market admin pricing " + iron + " 10");
        helper.assertTrue(explained.get(0).startsWith(iron + " is priced by price_factor (from "), "the provider and layer: " + explained);
        for (String part : List.of("  state: ", "  inputs: base 32", "  provider gives: ", "  checks: ", "  next unit: ", "  10 units: selling pays ")) {
            helper.assertTrue(explained.stream().anyMatch(line -> line.startsWith(part)), "shows " + part + ": " + explained);
        }
        helper.assertTrue(runCommand(helper, "market admin pricing test " + iron + " base_price * 2").get(0).endsWith("(as a sale): 64"),
                "a formula tried against iron");
        helper.assertTrue(runCommand(helper, "market admin pricing test " + iron + " base_price / 0").get(0).contains("not a price"),
                "a formula that gives no price");
        helper.assertTrue(runCommand(helper, "market admin pricing test " + iron + " base_price +").get(0).contains("doesn't parse"),
                "a formula that doesn't parse");
        helper.assertTrue(runCommand(helper, "market admin pricing providers").stream().anyMatch(line -> line.startsWith("  expression — Formula")),
                "the providers are listed");
        helper.succeed();
    }
}
