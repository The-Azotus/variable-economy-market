package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.MarketListing;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * A list of catalog items with their stock and prices, under a header: Browse shows every column, Buy the ones a buyer
 * needs. The tab chooses what's in it (search, category, filter) and the order.
 */
final class CatalogList {
    /** How far the price index must be from 1.0 before a row shows a trend arrow. */
    static final double TREND_THRESHOLD = 0.005;
    static final int HEADER = 12;

    private final MarketScreen screen;
    /** Whether the Sell and Held columns show (Browse) or only stock and the buy price (Buy). */
    private final boolean full;
    final List<MarketPayloads.Row> shown = new ArrayList<>();
    final ScrollList list = new ScrollList(shown::size);
    /** Rows that match but are hidden only for having no stock, and whether there is a search. */
    private int hiddenForStock;
    private boolean searching;
    // Right edges of the columns, from place().
    private int colStock;
    private int colBuy;
    private int colSell;
    private int colHave;
    private int colTrend;
    private int headerY;

    CatalogList(MarketScreen screen, boolean full) {
        this.screen = screen;
        this.full = full;
    }

    /** Fills the box with the header and the list. */
    void place(int x, int y, int w, int h) {
        headerY = y;
        list.place(x, y + HEADER, w, h - HEADER);
        int right = list.right();
        colTrend = right - 10;
        if (full) {
            colHave = right - 13;
            colSell = colHave - 34;
            colBuy = colSell - 42;
        } else {
            colHave = right - 4;
            colBuy = colHave - 34;
            colSell = colBuy;
        }
        colStock = colBuy - 42;
    }

    /**
     * The catalog rows matching {@code query} and {@code also} that {@code filter} shows (every one {@code also} accepts
     * when it's null), in {@code sort}'s order.
     */
    void rebuild(String query, @Nullable MarketListing.Filter filter, MarketListing.Sort sort, Predicate<MarketPayloads.Row> also) {
        shown.clear();
        hiddenForStock = 0;
        searching = !query.isBlank();
        for (MarketPayloads.Row row : ClientMarketState.rows().values()) {
            if (!MarketScreen.matches(row.item(), query) || !also.test(row)) {
                continue;
            }
            if (filter == null || MarketListing.shows(filter, row, ClientMarketState.held(row.item()))) {
                shown.add(row);
            } else if (MarketListing.hiddenForStock(filter, row)) {
                hiddenForStock++;
            }
        }
        shown.sort(MarketListing.order(sort, MarketScreen::displayName, ClientMarketState::traded));
        list.clamp();
    }

    @Nullable
    MarketPayloads.Row rowAt(double mouseX, double mouseY) {
        int index = list.rowAt(mouseX, mouseY);
        return index >= 0 ? shown.get(index) : null;
    }

