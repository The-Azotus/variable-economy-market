package variableeconomy.market;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import variableeconomy.market.stock.Overflow;
import variableeconomy.market.stock.StockPolicy;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The market's server settings. They come from {@code config/variable_economy_market-server.toml},
 * whose keys are named below; {@link MarketConfig} installs them when the mod is constructed. A server config only
 * loads when a server starts, so until then each value is the config's default.
 */
public final class MarketSettings {
    /** Where the values come from. */
    public interface Source {
        /**
         * Whether players without operator permission must use a block, not commands (access_mode BLOCK_ONLY).
         *
         * @return the value
         */
        boolean blockOnly();

        /**
         * The largest quantity one trade may move (max_quantity_per_request).
         *
         * @return the value
         */
        int maxQuantityPerRequest();

        /**
         * The default sell impact (pricing.sell_impact).
         *
         * @return the value
         */
        double sellImpact();

        /**
         * The default buy impact (pricing.buy_impact).
         *
         * @return the value
         */
        double buyImpact();

        /**
         * The default recovery per step (pricing.recovery).
         *
         * @return the value
         */
        double recovery();

        /**
         * Game ticks per recovery step (pricing.interval_ticks).
         *
         * @return the value
         */
        int intervalTicks();

        /**
         * The default price floor (pricing.floor).
         *
         * @return the value
         */
        double floor();

        /**
         * The default price ceiling (pricing.ceiling).
         *
         * @return the value
         */
        double ceiling();

        /** @return the pricing provider of items that name none (pricing.provider) */
        String pricingProvider();

        /** @return the default markup (defaults.markup) */
        double markup();

        /** @return the default sell fee (defaults.sell_fee) */
        double sellFee();

        /** @return whether players may sell an item unless something says otherwise (defaults.can_sell) */
        boolean canSell();

        /** @return whether players may buy an item unless something says otherwise (defaults.can_buy) */
        boolean canBuy();

        /** @return whether supply and demand move prices unless something says otherwise (defaults.dynamic) */
        boolean dynamic();

        /** @return the class an entry naming none gets, or empty for none (defaults.default_class) */
        String defaultClass();

        /** @return the default stock policy (stock.policy) */
        StockPolicy stockPolicy();

        /** @return the default start stock (stock.start_stock) */
        long startStock();

        /** @return the default minimum stock (stock.min_stock) */
        long minStock();

        /** @return the default maximum stock, or -1 for none (stock.max_stock) */
        long maxStock();

        /** @return what a sale above the maximum stock does by default (stock.overflow) */
        Overflow overflow();

        /** @return whether a purchase above the available stock buys what there is (transactions.partial_purchases) */
        boolean partialPurchases();

        /** @return whether players may sell many items at once from the screen (transactions.bulk_selling) */
        boolean bulkSelling();

        /** @return the screen's categories, in order (browse.categories) */
        List<String> categories();

        /** @return creative tabs standing in for categories, as category=tab (browse.creative_tab_fallback) */
        List<String> creativeTabFallback();
    }

    /** The category holding every item in no other category. */
    public static final String MISCELLANEOUS = "miscellaneous";

    private static volatile Source source;

    private MarketSettings() {
    }

    /** Installs where the values come from. Once, while the mod is constructed. */
    public static void install(Source values) {
        source = Objects.requireNonNull(values, "values");
    }

    private static Source source() {
        Source installed = source;
        if (installed == null) {
            throw new IllegalStateException("MarketSettings isn't installed yet");
        }
        return installed;
    }

    /** Whether players without operator permission must use a block, not commands (access_mode BLOCK_ONLY). */
    public static boolean blockOnly() {
        return source().blockOnly();
    }

    /** The largest quantity one trade may move (max_quantity_per_request). */
    public static int maxQuantityPerRequest() {
        return source().maxQuantityPerRequest();
    }

    /** The default sell impact (pricing.sell_impact). */
    public static double sellImpact() {
        return source().sellImpact();
    }

