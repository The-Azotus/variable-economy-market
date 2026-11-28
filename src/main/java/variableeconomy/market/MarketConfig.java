package variableeconomy.market;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.ModConfigSpec;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;

import java.util.List;

/**
 * The market's server config, {@code config/variable_economy_market-server.toml}, loaded when a server starts. The
 * pricing values are server-wide defaults; catalog entries and file defaults can override all of them except the
 * recovery interval. {@link #install} hands its values to {@link MarketSettings}, which the rest of the market reads.
 */
public final class MarketConfig {
    /** The config's file name. */
    public static final String FILE = "variable_economy_market-server.toml";
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.EnumValue<AccessMode> ACCESS_MODE;
    public static final ModConfigSpec.IntValue MAX_QUANTITY_PER_REQUEST;
    public static final ModConfigSpec.DoubleValue SELL_IMPACT;
    public static final ModConfigSpec.DoubleValue BUY_IMPACT;
    public static final ModConfigSpec.DoubleValue RECOVERY;
    public static final ModConfigSpec.IntValue INTERVAL_TICKS;
    public static final ModConfigSpec.DoubleValue FLOOR;
    public static final ModConfigSpec.DoubleValue CEILING;
    public static final ModConfigSpec.ConfigValue<String> PRICING_PROVIDER;
    public static final ModConfigSpec.DoubleValue MARKUP;
    public static final ModConfigSpec.DoubleValue SELL_FEE;
    public static final ModConfigSpec.BooleanValue CAN_SELL;
    public static final ModConfigSpec.BooleanValue CAN_BUY;
    public static final ModConfigSpec.BooleanValue DYNAMIC;
    public static final ModConfigSpec.ConfigValue<String> DEFAULT_CLASS;
    public static final ModConfigSpec.EnumValue<StockPolicy> STOCK_POLICY;
    public static final ModConfigSpec.LongValue START_STOCK;
    public static final ModConfigSpec.LongValue MIN_STOCK;
    public static final ModConfigSpec.LongValue MAX_STOCK;
    public static final ModConfigSpec.EnumValue<Overflow> OVERFLOW;
    public static final ModConfigSpec.BooleanValue PARTIAL_PURCHASES;
    public static final ModConfigSpec.BooleanValue BULK_SELLING;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> CATEGORIES;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> CREATIVE_TAB_FALLBACK;

    /** The categories the screen offers by default, in order; each but the last is an item tag of the market's. */
    public static final List<String> DEFAULT_CATEGORIES = List.of("building_blocks", "ores_and_minerals", "farming_and_food",
            "weapons_and_armor", "tools_and_equipment", "mob_drops", "redstone_and_technology", "potions_and_brewing",
            MarketSettings.MISCELLANEOUS);
    /** Which category an item in no category tag gets from the creative tab it's in, by default. */
    public static final List<String> DEFAULT_CREATIVE_TAB_FALLBACK = List.of("building_blocks=minecraft:building_blocks",
            "building_blocks=minecraft:colored_blocks", "building_blocks=minecraft:natural_blocks",
            "farming_and_food=minecraft:food_and_drinks", "weapons_and_armor=minecraft:combat",
            "tools_and_equipment=minecraft:tools_and_utilities", "redstone_and_technology=minecraft:redstone_blocks");

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        ACCESS_MODE = builder
                .comment("How players reach the market.",
                        "COMMAND_AND_BLOCK: the /market commands or the Market Terminal.",
                        "BLOCK_ONLY: only the Market Terminal. Players without operator permission (level 2) can't open the",
                        "market or trade by command; operators and the console always can.")
                .defineEnum("access_mode", AccessMode.COMMAND_AND_BLOCK);
        MAX_QUANTITY_PER_REQUEST = builder
                .comment("Largest quantity a single buy or sell request may move. Larger orders are rejected with TOO_LARGE.")
                .defineInRange("max_quantity_per_request", 640, 1, 1_000_000);

