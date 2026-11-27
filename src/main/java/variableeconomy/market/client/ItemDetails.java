package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import variableeconomy.market.network.MarketPayloads;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * A picked item's details: its name and mod, both prices for the next unit, its stock, what the player holds, its
 * trading over the last four hours, and a chart of its recent buy and sell prices. Browse and Buy both show it.
 */
final class ItemDetails {
    /** Shortest time span the chart covers, so a fresh history isn't squeezed into one point (4 minutes). */
    private static final long MIN_CHART_TICKS = 4800;
    static final int LINE = 10;
    static final int HEADER = 24;
    private static final int MIN_CHART = 24;
    private static final int MAX_CHART = 110;

    private final MarketScreen screen;
    /** The item and prices the last history request was for, so a price change asks again. */
    @Nullable
    private ResourceLocation historyFor;
    private BigDecimal historyPays;
    private BigDecimal historyCharges;
    private int ticksSinceRequest = 100;
    // Where the chart was last drawn, for its tooltip.
    private int chartLeft;
    private int chartTop;
    private int chartWidth;
    private int chartHeight;
    @Nullable
    private ResourceLocation chartItem;

    ItemDetails(MarketScreen screen) {
        this.screen = screen;
    }

    /** Asks for the item's price history when it's picked or its prices moved, at most twice a second. */
    void tick(@Nullable MarketPayloads.Row row) {
        ticksSinceRequest++;
        if (row == null || ticksSinceRequest < 10) {
            return;
        }
        if (!row.item().equals(historyFor) || !row.pays().equals(historyPays) || !row.charges().equals(historyCharges)) {
            historyFor = row.item();
            historyPays = row.pays();
            historyCharges = row.charges();
            ticksSinceRequest = 0;
            PacketDistributor.sendToServer(new MarketPayloads.HistoryRequest(row.item()));
        }
    }

    /** How many info lines {@link #render} draws below the header. */
    static int infoLines(boolean withActivity) {
        return withActivity ? 6 : 4;
    }

