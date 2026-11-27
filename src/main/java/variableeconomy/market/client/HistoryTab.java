package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import variableeconomy.market.data.TradeHistory;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.TradeLog;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * History: the player's own recent trades with the market, newest first, in three sub-tabs: all, bought and sold. Each
 * row shows the item, whether it was bought or sold, how many, the average price of one unit, the total, and the date
 * and time (on the player's clock). The search narrows it; clicking a trade opens the item in Browse.
 */
final class HistoryTab extends Tab {
    private final List<TradeHistory.Trade> shown = new ArrayList<>();
    private final ScrollList list = new ScrollList(shown::size);
    private int top;

    HistoryTab(MarketScreen screen) {
        super(screen);
    }

    @Override
    Component label() {
        return Component.translatable("screen.variable_economy_market.tab.history");
    }

    @Override
    List<Component> subTabs() {
        return List.of(Component.translatable("screen.variable_economy_market.history.all"),
                Component.translatable("screen.variable_economy_market.history.bought"),
                Component.translatable("screen.variable_economy_market.history.sold"));
    }

    @Override
    void selectSubTab(int index) {
        super.selectSubTab(index);
        list.reset();
    }

    @Override
    void shown() {
        PacketDistributor.sendToServer(new MarketPayloads.TradesRequest());
    }

    @Override
    void init(int left, int top, int right, int bottom) {
        this.top = top;
        list.place(left, top + CatalogList.HEADER, right - left, bottom - top - CatalogList.HEADER);
    }

    private TradeLog.Kind kind() {
        return TradeLog.Kind.values()[subTab];
    }

    @Override
    void rebuild(String query) {
        shown.clear();
        MarketPayloads.Trades received = ClientMarketState.trades();
        if (received != null) {
            for (TradeHistory.Trade trade : TradeLog.filter(received.trades(), kind())) {
                if (MarketScreen.matches(trade.item(), query)) {
                    shown.add(trade);
                }
            }
        }
        list.clamp();
    }

    @Override
    boolean clicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        if (list.clicked(mouseX, mouseY)) {
            return true;
        }
        int index = list.rowAt(mouseX, mouseY);
        if (index >= 0) {
            screen.click();
            screen.openBrowse(shown.get(index).item());
            return true;
        }
        return false;
    }

    @Override
    boolean scrolled(double mouseX, double mouseY, double amount) {
        return list.scrolled(mouseX, mouseY, amount);
    }

    @Override
    boolean dragged(double mouseY) {
        return list.dragged(mouseY);
    }

    @Override
    boolean released() {
        return list.released();
    }

    @Override
    void render(GuiGraphics graphics, int mouseX, int mouseY) {
        int left = list.left;
        int whenRight = list.right() - 2;
        int totalRight = whenRight - 78;
        // The unit price only where there's room for it.
        boolean unitShown = list.width >= 330;
        int unitRight = totalRight - 64;
        int quantityRight = (unitShown ? unitRight : totalRight) - 60;
        int kindLeft = quantityRight - 86;
        graphics.drawString(screen.font(), Component.translatable("screen.variable_economy_market.col.item"), left + 22, top, TEXT_DIM, false);
        graphics.drawString(screen.font(), Component.translatable("screen.variable_economy_market.col.trade"), kindLeft, top, TEXT_DIM, false);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.quantity"), quantityRight, top, TEXT_DIM);
        if (unitShown) {
            screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.each"), unitRight, top, TEXT_DIM);
        }
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.total"), totalRight, top, TEXT_DIM);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.date"), whenRight, top, TEXT_DIM);

        ZoneId zone = ZoneId.systemDefault();
        int hovered = list.rowAt(mouseX, mouseY);
        for (int i = list.first(); i < list.end(); i++) {
            TradeHistory.Trade trade = shown.get(i);
            list.rowBackground(graphics, i, false, hovered);
            int rowY = list.rowTop(i);
            int textY = rowY + 5;
            graphics.renderItem(MarketScreen.stack(trade.item()), left + 2, rowY + 1);
            screen.drawClipped(graphics, displayName(trade.item()), left + 22, textY, kindLeft - 4 - left - 22, TEXT);
            graphics.drawString(screen.font(), Component.translatable(trade.buy() ? "screen.variable_economy_market.history.kind.bought"
                    : "screen.variable_economy_market.history.kind.sold"), kindLeft, textY, trade.buy() ? TEXT_MONEY : TEXT_GOOD, false);
            screen.drawRight(graphics, Component.literal(PriceFormat.amount(trade.quantity())), quantityRight, textY, TEXT);
            if (unitShown) {
                screen.drawRight(graphics, Component.literal(PriceFormat.decimal(TradeLog.unitPrice(trade))), unitRight, textY, TEXT_DIM);
            }
            screen.drawRight(graphics, Component.literal((trade.buy() ? "-" : "+") + PriceFormat.amount(trade.total())),
                    totalRight, textY, trade.buy() ? TEXT_MONEY : TEXT_GOOD);
            screen.drawRight(graphics, Component.literal(TradeLog.when(trade, zone)), whenRight, textY, TEXT_DIM);
        }
        list.renderScrollbar(graphics);
        if (shown.isEmpty()) {
            screen.drawEmpty(graphics, Component.translatable(ClientMarketState.trades() == null
                    ? "screen.variable_economy_market.trades.loading" : "screen.variable_economy_market.trades.none"), left, list.top, list.width);
        }
    }

    @Override
    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        int index = list.rowAt(mouseX, mouseY);
        if (index < 0) {
            return;
        }
        TradeHistory.Trade trade = shown.get(index);
        screen.showTooltip(graphics, List.of(
                Component.translatable(trade.buy() ? "screen.variable_economy_market.trades.bought" : "screen.variable_economy_market.trades.sold",
                        PriceFormat.amount(trade.quantity()), displayName(trade.item())),
                Component.translatable("screen.variable_economy_market.history.each",
                        PriceFormat.money(PriceFormat.decimal(TradeLog.unitPrice(trade)))).withColor(TEXT_DIM),
                Component.translatable("screen.variable_economy_market.history.total",
                        PriceFormat.money(PriceFormat.amount(trade.total()))).withColor(trade.buy() ? TEXT_MONEY : TEXT_GOOD),
                Component.translatable("screen.variable_economy_market.trades.row_hint").withColor(TEXT_DIM)), mouseX, mouseY);
    }
}
