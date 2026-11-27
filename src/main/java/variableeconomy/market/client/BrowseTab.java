package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.MarketListing;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * Browse: finding items and seeing their prices. The rail on the left (a Category button on a smaller window) picks
 * what the list shows: Recent, the items most recently bought or sold through the market in the last four hours, most
 * recent first, so a rare or expensive item someone sold shows up without searching for it; All items; or one
 * category. The search narrows any of them, and the catalog views sort and filter. A picked item's details (both
 * prices, stock, what the player holds, recent trading and the price chart) sit beside the list on a wide window, or
 * in its place on a narrow one, with Buy… (the Buy tab, with the item picked) and Sell… (the Shipping Bin, with every
 * copy the player holds put in).
 */
final class BrowseTab extends Tab {
    /** The view that lists recent trades. */
    static final String RECENT = "";
    /** The view that lists the whole catalog. */
    static final String ALL = "*";
    private static final int RAIL_WIDTH = 104;
    private static final int RAIL_ROW = 12;
    /** At least this wide, the content shows the category rail rather than a Category button. */
    private static final int RAIL_MIN_CONTENT = 520;
    private static final int DETAIL_WIDTH = 160;

    // Kept while the game runs, so the tab looks the same the next time the market opens.
    private static String view = RECENT;
    private static MarketListing.Sort sort = MarketListing.Sort.NAME;
    private static MarketListing.Filter filter = MarketListing.Filter.ALL;

    private final CatalogList catalog;
    private final List<MarketPayloads.FeedEntry> recent = new ArrayList<>();
    private final ScrollList recentList = new ScrollList(recent::size);
    private final ItemDetails details;
    @Nullable
    private ResourceLocation picked;
    private Button buyButton;
    private Button sellButton;
    // Where things are, from init.
    private int left;
    private int top;
    private int right;
    private int bottom;
    private boolean rail;
    private int listLeft;
    private int listRight;
    private int detailsLeft;
    private int recentHeaderY;

    BrowseTab(MarketScreen screen) {
        super(screen);
        this.catalog = new CatalogList(screen, true);
        this.details = new ItemDetails(screen);
    }

    @Override
    Component label() {
        return Component.translatable("screen.variable_economy_market.tab.browse");
    }

    @Override
    boolean inDetails() {
        return picked != null && !screen.wide();
    }

    @Override
    void back() {
        picked = null;
    }

    /** Picks {@code item}, as when its row is clicked. */
    void pick(ResourceLocation item) {
        picked = item;
    }

    private boolean recentView() {
        return view.equals(RECENT);
    }

    private boolean showsRail() {
        return screen.wide() && right - left >= RAIL_MIN_CONTENT;
    }

    @Override
    int toolbarWidth() {
        if (inDetails()) {
            return 0;
        }
        return (recentView() ? 0 : 114) + (showsRailFor(screen) ? 0 : 100);
    }

    /** Whether the rail shows, worked out before init has placed the content. */
    private static boolean showsRailFor(MarketScreen screen) {
        return screen.wide() && Math.min(MAX_WIDTH, screen.width - MARGIN) - 2 * MARGIN >= RAIL_MIN_CONTENT;
    }

    @Override
    void initToolbar(int x, int y) {
        if (inDetails()) {
            return;
        }
        if (!recentView()) {
            screen.add(Button.builder(sortLabel(), b -> {
                        sort = sort.next();
                        b.setMessage(sortLabel());
                        b.setTooltip(sortTooltip());
                        screen.listDirty = true;
                    })
                    .bounds(x, y, 60, 18).tooltip(sortTooltip()).build());
            screen.add(Button.builder(filterLabel(), b -> {
                        filter = filter.next();
                        b.setMessage(filterLabel());
                        b.setTooltip(filterTooltip());
                        catalog.list.reset();
                        screen.listDirty = true;
                    })
                    .bounds(x + 62, y, 52, 18).tooltip(filterTooltip()).build());
            x += 116;
        }
        if (!showsRailFor(screen)) {
            screen.add(Button.builder(viewLabel(), b -> cycleView())
                    .bounds(x, y, 96, 18)
                    .tooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.browse.category.tooltip")))
                    .build());
        }
    }

    private static Component sortLabel() {
        return Component.translatable("screen.variable_economy_market.sort." + sort.name().toLowerCase(Locale.ROOT));
    }

    private static Tooltip sortTooltip() {
        return Tooltip.create(Component.translatable("screen.variable_economy_market.sort." + sort.name().toLowerCase(Locale.ROOT) + ".tooltip"));
    }