    /**
     * Draws the details between {@code left}, {@code top}, {@code right} and {@code bottom}: header, info lines, and the
     * chart in what's left if {@code withChart} and it fits.
     */
    void render(GuiGraphics graphics, MarketPayloads.Row row, int left, int top, int right, int bottom, boolean withChart) {
        graphics.renderItem(MarketScreen.stack(row.item()), left, top + 2);
        screen.drawClipped(graphics, displayName(row), left + 20, top + 1, right - left - 20, TEXT);
        screen.drawClipped(graphics, MarketScreen.modDisplayName(row.item().getNamespace()), left + 20, top + 11, right - left - 20, TEXT_DIM);

        int y = top + HEADER;
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.buy"),
                Component.literal(row.canBuy() ? PriceFormat.unitPrice(row.exactBuyPrice(), RoundingMode.CEILING)
                        : Component.translatable("screen.variable_economy_market.details.not_sold").getString()),
                row.canBuy() ? TEXT_MONEY : TEXT_DIM, left, right, y);
        y += LINE;
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.sell"),
                Component.literal(row.canSell() ? PriceFormat.unitPrice(row.exactSellPrice(), RoundingMode.FLOOR)
                        : Component.translatable("screen.variable_economy_market.details.not_bought").getString()),
                row.canSell() ? TEXT_GOOD : TEXT_DIM, left, right, y);
        y += LINE;
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.stock"), stockText(row),
                row.unlimited() ? TEXT_GOOD : row.hasStock(1) ? TEXT : TEXT_BAD, left, right, y);
        y += LINE;
        int held = ClientMarketState.held(row.item());
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.held"),
                Component.literal(PriceFormat.amount(held)), held > 0 ? TEXT : TEXT_DIM, left, right, y);
        y += LINE;
        Optional<MarketPayloads.FeedEntry> feed = ClientMarketState.feedEntry(row.item());
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.traded"),
                Component.translatable("screen.variable_economy_market.details.traded_value",
                        PriceFormat.count(feed.map(MarketPayloads.FeedEntry::bought).orElse(0L)),
                        PriceFormat.count(feed.map(MarketPayloads.FeedEntry::sold).orElse(0L))),
                feed.isPresent() ? TEXT : TEXT_DIM, left, right, y);
        y += LINE;
        Optional<BigDecimal> lastSell = feed.flatMap(MarketPayloads.FeedEntry::lastSell);
        Optional<BigDecimal> lastBuy = feed.flatMap(MarketPayloads.FeedEntry::lastBuy);
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.last"),
                Component.literal(lastBuy.map(p -> PriceFormat.unitPrice(p, RoundingMode.HALF_UP)).orElse("-") + " / "
                        + lastSell.map(p -> PriceFormat.unitPrice(p, RoundingMode.HALF_UP)).orElse("-")),
                feed.isPresent() ? TEXT : TEXT_DIM, left, right, y);
        y += LINE + 4;

        chartItem = null;
        int height = Math.min(MAX_CHART, bottom - y);
        if (withChart && height >= MIN_CHART) {
            renderChart(graphics, row, left, y, right - left, height);
        }
    }

    /** "12 / 64", "12 (room for 52)", "unlimited". */
    private static Component stockText(MarketPayloads.Row row) {
        if (row.unlimited()) {
            return Component.translatable("screen.variable_economy_market.unlimited");
        }
        long stock = row.stock().getAsLong();
        return Component.literal(row.maxStock().isPresent()
                ? PriceFormat.amount(stock) + " / " + PriceFormat.amount(row.maxStock().getAsLong())
                : PriceFormat.amount(stock));
    }

    // ---- The chart ---------------------------------------------------------------------------------------------

    /** One price over time: points hold until the next; the last until now. */
    private record Series(long[] ticks, double[] values) {
        double at(long tick) {
            double value = values[0];
            for (int i = 0; i < ticks.length && ticks[i] <= tick; i++) {
                value = values[i];
            }
            return value;
        }
    }

    /** The item's two price lines and the window and range to draw them in. */
    private record Chart(@Nullable Series buy, @Nullable Series sell, long start, long end, double low, double high) {
    }

    private static Chart chart(MarketPayloads.Row row) {
        MarketPayloads.History history = ClientMarketState.history(row.item());
        long now = history != null ? history.now() : 0;
        Series buy = row.canBuy() ? series(history, true, row.exactBuyPrice().doubleValue(), now) : null;
        Series sell = row.canSell() ? series(history, false, row.exactSellPrice().doubleValue(), now) : null;
        long first = now;
        double low = Double.MAX_VALUE;
        double high = -Double.MAX_VALUE;
        for (Series series : new Series[] {buy, sell}) {
            if (series == null) {
                continue;
            }
            first = Math.min(first, series.ticks()[0]);
            for (double value : series.values()) {
                low = Math.min(low, value);
                high = Math.max(high, value);
            }
        }
        if (low > high) {
            low = 0;
            high = 1;
        }
        double pad = Math.max(Math.max(0.01, high * 0.01), (high - low) * 0.1);
        long start = Math.min(first, now - MIN_CHART_TICKS);
        return new Chart(buy, sell, start, Math.max(now, start + 1), Math.max(0, low - pad), high + pad);
    }

    /** One side's points that have prices, plus the row's price now. */
    private static Series series(@Nullable MarketPayloads.History history, boolean buy, double current, long now) {
        List<Long> ticks = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        if (history != null) {
            double[] prices = buy ? history.charges() : history.pays();
            for (int i = 0; i < history.size(); i++) {
                if (!Double.isNaN(prices[i])) {
                    ticks.add(history.ticks()[i]);
                    values.add(prices[i]);
                }
            }
        }
        long last = ticks.isEmpty() ? now : ticks.get(ticks.size() - 1);
        ticks.add(Math.max(now, last));
        values.add(current);
        return new Series(ticks.stream().mapToLong(Long::longValue).toArray(), values.stream().mapToDouble(Double::doubleValue).toArray());
    }

    private void renderChart(GuiGraphics graphics, MarketPayloads.Row row, int left, int top, int width, int height) {
        chartItem = row.item();
        chartLeft = left;
        chartTop = top;
        chartWidth = width;
        chartHeight = height;
        graphics.fill(left, top, left + width, top + height, 0x30000000);
        Chart chart = chart(row);
        line(graphics, chart, chart.sell(), left, top, width, height, TEXT_GOOD);
        line(graphics, chart, chart.buy(), left, top, width, height, TEXT_MONEY);
    }

    private static void line(GuiGraphics graphics, Chart chart, @Nullable Series series, int left, int top, int width, int height, int color) {
        if (series == null) {
            return;
        }
        int previous = -1;
        for (int x = 0; x < width; x++) {
            long tick = chart.start() + (chart.end() - chart.start()) * x / Math.max(1, width - 1);
            if (tick < series.ticks()[0]) {
                continue; // Before this side has any price.
            }
            int y = chartY(series.at(tick), chart, top, height);
            int from = previous < 0 ? y : Math.min(previous, y);
            int to = previous < 0 ? y : Math.max(previous, y);
            // Text colours have no alpha byte; fill() needs one or the line is transparent.
            graphics.fill(left + x, from, left + x + 1, to + 1, 0xFF000000 | color);
            previous = y;
        }
    }

    private static int chartY(double value, Chart chart, int top, int height) {
        double fraction = (value - chart.low()) / (chart.high() - chart.low());
        return top + height - 1 - (int) Math.round(Mth.clamp(fraction, 0, 1) * (height - 1));
    }

    /** The chart's tooltip if the mouse is over it: the prices at that point, and the range. Returns whether it drew. */
    boolean renderChartTooltip(GuiGraphics graphics, @Nullable MarketPayloads.Row row, int mouseX, int mouseY) {
        if (row == null || !row.item().equals(chartItem) || mouseX < chartLeft || mouseX >= chartLeft + chartWidth
                || mouseY < chartTop || mouseY >= chartTop + chartHeight) {
            return false;
        }
        Chart chart = chart(row);
        long tick = chart.start() + (chart.end() - chart.start()) * (mouseX - chartLeft) / Math.max(1, chartWidth - 1);
        long minutesAgo = Math.max(0, (chart.end() - tick) / 1200);
        List<Component> lines = new ArrayList<>();
        lines.add(minutesAgo == 0 ? Component.translatable("screen.variable_economy_market.chart.now")
                : Component.translatable("screen.variable_economy_market.chart.ago", minutesAgo));
        if (chart.buy() != null && tick >= chart.buy().ticks()[0]) {
            lines.add(Component.translatable("screen.variable_economy_market.chart.buy",
                    PriceFormat.money(price(chart.buy().at(tick)))).withColor(TEXT_MONEY));
        }
        if (chart.sell() != null && tick >= chart.sell().ticks()[0]) {
            lines.add(Component.translatable("screen.variable_economy_market.chart.sell",
                    PriceFormat.money(price(chart.sell().at(tick)))).withColor(TEXT_GOOD));
        }
        lines.add(Component.translatable("screen.variable_economy_market.chart.span", Math.max(1, (chart.end() - chart.start()) / 1200))
                .withColor(TEXT_DIM));
        screen.showTooltip(graphics, lines, mouseX, mouseY);
        return true;
    }

    private static String price(double value) {
        return PriceFormat.unitPrice(BigDecimal.valueOf(value), RoundingMode.HALF_UP);
    }
}