        builder.comment("Pricing. The values below are the price_factor provider's: each item has a price factor s,",
                "starting at 1.0. They're defaults; catalog entries may override them (except interval_ticks).").push("pricing");
        PRICING_PROVIDER = builder
                .comment("The pricing provider of items that don't name one: price_factor (supply and demand, the default),",
                        "fixed, stock_based or supply_demand. See the admin guide's Pricing providers.")
                .define("provider", "price_factor");
        SELL_IMPACT = builder
                .comment("Each unit sold multiplies s by (1 - sell_impact).")
                .defineInRange("sell_impact", 0.0005, 0.0, 0.5);
        BUY_IMPACT = builder
                .comment("Each unit bought multiplies s by (1 + buy_impact). Keep it no higher than the smallest markup,",
                        "and no higher than sell_impact / (1 - sell_impact), or buying and reselling can make a profit.",
                        "Don't set it far below sell_impact either, or selling and buying back can. Equal values are safe;",
                        "the server log warns at startup about any item whose settings allow a profitable round trip.")
                .defineInRange("buy_impact", 0.0005, 0.0, 0.5);
        RECOVERY = builder
                .comment("Fraction of the distance back to 1.0 that s recovers at each interval step.")
                .defineInRange("recovery", 0.05, 0.0, 1.0);
        INTERVAL_TICKS = builder
                .comment("Game ticks per recovery step (20 ticks = 1 second). Steps happen server-wide at multiples",
                        "of this value, so prices only change when someone trades or at a step.")
                .defineInRange("interval_ticks", 1200, 1, 1_728_000);
        FLOOR = builder
                .comment("Lowest s can fall to from selling.")
                .defineInRange("floor", 0.2, 0.001, 1.0);
        CEILING = builder
                .comment("Highest s can rise to from buying.")
                .defineInRange("ceiling", 5.0, 1.0, 1000.0);
        builder.pop();

        builder.comment("Defaults for every listed item. An item class, a catalog file, a tag rule or an item edit",
                "overrides each of them for the items it covers.").push("defaults");
        MARKUP = builder
                .comment("Added on top when the market sells: 0.5 means buyers pay 150% of the price.")
                .defineInRange("markup", 0.5, 0.0, 1000.0);
        SELL_FEE = builder
                .comment("Fraction kept back from what the market pays sellers. Nobody receives it.")
                .defineInRange("sell_fee", 0.0, 0.0, 0.99);
        CAN_SELL = builder
                .comment("Whether players may sell listed items to the market.")
                .define("can_sell", true);
        CAN_BUY = builder
                .comment("Whether players may buy listed items from the market.")
                .define("can_buy", true);
        DYNAMIC = builder
                .comment("Whether supply and demand move prices. false keeps every price at its base.")
                .define("dynamic", true);
        DEFAULT_CLASS = builder
                .comment("The item class of entries that name none, such as \"common_resource\". Empty for none.")
                .define("default_class", "");
        builder.pop();

        builder.comment("Stock. FINITE: the market holds a stock, may restock, and keeps min_stock back.",
                "PLAYER_SUPPLIED: only what players sell is in stock; it never restocks.",
                "UNLIMITED: always in stock, and what players sell leaves the game.").push("stock");
        STOCK_POLICY = builder
                .comment("The stock policy of items that don't set one.")
                .defineEnum("policy", StockPolicy.FINITE);
        START_STOCK = builder
                .comment("Stock an item gets the first time it's listed.")
                .defineInRange("start_stock", 0L, 0L, Long.MAX_VALUE);
        MIN_STOCK = builder
                .comment("FINITE only: players can't buy the stock below this.")
                .defineInRange("min_stock", 0L, 0L, Long.MAX_VALUE);
        MAX_STOCK = builder
                .comment("The most the market holds of an item; -1 for no limit.")
                .defineInRange("max_stock", -1L, -1L, Long.MAX_VALUE);
        OVERFLOW = builder
                .comment("What a sale above max_stock does. REFUSE: it's refused and nothing changes.",
                        "DESTROY: it's paid in full, and the stock stops at the maximum.")
                .defineEnum("overflow", Overflow.REFUSE);
        builder.pop();

