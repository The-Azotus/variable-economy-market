package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.MarketListing;
import variableeconomy.market.service.OrderMath;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * Buy: purchasing from the market. The list holds the items the market sells, with their stock and price; the search
 * and a Category button narrow it. A picked item shows the price of the next unit, the stock (saying so when there
 * isn't enough), what the player holds and has room for, a quantity with Max, and the total the server quotes for that
 * many, since each unit moves the price. Buy asks to confirm (unless the player turned that off) and sends the total
 * shown: the server buys only if its own total is no worse.
 */
final class BuyTab extends Tab {
    private static final int DETAIL_WIDTH = 170;
    /** Below the details' info: the quantity row, the total, the note, and the Buy button. */
    private static final int CONTROLS_HEIGHT = 76;

    // Kept while the game runs.
    private static String category = BrowseTab.ALL;
    private static MarketListing.Sort sort = MarketListing.Sort.NAME;

    private final CatalogList catalog;
    private final NumberField quantity = new NumberField(Component.translatable("screen.variable_economy_market.quantity"), 7, "1");
    @Nullable
    private ResourceLocation picked;
    private Button buyButton;
    private Button maxButton;
    /** A note under the quantity from Max, kept until the quantity changes. */
    private Component note = Component.empty();
    private long noteFor = -1;
    private int left;
    private int top;
    private int right;
    private int bottom;
    private int detailsLeft;
    private int controlsTop;

    BuyTab(MarketScreen screen) {
        super(screen);
        this.catalog = new CatalogList(screen, false);
    }

    @Override
    Component label() {
        return Component.translatable("screen.variable_economy_market.tab.buy");
    }

    @Override
    boolean inDetails() {
        return picked != null && !screen.wide();
    }

    @Override
    void back() {
        picked = null;
    }

    void pick(ResourceLocation item) {
        if (!item.equals(picked)) {
            quantity.set(1);
            note = Component.empty();
        }
        picked = item;
    }

    @Override
    int toolbarWidth() {
        return inDetails() ? 0 : 160;
    }

    @Override
    void initToolbar(int x, int y) {
        if (inDetails()) {
            return;
        }
        screen.add(Button.builder(sortLabel(), b -> {
                    // Best payout is about selling; Buy skips it.
                    sort = sort.next();
                    if (sort == MarketListing.Sort.BEST_PAYOUT) {
                        sort = sort.next();
                    }
                    b.setMessage(sortLabel());
                    b.setTooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.sort." + key(sort) + ".tooltip")));
                    screen.listDirty = true;
                })
                .bounds(x, y, 60, 18)
                .tooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.sort." + key(sort) + ".tooltip")))
                .build());
        screen.add(Button.builder(categoryLabel(), b -> cycleCategory())
                .bounds(x + 62, y, 96, 18)
                .tooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.browse.category.tooltip")))
                .build());
    }

    private static String key(MarketListing.Sort sort) {
        return sort.name().toLowerCase(Locale.ROOT);
    }

    private static Component sortLabel() {
        return Component.translatable("screen.variable_economy_market.sort." + key(sort));
    }

    private Component categoryLabel() {
        if (category.equals(BrowseTab.ALL)) {
            return Component.translatable("screen.variable_economy_market.browse.all_items");
        }
        return screen.categories().all().stream().filter(c -> c.id().equals(category)).findFirst().map(Categories.Category::name)
                .orElse(Component.translatable("screen.variable_economy_market.browse.all_items"));
    }

    private void cycleCategory() {
        List<String> ids = new ArrayList<>();
        ids.add(BrowseTab.ALL);
        screen.categories().all().forEach(c -> ids.add(c.id()));
        category = ids.get((ids.indexOf(category) + 1) % ids.size());
        catalog.list.reset();
        screen.relayout();
    }

    @Override
    void init(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        boolean wide = screen.wide();
        detailsLeft = inDetails() ? left : right - DETAIL_WIDTH;
        if (!inDetails()) {
            catalog.place(left, top, (wide ? detailsLeft - 8 : right) - left, bottom - top);
        }
        buyButton = null;
        maxButton = null;
        // The order controls show once an item is picked (picking lays the screen out again).
        if (picked != null && (wide || inDetails())) {
            int controlsLeft = detailsLeft;
            int controlsWidth = right - detailsLeft;
            controlsTop = bottom - CONTROLS_HEIGHT;
            quantity.initStepped(screen, controlsLeft, controlsTop, this::stepMax, null, null);
            maxButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.max"), b -> fillMax())
                    .bounds(controlsLeft + 78, controlsTop, 30, 18)
                    .tooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.max.tooltip")))
                    .build());
            buyButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.buy"), b -> buy())
                    .bounds(controlsLeft, bottom - 20, Math.min(controlsWidth, 220), 18).build());
        }
    }

    /** The most the - and + buttons go to: the server's order limit. */
    private int stepMax() {
        return ClientMarketState.maxQuantity();
    }

    @Override
    void rebuild(String query) {
        if (!category.equals(BrowseTab.ALL) && screen.categories().all().stream().noneMatch(c -> c.id().equals(category))) {
            category = BrowseTab.ALL;
        }
        Categories categories = screen.categories();
        Categories.Category only = category.equals(BrowseTab.ALL) ? null
                : categories.all().stream().filter(c -> c.id().equals(category)).findFirst().orElse(null);
        // Every item the market sells, out of stock too, so the stock shows, whether or not it buys the item back.
        catalog.rebuild(query, null, sort, row -> row.canBuy()
                && (only == null || categories.contains(only, BuiltInRegistries.ITEM.get(row.item()))));
    }

    @Nullable
    private MarketPayloads.Row pickedRow() {
        return picked == null ? null : ClientMarketState.rows().get(picked);
    }

    // ---- The order ---------------------------------------------------------------------------------------------

    /** What will be bought for the quantity typed: that many, or the stock if partial purchases are on. */
    private int orderQuantity(MarketPayloads.Row row) {
        int qty = quantity.intValue();
        if (ClientMarketState.partialPurchases() && row.stock().isPresent() && row.stock().getAsLong() > 0
                && row.stock().getAsLong() < qty) {
            return (int) row.stock().getAsLong();
        }
        return qty;
    }

    /** Why the order can't be sent, or null if it looks fine. The server checks again. */
    @Nullable
    private Component problem(MarketPayloads.Row row, int qty, OptionalLong total) {
        if (!row.canBuy()) {
            return Component.translatable("screen.variable_economy_market.note.not_sold");
        }
        if (qty <= 0) {
            return Component.translatable("screen.variable_economy_market.buy.enter_quantity");
        }
        if (qty > ClientMarketState.maxQuantity()) {
            return Component.translatable("screen.variable_economy_market.note.over_limit", PriceFormat.amount(ClientMarketState.maxQuantity()));
        }
        if (!row.hasStock(qty)) {
            return row.stock().orElse(0) <= 0 ? Component.translatable("screen.variable_economy_market.buy.out_of_stock")
                    : Component.translatable("screen.variable_economy_market.buy.only_in_stock", PriceFormat.amount(row.stock().getAsLong()));
        }
        if (ClientMarketState.room(row.item(), MarketScreen.stack(row.item()).getMaxStackSize()) < qty) {
            return Component.translatable("screen.variable_economy_market.result.no_space");
        }
        if (total.isEmpty()) {
            return Component.translatable("screen.variable_economy_market.quoting");
        }
        if (!ClientMarketState.looksAffordable(total.getAsLong())) {
            return Component.translatable("screen.variable_economy_market.result.no_funds");
        }
        return null;
    }

    @Override
    void tick() {
        if (quantity.value() != noteFor) {
            note = Component.empty();
        }
        if (buyButton == null) {
            return;
        }
        MarketPayloads.Row row = pickedRow();
        buyButton.visible = row != null;
        maxButton.visible = row != null;
        if (quantity.box != null) {
            quantity.box.visible = row != null;
        }
        if (row == null) {
            return;
        }
        int qty = orderQuantity(row);
        OptionalLong total = qty > 0 && qty <= ClientMarketState.maxQuantity() ? ClientMarketState.buyTotal(row.item(), qty) : OptionalLong.empty();
        Component problem = problem(row, qty, total);
        buyButton.active = problem == null;
        buyButton.setMessage(problem == null
                ? Component.translatable("screen.variable_economy_market.buy.button", PriceFormat.amount(qty), PriceFormat.amount(total.getAsLong()))
                : Component.translatable("screen.variable_economy_market.buy"));
        buyButton.setTooltip(problem == null ? Tooltip.create(Component.translatable("screen.variable_economy_market.average",
                PriceFormat.money(PriceFormat.decimal(OrderMath.average(total.getAsLong(), qty))))) : Tooltip.create(problem));
    }

    /** Max: as many as the balance, stock, inventory room and order limit allow, priced the way the server will. */
    private void fillMax() {
        MarketPayloads.Row row = pickedRow();
        if (row == null) {
            return;
        }
        int limit = ClientMarketState.maxQuantity();
        long room = ClientMarketState.room(row.item(), MarketScreen.stack(row.item()).getMaxStackSize());
        java.util.Optional<MarketPayloads.QuoteTable> table = ClientMarketState.quote(row.item());
        if (table.isEmpty()) {
            setNote(Component.translatable("screen.variable_economy_market.quoting"));
            return;
        }
        int best = OrderMath.maxBuy(table.get().buy(), ClientMarketState.balance(), row.stock(), room, limit);
        if (best == 0) {
            setNote(Component.translatable("screen.variable_economy_market.note."
                    + (!row.hasStock(1) ? "none_stock" : room < 1 ? "none_room" : "none_afford")));
            return;
        }
        // Say which limit stopped it, checking the hard limits before money.
        String reason = best == limit ? "max_limit"
                : row.stock().isPresent() && best == row.stock().getAsLong() ? "max_stock"
                : best == room ? "max_room"
                : "max_afford";
        quantity.set(best);
        setNote(Component.translatable("screen.variable_economy_market.note." + reason, PriceFormat.amount(limit)));
    }

    private void setNote(Component text) {
        note = text;
        noteFor = quantity.value();
    }

    private void buy() {
        MarketPayloads.Row row = pickedRow();
        if (row == null) {
            return;
        }
        int qty = orderQuantity(row);
        OptionalLong total = qty > 0 && qty <= ClientMarketState.maxQuantity() ? ClientMarketState.buyTotal(row.item(), qty) : OptionalLong.empty();
        if (problem(row, qty, total) != null) {
            return;
        }
        MarketPayloads.TradeRequest request = new MarketPayloads.TradeRequest(true, row.item(), qty, total.getAsLong());
        Runnable send = () -> {
            ClientMarketState.sent(request);
            PacketDistributor.sendToServer(request);
        };
        if (!ClientConfig.confirmPurchases()) {
            send.run();
            return;
        }
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("screen.variable_economy_market.confirm.buy.what", PriceFormat.amount(qty),
                MarketScreen.stack(row.item()).getHoverName()));
        lines.add(Component.translatable("screen.variable_economy_market.confirm.buy.total", PriceFormat.money(PriceFormat.amount(total.getAsLong())))
                .withColor(TEXT_MONEY));
        lines.add(Component.translatable("screen.variable_economy_market.confirm.buy.average",
                PriceFormat.money(PriceFormat.decimal(OrderMath.average(total.getAsLong(), qty)))));
        lines.add(Component.translatable("screen.variable_economy_market.confirm.buy.guard"));
        screen.confirm(Component.translatable("screen.variable_economy_market.confirm.buy.title"), lines,
                Component.translatable("screen.variable_economy_market.confirm.buy"), send);
    }

    // ---- Input -------------------------------------------------------------------------------------------------

    @Override
    boolean clicked(double mouseX, double mouseY, int button) {
        if (inDetails() || button != 0) {
            return false;
        }
        if (catalog.list.clicked(mouseX, mouseY)) {
            return true;
        }
        MarketPayloads.Row row = catalog.rowAt(mouseX, mouseY);
        if (row != null) {
            screen.click();
            pick(row.item());
            ClientMarketState.note(Component.empty(), false);
            screen.relayout();
            return true;
        }
        return false;
    }

    @Override
    boolean scrolled(double mouseX, double mouseY, double amount) {
        return !inDetails() && catalog.list.scrolled(mouseX, mouseY, amount);
    }

    @Override
    boolean dragged(double mouseY) {
        return !inDetails() && catalog.list.dragged(mouseY);
    }

    @Override
    boolean released() {
        return catalog.list.released();
    }

    // ---- Drawing -----------------------------------------------------------------------------------------------

    @Override
    void render(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!inDetails()) {
            catalog.render(graphics, mouseX, mouseY, picked);
            if (!screen.wide()) {
                return;
            }
            graphics.fill(detailsLeft - 5, top, detailsLeft - 4, bottom, PANEL_BORDER);
        }
        MarketPayloads.Row row = pickedRow();
        if (row == null) {
            screen.drawWrapped(graphics, Component.translatable(picked == null ? "screen.variable_economy_market.buy.pick_hint"
                    : "screen.variable_economy_market.browse.gone"), detailsLeft, top + 4, right - detailsLeft, bottom, TEXT_DIM);
            return;
        }
        renderOrder(graphics, row);
    }

    /** The picked item: name, price, stock, held and room; then the quantity's total and any note. */
    private void renderOrder(GuiGraphics graphics, MarketPayloads.Row row) {
        int x = detailsLeft;
        int r = right;
        graphics.renderItem(MarketScreen.stack(row.item()), x, top + 2);
        screen.drawClipped(graphics, displayName(row), x + 20, top + 1, r - x - 20, TEXT);
        screen.drawClipped(graphics, MarketScreen.modDisplayName(row.item().getNamespace()), x + 20, top + 11, r - x - 20, TEXT_DIM);
        int y = top + ItemDetails.HEADER;
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.buy.price_each"),
                Component.literal(PriceFormat.unitPrice(row.exactBuyPrice(), RoundingMode.CEILING)), TEXT_MONEY, x, r, y);
        y += ItemDetails.LINE;
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.stock"),
                row.unlimited() ? Component.translatable("screen.variable_economy_market.unlimited")
                        : Component.literal(PriceFormat.amount(row.stock().getAsLong())),
                row.unlimited() ? TEXT_GOOD : row.hasStock(1) ? TEXT : TEXT_BAD, x, r, y);
        y += ItemDetails.LINE;
        int held = ClientMarketState.held(row.item());
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.details.held"),
                Component.literal(PriceFormat.amount(held)), held > 0 ? TEXT : TEXT_DIM, x, r, y);
        y += ItemDetails.LINE;
        long room = ClientMarketState.room(row.item(), MarketScreen.stack(row.item()).getMaxStackSize());
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.buy.room"),
                Component.literal(PriceFormat.amount(room)), room > 0 ? TEXT : TEXT_BAD, x, r, y);

        // Under the quantity: the total, then a note (Max's reason, or the stock warning).
        int qty = orderQuantity(row);
        int totalY = controlsTop + 22;
        OptionalLong total = qty > 0 && qty <= ClientMarketState.maxQuantity() ? ClientMarketState.buyTotal(row.item(), qty) : OptionalLong.empty();
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.buy.total"),
                total.isPresent() ? PriceFormat.money(PriceFormat.amount(total.getAsLong()))
                        : Component.translatable(qty > 0 && row.canBuy() ? "screen.variable_economy_market.quoting.short" : "screen.variable_economy_market.dash"),
                total.isPresent() && ClientMarketState.looksAffordable(total.getAsLong()) ? TEXT_MONEY : TEXT_BAD, x, r, totalY);
        Component shown = note;
        int color = TEXT_DIM;
        int typed = quantity.intValue();
        if (row.stock().isPresent() && typed > row.stock().getAsLong()) {
            long stock = row.stock().getAsLong();
            shown = stock <= 0 ? Component.translatable("screen.variable_economy_market.buy.out_of_stock")
                    : ClientMarketState.partialPurchases()
                    ? Component.translatable("screen.variable_economy_market.buy.partial", PriceFormat.amount(stock))
                    : Component.translatable("screen.variable_economy_market.buy.only_in_stock", PriceFormat.amount(stock));
            color = TEXT_BAD;
        }
        screen.drawWrapped(graphics, shown, x, totalY + 12, r - x, bottom - 22, color);
    }

    @Override
    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (inDetails()) {
            return;
        }
        MarketPayloads.Row row = catalog.rowAt(mouseX, mouseY);
        if (row != null) {
            screen.showTooltip(graphics, catalog.tooltip(row), mouseX, mouseY);
        }
    }
}