    void render(GuiGraphics graphics, int mouseX, int mouseY, @Nullable ResourceLocation picked) {
        int left = list.left;
        graphics.drawString(screen.font(), Component.translatable("screen.variable_economy_market.col.item"), left + 22, headerY, TEXT_DIM, false);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.stock"), colStock, headerY, TEXT_DIM);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.buy"), colBuy, headerY, TEXT_DIM);
        if (full) {
            screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.sell"), colSell, headerY, TEXT_DIM);
        }
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.have"), colHave, headerY, TEXT_DIM);

        int hovered = list.rowAt(mouseX, mouseY);
        for (int i = list.first(); i < list.end(); i++) {
            MarketPayloads.Row row = shown.get(i);
            list.rowBackground(graphics, i, row.item().equals(picked), hovered);
            renderRow(graphics, row, list.rowTop(i));
        }
        list.renderScrollbar(graphics);
        if (shown.isEmpty()) {
            String key = ClientMarketState.rows().isEmpty() ? "empty"
                    : hiddenForStock == 0 ? "no_matches"
                    : searching ? "no_matches_in_stock" : "none_in_stock";
            screen.drawEmpty(graphics, Component.translatable("screen.variable_economy_market." + key), left, list.top, list.width);
        }
    }

    private void renderRow(GuiGraphics graphics, MarketPayloads.Row row, int rowY) {
        int left = list.left;
        graphics.renderItem(MarketScreen.stack(row.item()), left + 2, rowY + 1);
        int textY = rowY + 5;
        screen.drawClipped(graphics, displayName(row), left + 22, textY, colStock - 34 - left - 22, TEXT);
        if (row.unlimited()) {
            screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.unlimited_short"), colStock, textY, TEXT_GOOD);
        } else {
            long stock = row.stock().getAsLong();
            screen.drawRight(graphics, Component.literal(PriceFormat.count(stock)), colStock, textY, stock > 0 ? TEXT : TEXT_BAD);
        }
        screen.drawRight(graphics, Component.literal(row.canBuy() ? PriceFormat.unitPrice(row.exactBuyPrice(), RoundingMode.CEILING) : "-"),
                colBuy, textY, row.canBuy() ? TEXT_MONEY : TEXT_DIM);
        if (full) {
            screen.drawRight(graphics, Component.literal(row.canSell() ? PriceFormat.unitPrice(row.exactSellPrice(), RoundingMode.FLOOR) : "-"),
                    colSell, textY, row.canSell() ? TEXT_GOOD : TEXT_DIM);
        }
        int held = ClientMarketState.held(row.item());
        screen.drawRight(graphics, Component.literal(PriceFormat.count(held)), colHave, textY, held > 0 ? TEXT : TEXT_DIM);
        if (full) {
            renderTrend(graphics, row, colTrend, textY);
        }
    }

    /** ▲ when the item trades above its normal price, ▼ below; nothing within half a percent of it. */
    void renderTrend(GuiGraphics graphics, MarketPayloads.Row row, int x, int y) {
        if (row.index() > 1 + TREND_THRESHOLD) {
            graphics.drawString(screen.font(), "▲", x, y, TEXT_BAD, false);
        } else if (row.index() < 1 - TREND_THRESHOLD) {
            graphics.drawString(screen.font(), "▼", x, y, TEXT_GOOD, false);
        }
    }

    /** A row's tooltip: the item's own, plus the exact prices and stock, which the list may abbreviate. */
    List<Component> tooltip(MarketPayloads.Row row) {
        List<Component> lines = new ArrayList<>();
        if (Math.abs(row.index() - 1) > TREND_THRESHOLD) {
            lines.add(Component.translatable("screen.variable_economy_market.tooltip.factor",
                    String.format(Locale.ROOT, "%.1f", row.index() * 100)).withColor(row.index() > 1 ? TEXT_BAD : TEXT_GOOD));
        }
        lines.add(row.canSell()
                ? Component.translatable("screen.variable_economy_market.tooltip.sell",
                        PriceFormat.money(PriceFormat.unitPrice(row.exactSellPrice(), RoundingMode.FLOOR))).withColor(TEXT_GOOD)
                : Component.translatable("screen.variable_economy_market.tooltip.sell_disabled").withColor(TEXT_DIM));
        lines.add(row.canBuy()
                ? Component.translatable("screen.variable_economy_market.tooltip.buy",
                        PriceFormat.money(PriceFormat.unitPrice(row.exactBuyPrice(), RoundingMode.CEILING))).withColor(TEXT_MONEY)
                : Component.translatable("screen.variable_economy_market.tooltip.buy_disabled").withColor(TEXT_DIM));
        lines.add((row.unlimited()
                ? Component.translatable("screen.variable_economy_market.tooltip.unlimited")
                : Component.translatable("screen.variable_economy_market.tooltip.stock", PriceFormat.amount(row.stock().getAsLong())))
                .withColor(TEXT_DIM));
        return screen.tooltip(MarketScreen.stack(row.item()), lines);
    }
}