    private static Component filterLabel() {
        return Component.translatable("screen.variable_economy_market.filter." + filter.name().toLowerCase(Locale.ROOT));
    }

    private static Tooltip filterTooltip() {
        return Tooltip.create(Component.translatable("screen.variable_economy_market.filter." + filter.name().toLowerCase(Locale.ROOT) + ".tooltip"));
    }

    @Override
    void init(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        rail = showsRail();
        if (inDetails()) {
            // Narrow: the details take the list's place, the buttons along the bottom.
            int half = (right - left - 4) / 2;
            buyButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.browse.buy"), b -> buy())
                    .bounds(left, bottom - 20, half, 18).build());
            sellButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.browse.sell"), b -> sell())
                    .bounds(right - half, bottom - 20, half, 18).build());
            return;
        }
        listLeft = rail ? left + RAIL_WIDTH + 6 : left;
        listRight = screen.wide() ? right - DETAIL_WIDTH - 8 : right;
        detailsLeft = right - DETAIL_WIDTH;
        catalog.place(listLeft, top, listRight - listLeft, bottom - top);
        recentHeaderY = top;
        recentList.place(listLeft, top + CatalogList.HEADER, listRight - listLeft, bottom - top - CatalogList.HEADER);
        buyButton = null;
        sellButton = null;
        if (screen.wide()) {
            buyButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.browse.buy"), b -> buy())
                    .bounds(detailsLeft, bottom - 40, DETAIL_WIDTH, 18).build());
            sellButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.browse.sell"), b -> sell())
                    .bounds(detailsLeft, bottom - 20, DETAIL_WIDTH, 18).build());
        }
    }

    // ---- Views and the list ------------------------------------------------------------------------------------

    /** The views in order: Recent, All items, then each category. */
    private List<String> views() {
        List<String> views = new ArrayList<>();
        views.add(RECENT);
        views.add(ALL);
        screen.categories().all().forEach(c -> views.add(c.id()));
        return views;
    }

    private Component viewLabel() {
        return viewName(view);
    }

    private Component viewName(String id) {
        if (id.equals(RECENT)) {
            return Component.translatable("screen.variable_economy_market.browse.recent");
        }
        if (id.equals(ALL)) {
            return Component.translatable("screen.variable_economy_market.browse.all_items");
        }
        return screen.categories().all().stream().filter(c -> c.id().equals(id)).findFirst().map(Categories.Category::name)
                .orElse(Component.literal(id));
    }

    private void cycleView() {
        List<String> views = views();
        int index = views.indexOf(view);
        setView(views.get((index + 1) % views.size()));
    }

    private void setView(String next) {
        view = next;
        catalog.list.reset();
        recentList.reset();
        screen.relayout();
    }

    @Override
    void rebuild(String query) {
        if (!views().contains(view)) {
            view = RECENT; // A category the server no longer offers.
        }
        Categories categories = screen.categories();
        Categories.Category only = view.equals(RECENT) || view.equals(ALL) ? null
                : categories.all().stream().filter(c -> c.id().equals(view)).findFirst().orElse(null);
        catalog.rebuild(query, filter, sort, row -> only == null || categories.contains(only, net.minecraft.core.registries.BuiltInRegistries.ITEM.get(row.item())));
        recent.clear();
        MarketPayloads.Feed feed = ClientMarketState.feed();
        if (feed != null) {
            for (MarketPayloads.FeedEntry entry : feed.entries()) {
                if (ClientMarketState.rows().containsKey(entry.item()) && MarketScreen.matches(entry.item(), query)) {
                    recent.add(entry);
                }
            }
        }
        recentList.clamp();
    }

    @Nullable
    private MarketPayloads.Row pickedRow() {
        return picked == null ? null : ClientMarketState.rows().get(picked);
    }

    @Override
    void tick() {
        MarketPayloads.Row row = pickedRow();
        details.tick(row);
        if (buyButton == null) {
            return;
        }
        buyButton.visible = row != null;
        sellButton.visible = row != null;
        if (row == null) {
            return;
        }
        buyButton.active = row.canBuy();
        buyButton.setTooltip(Tooltip.create(Component.translatable(row.canBuy()
                ? "screen.variable_economy_market.browse.buy.tooltip" : "screen.variable_economy_market.note.not_sold")));
        Component problem = sellProblem(row);
        sellButton.active = problem == null;
        sellButton.setTooltip(Tooltip.create(problem != null ? problem
                : Component.translatable("screen.variable_economy_market.browse.sell.tooltip")));
    }

    /** Why Sell… can't put the item in the bin, or null if it can. */
    @Nullable
    private static Component sellProblem(MarketPayloads.Row row) {
        if (!row.canSell()) {
            return Component.translatable("screen.variable_economy_market.note.not_bought");
        }
        if (!ClientMarketState.bulkSelling()) {
            return Component.translatable("screen.variable_economy_market.bin.off");
        }
        if (ClientMarketState.held(row.item()) == 0) {
            return Component.translatable("screen.variable_economy_market.note.none_held");
        }
        if (!row.hasRoom(1)) {
            return Component.translatable("screen.variable_economy_market.result.stock_full");
        }
        return null;
    }

    private void buy() {
        if (picked != null) {
            screen.openBuy(picked);
        }
    }

    private void sell() {
        if (picked != null) {
            screen.openBinWith(picked);
        }
    }

    // ---- Input -------------------------------------------------------------------------------------------------

    @Override
    boolean clicked(double mouseX, double mouseY, int button) {
        if (inDetails() || button != 0) {
            return false;
        }
        ScrollList list = recentView() ? recentList : catalog.list;
        if (list.clicked(mouseX, mouseY)) {
            return true;
        }
        int index = list.rowAt(mouseX, mouseY);
        if (index >= 0) {
            screen.click();
            picked = recentView() ? recent.get(index).item() : catalog.shown.get(index).item();
            ClientMarketState.note(Component.empty(), false);
            if (!screen.wide()) {
                screen.relayout();
            }
            return true;
        }
        String railView = railAt(mouseX, mouseY);
        if (railView != null) {
            screen.click();
            setView(railView);
            return true;
        }
        return false;
    }

    @Override
    boolean scrolled(double mouseX, double mouseY, double amount) {
        return !inDetails() && (recentView() ? recentList : catalog.list).scrolled(mouseX, mouseY, amount);
    }

    @Override
    boolean dragged(double mouseY) {
        return !inDetails() && (recentView() ? recentList : catalog.list).dragged(mouseY);
    }

    @Override
    boolean released() {
        return recentList.released() | catalog.list.released();
    }

    /** The view of the rail row under the mouse, or null. */
    @Nullable
    private String railAt(double mouseX, double mouseY) {
        if (!rail || mouseX < left || mouseX >= left + RAIL_WIDTH || mouseY < top) {
            return null;
        }
        int row = (int) ((mouseY - top) / RAIL_ROW);
        List<String> views = views();
        return row < views.size() ? views.get(row) : null;
    }

    // ---- Drawing -----------------------------------------------------------------------------------------------

    @Override
    void render(GuiGraphics graphics, int mouseX, int mouseY) {
        MarketPayloads.Row row = pickedRow();
        if (inDetails()) {
            if (row != null) {
                details.render(graphics, row, left, top, right, bottom - 24, true);
            } else {
                screen.drawEmpty(graphics, Component.translatable("screen.variable_economy_market.browse.gone"), left, top, right - left);
            }
            return;
        }
        if (rail) {
            renderRail(graphics, mouseX, mouseY);
        }
        if (recentView()) {
            renderRecent(graphics, mouseX, mouseY);
        } else {
            catalog.render(graphics, mouseX, mouseY, picked);
        }
        if (screen.wide()) {
            graphics.fill(detailsLeft - 5, top, detailsLeft - 4, bottom, PANEL_BORDER);
            if (row != null) {
                details.render(graphics, row, detailsLeft, top, right, bottom - 44, true);
            } else {
                screen.drawWrapped(graphics, Component.translatable("screen.variable_economy_market.select_hint"),
                        detailsLeft, top + 4, DETAIL_WIDTH, bottom, TEXT_DIM);
            }
        }
    }

    private void renderRail(GuiGraphics graphics, int mouseX, int mouseY) {
        List<String> views = views();
        String hovered = railAt(mouseX, mouseY);
        for (int i = 0; i < views.size(); i++) {
            int y = top + i * RAIL_ROW;
            if (y + RAIL_ROW > bottom) {
                break;
            }
            String id = views.get(i);
            boolean active = id.equals(view);
            if (active || id.equals(hovered)) {
                graphics.fill(left, y, left + RAIL_WIDTH, y + RAIL_ROW, active ? ROW_SELECTED : ROW_HOVER);
            }
            screen.drawClipped(graphics, viewName(id).getString(), left + 3, y + 2, RAIL_WIDTH - 6, active ? TEXT : TEXT_DIM);
            if (i == 1) {
                // A line between Recent and All items, and the categories.
                graphics.fill(left, y + RAIL_ROW, left + RAIL_WIDTH, y + RAIL_ROW + 1, 0x40FFFFFF);
            }
        }
        graphics.fill(left + RAIL_WIDTH + 2, top, left + RAIL_WIDTH + 3, bottom, PANEL_BORDER);
    }

    /** The feed: item, units sold and bought by players in the last four hours, the price to buy now, and when. */
    private void renderRecent(GuiGraphics graphics, int mouseX, int mouseY) {
        int whenRight = recentList.right() - 2;
        int priceRight = whenRight - 50;
        int boughtRight = priceRight - 46;
        int soldRight = boughtRight - 38;
        int y = recentHeaderY;
        graphics.drawString(screen.font(), Component.translatable("screen.variable_economy_market.col.item"), listLeft + 22, y, TEXT_DIM, false);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.sold"), soldRight, y, TEXT_DIM);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.bought"), boughtRight, y, TEXT_DIM);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.buy"), priceRight, y, TEXT_DIM);
        screen.drawRight(graphics, Component.translatable("screen.variable_economy_market.col.when"), whenRight, y, TEXT_DIM);
        MarketPayloads.Feed feed = ClientMarketState.feed();
        int hovered = recentList.rowAt(mouseX, mouseY);
        for (int i = recentList.first(); i < recentList.end(); i++) {
            MarketPayloads.FeedEntry entry = recent.get(i);
            MarketPayloads.Row row = ClientMarketState.rows().get(entry.item());
            recentList.rowBackground(graphics, i, entry.item().equals(picked), hovered);
            int rowY = recentList.rowTop(i);
            int textY = rowY + 5;
            graphics.renderItem(MarketScreen.stack(entry.item()), listLeft + 2, rowY + 1);
            screen.drawClipped(graphics, displayName(entry.item()), listLeft + 22, textY, soldRight - 30 - listLeft - 22, TEXT);
            screen.drawRight(graphics, Component.literal(PriceFormat.count(entry.sold())), soldRight, textY, entry.sold() > 0 ? TEXT_GOOD : TEXT_DIM);
            screen.drawRight(graphics, Component.literal(PriceFormat.count(entry.bought())), boughtRight, textY, entry.bought() > 0 ? TEXT_MONEY : TEXT_DIM);
            if (row != null) {
                screen.drawRight(graphics, Component.literal(row.canBuy() ? PriceFormat.unitPrice(row.exactBuyPrice(), RoundingMode.CEILING) : "-"),
                        priceRight, textY, row.canBuy() ? TEXT_MONEY : TEXT_DIM);
            }
            screen.drawRight(graphics, minutesAgo(feed.nowMinute() - entry.lastMinute()), whenRight, textY, TEXT_DIM);
        }
        recentList.renderScrollbar(graphics);
        if (recent.isEmpty()) {
            screen.drawEmpty(graphics, Component.translatable(feed == null ? "screen.variable_economy_market.browse.recent.loading"
                    : "screen.variable_economy_market.browse.recent.none"), listLeft, recentList.top, recentList.width);
        }
    }

    /** "now", "12 min", "3 h". */
    static Component minutesAgo(long minutes) {
        if (minutes < 1) {
            return Component.translatable("screen.variable_economy_market.ago.now");
        }
        return minutes < 60 ? Component.translatable("screen.variable_economy_market.ago.minutes", minutes)
                : Component.translatable("screen.variable_economy_market.ago.hours", minutes / 60);
    }

    @Override
    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (details.renderChartTooltip(graphics, pickedRow(), mouseX, mouseY) || inDetails()) {
            return;
        }
        MarketPayloads.Row row = null;
        if (recentView()) {
            int index = recentList.rowAt(mouseX, mouseY);
            if (index >= 0) {
                MarketPayloads.FeedEntry entry = recent.get(index);
                row = ClientMarketState.rows().get(entry.item());
                if (row != null) {
                    List<Component> lines = new ArrayList<>(catalog.tooltip(row));
                    entry.lastSell().ifPresent(p -> lines.add(Component.translatable("screen.variable_economy_market.browse.last_sold",
                            PriceFormat.money(PriceFormat.unitPrice(p, RoundingMode.HALF_UP))).withColor(TEXT_DIM)));
                    entry.lastBuy().ifPresent(p -> lines.add(Component.translatable("screen.variable_economy_market.browse.last_bought",
                            PriceFormat.money(PriceFormat.unitPrice(p, RoundingMode.HALF_UP))).withColor(TEXT_DIM)));
                    screen.showTooltip(graphics, lines, mouseX, mouseY);
                }
            }
            return;
        }
        row = catalog.rowAt(mouseX, mouseY);
        if (row != null) {
            screen.showTooltip(graphics, catalog.tooltip(row), mouseX, mouseY);
        }
    }
}