    /** The default buy impact (pricing.buy_impact). */
    public static double buyImpact() {
        return source().buyImpact();
    }

    /** The default recovery per step (pricing.recovery). */
    public static double recovery() {
        return source().recovery();
    }

    /** Game ticks per recovery step (pricing.interval_ticks). */
    public static int intervalTicks() {
        return source().intervalTicks();
    }

    /** The default price floor (pricing.floor). */
    public static double floor() {
        return source().floor();
    }

    /** The default price ceiling (pricing.ceiling). */
    public static double ceiling() {
        return source().ceiling();
    }

    /** The pricing provider of items that name none (pricing.provider). */
    public static String pricingProvider() {
        return source().pricingProvider();
    }

    /** The default markup (defaults.markup). */
    public static double markup() {
        return source().markup();
    }

    /** The default sell fee (defaults.sell_fee). */
    public static double sellFee() {
        return source().sellFee();
    }

    /** Whether players may sell an item unless something says otherwise (defaults.can_sell). */
    public static boolean canSell() {
        return source().canSell();
    }

    /** Whether players may buy an item unless something says otherwise (defaults.can_buy). */
    public static boolean canBuy() {
        return source().canBuy();
    }

    /** Whether supply and demand move prices unless something says otherwise (defaults.dynamic). */
    public static boolean dynamic() {
        return source().dynamic();
    }

    /** The class an entry naming none gets, or empty for none (defaults.default_class). */
    public static String defaultClass() {
        return source().defaultClass();
    }

    /** The default stock policy (stock.policy). */
    public static StockPolicy stockPolicy() {
        return source().stockPolicy();
    }

    /** The default start stock (stock.start_stock). */
    public static long startStock() {
        return source().startStock();
    }

    /** The default minimum stock (stock.min_stock). */
    public static long minStock() {
        return source().minStock();
    }

    /** The default maximum stock, or -1 for none (stock.max_stock). */
    public static long maxStock() {
        return source().maxStock();
    }

    /** What a sale above the maximum stock does by default (stock.overflow). */
    public static Overflow overflow() {
        return source().overflow();
    }

    /** Whether a purchase above the available stock buys what there is (transactions.partial_purchases). */
    public static boolean partialPurchases() {
        return source().partialPurchases();
    }

    /** Whether players may sell many items at once from the screen (transactions.bulk_selling). */
    public static boolean bulkSelling() {
        return source().bulkSelling();
    }

    /** The screen's categories, in order (browse.categories). */
    public static List<String> categories() {
        return source().categories();
    }

    /** Creative tabs standing in for categories, as {@code category=tab} (browse.creative_tab_fallback). */
    public static List<String> creativeTabFallback() {
        return source().creativeTabFallback();
    }

    /**
     * The item tag a category stands for: a plain name is {@code variable_economy_market:category/<name>}, a full ID is
     * itself; empty for an entry that isn't a valid ID. {@link #MISCELLANEOUS} also holds every item in no other category.
     */
    public static Optional<ResourceLocation> categoryTag(String category) {
        if (category.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(category.contains(":") ? ResourceLocation.tryParse(category)
                : ResourceLocation.tryBuild(MarketModule.MOD_ID, "category/" + category));
    }

    /** Whether {@code source} may use the market's commands: always for operators and the console, otherwise unless block-only. */
    public static boolean commandsAllowed(CommandSourceStack source) {
        return commandsAllowed(blockOnly(), source.hasPermission(Commands.LEVEL_GAMEMASTERS));
    }

    /** Whether {@code player} may use the market's commands. */
    public static boolean commandsAllowed(Player player) {
        return commandsAllowed(blockOnly(), player.hasPermissions(Commands.LEVEL_GAMEMASTERS));
    }

    /** Operators always may; everyone else unless the server is block-only. */
    public static boolean commandsAllowed(boolean blockOnly, boolean operator) {
        return operator || !blockOnly;
    }
}