        builder.push("transactions");
        PARTIAL_PURCHASES = builder
                .comment("A purchase of more than is in stock buys what there is, instead of being refused.")
                .define("partial_purchases", false);
        BULK_SELLING = builder
                .comment("Whether players may sell from the market screen's Shipping Bin: many items at once, all or nothing.")
                .define("bulk_selling", true);
        builder.pop();

        builder.push("browse");
        CATEGORIES = builder
                .comment("The categories the market screen offers, in order. Each is an item tag: a plain name like",
                        "\"building_blocks\" is the tag variable_economy_market:category/building_blocks (the market ships these, and a",
                        "datapack can change them), and a full ID like \"c:ores\" is that tag. An item may be in several.",
                        "\"" + MarketSettings.MISCELLANEOUS + "\" is every item in no other category. Categories only group items on screen;",
                        "prices come from item classes. On screen a plain name is called by the translation",
                        "screen.variable_economy_market.category.<name>, and a full ID by tag.item.<namespace>.<path, with / as .>,",
                        "as mods name their tags; or else by its last word.")
                .defineListAllowEmpty("categories", DEFAULT_CATEGORIES, () -> "", MarketConfig::validCategory);
        CREATIVE_TAB_FALLBACK = builder
                .comment("For an item in none of the category tags: the category it gets from a creative tab it's on, as",
                        "\"category=creative_tab_id\" (the category as written above). Lets modded items whose mods use no common",
                        "tags still be sorted; add a mod's own tabs here, such as \"tools_and_equipment=examplemod:tools\".")
                .defineListAllowEmpty("creative_tab_fallback", DEFAULT_CREATIVE_TAB_FALLBACK, () -> "", MarketConfig::validFallback);
        builder.pop();

        SPEC = builder.build();

