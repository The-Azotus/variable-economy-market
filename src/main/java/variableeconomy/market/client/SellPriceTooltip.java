package variableeconomy.market.client;

import variableeconomy.core.api.CoreApi;
import variableeconomy.market.network.MarketPayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

import java.math.RoundingMode;

/**
 * Adds "Value: X bits" to the tooltip of every item the market buys, wherever it
 * appears, with the whole stack's value on a stack. It shows at 0 stock too, since the value doesn't depend on stock.
 * Items the market doesn't buy (not listed, selling disabled, or a modified copy such as an enchanted one) get no line.
 */
public final class SellPriceTooltip {
    private static final int GOLD = 0xF2C94C;

    private SellPriceTooltip() {
    }

    public static void onTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        if (stack.isEmpty() || !ClientConfig.showSellPrice() || Minecraft.getInstance().screen instanceof MarketScreen) {
            return; // The market screen shows its own prices.
        }
        MarketPayloads.Row row = ClientMarketState.rows().get(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if (row == null || !row.canSell() || !CoreApi.isPlain(stack, stack.getItem())) {
            return;
        }
        Component each = PriceFormat.money(PriceFormat.unitPrice(row.exactSellPrice(), RoundingMode.FLOOR));
        // A stack's value is the server's quote (each unit sold lowers the price); until it arrives, the unit price alone.
        java.util.OptionalLong stackTotal = stack.getCount() > 1
                ? ClientMarketState.sellTotal(row.item(), stack.getCount()) : java.util.OptionalLong.empty();
        Component line = stackTotal.isPresent()
                ? Component.translatable("tooltip.variable_economy_market.sell_price_stack", each,
                PriceFormat.amount(stackTotal.getAsLong()), stack.getCount())
                : Component.translatable("tooltip.variable_economy_market.sell_price", each);
        event.getToolTip().add(line.copy().withColor(GOLD));
    }
}
