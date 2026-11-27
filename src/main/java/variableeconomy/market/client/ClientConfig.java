package variableeconomy.market.client;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Per-player settings, in {@code config/variable_economy_market-client.toml}. */
public final class ClientConfig {
    /** The config's file name. */
    public static final String FILE = "variable_economy_market-client.toml";
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue SHOW_SELL_PRICE;
    public static final ModConfigSpec.BooleanValue CONFIRM_PURCHASES;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        SHOW_SELL_PRICE = builder
                .comment("Show an item's market value in its tooltip, wherever the item appears.")
                .define("show_sell_price_in_tooltips", true);
        CONFIRM_PURCHASES = builder
                .comment("Ask to confirm each purchase in the market screen before it's made.")
                .define("confirm_purchases", true);
        SPEC = builder.build();
    }

    private ClientConfig() {
    }

    public static boolean confirmPurchases() {
        return !SPEC.isLoaded() || CONFIRM_PURCHASES.get();
    }

    public static boolean showSellPrice() {
        return !SPEC.isLoaded() || SHOW_SELL_PRICE.get();
    }
}