        java.util.Map<String, ModConfigSpec.ConfigValue<?>> options = new java.util.LinkedHashMap<>();
        for (ModConfigSpec.ConfigValue<?> value : List.<ModConfigSpec.ConfigValue<?>>of(ACCESS_MODE, MAX_QUANTITY_PER_REQUEST,
                PRICING_PROVIDER, SELL_IMPACT, BUY_IMPACT, RECOVERY, INTERVAL_TICKS, FLOOR, CEILING, MARKUP, SELL_FEE, CAN_SELL,
                CAN_BUY, DYNAMIC, DEFAULT_CLASS, STOCK_POLICY, START_STOCK, MIN_STOCK, MAX_STOCK, OVERFLOW, PARTIAL_PURCHASES,
                BULK_SELLING, CATEGORIES, CREATIVE_TAB_FALLBACK)) {
            options.put(String.join(".", value.getPath()), value);
        }
        OPTIONS = java.util.Collections.unmodifiableMap(options);
    }

    /**
     * Every option by its key ({@code pricing.floor}), in the file's order: what {@code /market admin config} shows and
     * changes.
     */
    public static final java.util.Map<String, ModConfigSpec.ConfigValue<?>> OPTIONS;

    private MarketConfig() {
    }

    /** Hands {@link MarketSettings} its values. Once, while the mod is constructed. */
    public static void install() {
        MarketSettings.install(new MarketSettings.Source() {
            @Override
            public boolean blockOnly() {
                return accessMode() == AccessMode.BLOCK_ONLY;
            }

            @Override
            public int maxQuantityPerRequest() {
                return MarketConfig.maxQuantityPerRequest();
            }

            @Override
            public double sellImpact() {
                return MarketConfig.sellImpact();
            }

            @Override
            public double buyImpact() {
                return MarketConfig.buyImpact();
            }

            @Override
            public double recovery() {
                return MarketConfig.recovery();
            }

            @Override
            public int intervalTicks() {
                return MarketConfig.intervalTicks();
            }

            @Override
            public double floor() {
                return MarketConfig.floor();
            }

            @Override
            public double ceiling() {
                return MarketConfig.ceiling();
            }

            @Override
            public String pricingProvider() {
                return get(PRICING_PROVIDER).trim();
            }

            @Override
            public double markup() {
                return get(MARKUP);
            }

            @Override
            public double sellFee() {
                return get(SELL_FEE);
            }

            @Override
            public boolean canSell() {
                return get(CAN_SELL);
            }

            @Override
            public boolean canBuy() {
                return get(CAN_BUY);
            }

            @Override
            public boolean dynamic() {
                return get(DYNAMIC);
            }

            @Override
            public String defaultClass() {
                return get(DEFAULT_CLASS).trim();
            }

            @Override
            public StockPolicy stockPolicy() {
                return get(STOCK_POLICY);
            }

            @Override
            public long startStock() {
                return get(START_STOCK);
            }

            @Override
            public long minStock() {
                return get(MIN_STOCK);
            }

            @Override
            public long maxStock() {
                return get(MAX_STOCK);
            }

            @Override
            public Overflow overflow() {
                return get(OVERFLOW);
            }

            @Override
            public boolean partialPurchases() {
                return get(PARTIAL_PURCHASES);
            }

            @Override
            public boolean bulkSelling() {
                return get(BULK_SELLING);
            }

            @Override
            public List<String> categories() {
                return List.copyOf(get(CATEGORIES));
            }

            @Override
            public List<String> creativeTabFallback() {
                return List.copyOf(get(CREATIVE_TAB_FALLBACK));
            }
        });
    }

    /** A category: a plain name or a full tag ID. */
    public static boolean validCategory(Object entry) {
        return entry instanceof String s && MarketSettings.categoryTag(s).isPresent();
    }

    /** {@code category=creative_tab_id}. */
    public static boolean validFallback(Object entry) {
        if (!(entry instanceof String s)) {
            return false;
        }
        int eq = s.indexOf('=');
        return eq > 0 && validCategory(s.substring(0, eq).trim()) && ResourceLocation.tryParse(s.substring(eq + 1).trim()) != null;
    }

    /** Whether players reach the market by command and block, or by block only. */
    public enum AccessMode { COMMAND_AND_BLOCK, BLOCK_ONLY }

    // A server config only loads when a server starts, so each getter falls back to the default before then.

    /** A value, or its default before the config has loaded. */
    public static <T> T get(ModConfigSpec.ConfigValue<T> value) {
        return SPEC.isLoaded() ? value.get() : value.getDefault();
    }

    public static AccessMode accessMode() {
        return SPEC.isLoaded() ? ACCESS_MODE.get() : ACCESS_MODE.getDefault();
    }

    public static int maxQuantityPerRequest() {
        return SPEC.isLoaded() ? MAX_QUANTITY_PER_REQUEST.get() : MAX_QUANTITY_PER_REQUEST.getDefault();
    }

    public static double sellImpact() {
        return SPEC.isLoaded() ? SELL_IMPACT.get() : SELL_IMPACT.getDefault();
    }

    public static double buyImpact() {
        return SPEC.isLoaded() ? BUY_IMPACT.get() : BUY_IMPACT.getDefault();
    }

    public static double recovery() {
        return SPEC.isLoaded() ? RECOVERY.get() : RECOVERY.getDefault();
    }

    public static int intervalTicks() {
        return SPEC.isLoaded() ? INTERVAL_TICKS.get() : INTERVAL_TICKS.getDefault();
    }

    public static double floor() {
        return SPEC.isLoaded() ? FLOOR.get() : FLOOR.getDefault();
    }

    public static double ceiling() {
        return SPEC.isLoaded() ? CEILING.get() : CEILING.getDefault();
    }
}
