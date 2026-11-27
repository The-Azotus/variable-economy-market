package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.menu.MarketMenu;
import variableeconomy.market.network.MarketPayloads;
import variableeconomy.market.service.MarketService;
import variableeconomy.market.service.ShipmentService;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;

import static variableeconomy.market.client.MarketScreen.*;

/**
 * The Shipping Bin: the player puts items from their inventory in the bin, sees what they're estimated to fetch, and
 * sells them all at once.
 * <p>
 * The bin only marks items on the client: they stay in the player's inventory until the sale, so closing the screen,
 * dying or a full inventory can't lose anything, and putting items in changes no price or stock. The inventory grid
 * shows marked items as moved into the bin; when the inventory changes, marks shrink to what is still there. Each line
 * is quoted by the server as one sale of that many (a large line gets the falling price a large sale gets), and the
 * estimate is their sum. Sell all asks to confirm, then sends the bin: it sells all or nothing, each line paying at
 * least its estimate. Lines the market won't take (not bought, or no room under its maximum stock) stay in the bin with
 * the reason, and don't stop the rest. What the sale paid shows apart from the estimate.
 */
final class ShippingBinTab extends Tab {
    static final int SLOT = 18;
    static final int INVENTORY_COLUMNS = 9;
    static final int LABEL_HEIGHT = 11;
    /** The gap between the inventory's three rows and the hotbar, as in vanilla screens. */
    static final int HOTBAR_GAP = 4;
    static final int GRID_WIDTH = INVENTORY_COLUMNS * SLOT;
    static final int GRID_HEIGHT = LABEL_HEIGHT + 4 * SLOT + HOTBAR_GAP;
    /** The summary and buttons under the bin's list. */
    private static final int FOOTER = 44;
    /** At least this wide, the inventory sits beside the bin rather than below it. */
    private static final int SIDE_BY_SIDE = GRID_WIDTH + 8 + 150;

    private static final int SLOT_BACKGROUND = 0x50000000;
    private static final int SLOT_BORDER = 0x30FFFFFF;
    private static final int DIMMED = 0xA0202024;

    /** How many of each main-inventory slot are in the bin, and which item they were when marked. */
    private final int[] marked = new int[MarketMenu.INVENTORY_SLOTS];
    private final Item[] markedItem = new Item[MarketMenu.INVENTORY_SLOTS];
    /** Why lines weren't sold the last time the bin was sent. */
    private final Map<ResourceLocation, ShipmentService.LineOutcome> problems = new HashMap<>();
    /** What the last sale paid, shown until the bin changes. */
    @Nullable
    private MarketPayloads.ShipmentOutcome paid;
    /** Set while a sale is on its way, so Sell all can't send it twice. */
    private boolean waiting;

    private final List<Entry> entries = new ArrayList<>();
    private final ScrollList list = new ScrollList(entries::size);
    private Button returnButton;
    private Button sellButton;
    private int left;
    private int top;
    private int right;
    private int bottom;
    private int gridX;
    private int gridY;
    private int listRight;
    private int footerY;

    ShippingBinTab(MarketScreen screen) {
        super(screen);
    }

    /** One item in the bin: how many. */
    record Entry(ResourceLocation item, Item type, int quantity) {
    }

    @Override
    Component label() {
        return Component.translatable("screen.variable_economy_market.tab.bin");
    }

    @Override
    boolean showsSearch() {
        return false;
    }

    // ---- Layout ------------------------------------------------------------------------------------------------

    @Override
    void init(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        if (right - left >= SIDE_BY_SIDE) {
            gridX = right - GRID_WIDTH;
            gridY = top;
            listRight = gridX - 8;
            footerY = bottom - FOOTER;
        } else {
            gridX = left;
            gridY = bottom - GRID_HEIGHT;
            listRight = right;
            footerY = gridY - 4 - FOOTER;
        }
        list.place(left, top + LABEL_HEIGHT, listRight - left, footerY - 4 - top - LABEL_HEIGHT);
        int buttonsY = footerY + FOOTER - 18;
        int width = listRight - left;
        returnButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.bin.return"), b -> clear())
                .bounds(left, buttonsY, Math.min(80, width / 3), 18)
                .tooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.bin.return.tooltip")))
                .build());
        sellButton = screen.add(Button.builder(Component.translatable("screen.variable_economy_market.bin.sell"), b -> sellAll())
                .bounds(left + Math.min(80, width / 3) + 4, buttonsY, width - Math.min(80, width / 3) - 4, 18)
                .build());
        refreshButtons();
    }

    @Override
    void rebuild(String query) {
        refreshEntries();
    }

    @Override
    void tick() {
        refreshButtons();
    }

    // ---- The bin -----------------------------------------------------------------------------------------------

    /** The items in the bin, in the order they were first put in (by slot), one entry per item. */
    private void refreshEntries() {
        Map<ResourceLocation, Entry> byItem = new LinkedHashMap<>();
        for (int i = 0; i < marked.length; i++) {
            if (marked[i] > 0) {
                Item item = markedItem[i];
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                byItem.merge(id, new Entry(id, item, marked[i]), (a, b) -> new Entry(a.item(), a.type(), a.quantity() + b.quantity()));
            }
        }
        entries.clear();
        entries.addAll(byItem.values());
        list.clamp();
    }

    private int markedOf(Item item) {
        int total = 0;
        for (int i = 0; i < marked.length; i++) {
            if (marked[i] > 0 && markedItem[i] == item) {
                total += marked[i];
            }
        }
        return total;
    }

    /** Why a line won't sell now (the market won't take it), or null if it goes in the sale. */
    @Nullable
    private static Component lineProblem(Entry entry) {
        MarketPayloads.Row row = ClientMarketState.rows().get(entry.item());
        if (row == null) {
            return Component.translatable("screen.variable_economy_market.result.not_listed");
        }
        if (!row.canSell()) {
            return Component.translatable("screen.variable_economy_market.bin.not_bought");
        }
        if (!row.hasRoom(entry.quantity())) {
            return row.room().orElse(0) <= 0 ? Component.translatable("screen.variable_economy_market.result.stock_full")
                    : Component.translatable("screen.variable_economy_market.bin.room_for", PriceFormat.amount(row.room().getAsLong()));
        }
        return null;
    }

    /** The estimate for everything that will sell, as the server quoted it; empty while a quote is on its way. */
    private OptionalLong estimate() {
        long total = 0;
        for (Entry entry : entries) {
            if (lineProblem(entry) == null) {
                OptionalLong line = ClientMarketState.sellTotal(entry.item(), entry.quantity());
                if (line.isEmpty()) {
                    return OptionalLong.empty();
                }
                total = saturatedAdd(total, line.getAsLong());
            }
        }
        return OptionalLong.of(total);
    }

    private static long saturatedAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }

    private int sellingCount() {
        int count = 0;
        for (Entry entry : entries) {
            if (lineProblem(entry) == null) {
                count += entry.quantity();
            }
        }
        return count;
    }

    /**
     * Brings the marks in line with the inventory: a slot that now holds something else, or fewer, is unmarked or
     * marks fewer. Called every tick, whichever tab shows.
     */
    void sync() {
        List<ItemStack> items = inventory();
        boolean changed = false;
        for (int i = 0; i < marked.length; i++) {
            if (marked[i] == 0) {
                continue;
            }
            ItemStack stack = i < items.size() ? items.get(i) : ItemStack.EMPTY;
            // An item the market stopped buying stays marked, shown with the reason; a stack that changed doesn't.
            if (stack.isEmpty() || stack.getItem() != markedItem[i] || CoreApi.isCoin(stack.getItem()) || !CoreApi.isPlain(stack, stack.getItem())) {
                marked[i] = 0;
                markedItem[i] = null;
                changed = true;
            } else if (stack.getCount() < marked[i]) {
                marked[i] = stack.getCount();
                changed = true;
            }
        }
        if (changed) {
            changed();
        }
    }

    private List<ItemStack> inventory() {
        return screen.minecraft().player == null ? List.of() : screen.minecraft().player.getInventory().items;
    }

    /** Why a stack can't go in the bin at all, or null if it can. */
    @Nullable
    private static Component cantMark(ItemStack stack) {
        Item item = stack.getItem();
        if (CoreApi.isCoin(item)) {
            return Component.translatable("screen.variable_economy_market.bin.coin");
        }
        MarketPayloads.Row row = ClientMarketState.rows().get(BuiltInRegistries.ITEM.getKey(item));
        if (row == null || !row.canSell()) {
            return Component.translatable("screen.variable_economy_market.bin.not_bought");
        }
        if (!CoreApi.isPlain(stack, item)) {
            return Component.translatable("screen.variable_economy_market.bin.not_plain");
        }
        return null;
    }

    /**
     * Puts {@code amount} more of slot {@code slot} in the bin (up to what it holds), without going over the order
     * limit or the market's room for that item. Returns how many went in.
     */
    private int mark(int slot, int amount) {
        ItemStack stack = inventory().get(slot);
        if (stack.isEmpty() || cantMark(stack) != null) {
            return 0;
        }
        Item item = stack.getItem();
        int room = ClientMarketState.maxQuantity() - markedOf(item);
        MarketPayloads.Row row = ClientMarketState.rows().get(BuiltInRegistries.ITEM.getKey(item));
        boolean stockFull = false;
        if (row != null && row.room().isPresent() && row.room().getAsLong() - markedOf(item) < room) {
            // The market's stock is near its maximum: mark only what it still takes.
            room = (int) Math.max(0, row.room().getAsLong() - markedOf(item));
            stockFull = true;
        }
        int add = Math.min(Math.min(amount, stack.getCount() - marked[slot]), room);
        if (add <= 0) {
            if (stockFull) {
                ClientMarketState.note(Component.translatable("screen.variable_economy_market.result.stock_full"), true);
            } else if (room <= 0) {
                ClientMarketState.note(Component.translatable("screen.variable_economy_market.bin.capped",
                        PriceFormat.amount(ClientMarketState.maxQuantity())), true);
            }
            return 0;
        }
        marked[slot] += add;
        markedItem[slot] = item;
        problems.remove(BuiltInRegistries.ITEM.getKey(item));
        changed();
        return add;
    }

    /** Puts every copy of {@code item} in the inventory in the bin, as far as the limits allow. */
    void markAll(Item item) {
        List<ItemStack> items = inventory();
        for (int i = 0; i < items.size() && i < marked.length; i++) {
            if (!items.get(i).isEmpty() && items.get(i).getItem() == item) {
                mark(i, Integer.MAX_VALUE);
            }
        }
    }

    /** Takes up to {@code amount} marked copies of {@code item} out of the bin, from the last slots marked. */
    private void unmark(Item item, int amount) {
        int left = amount;
        for (int i = marked.length - 1; i >= 0 && left > 0; i--) {
            if (marked[i] > 0 && markedItem[i] == item) {
                int take = Math.min(left, marked[i]);
                marked[i] -= take;
                left -= take;
                if (marked[i] == 0) {
                    markedItem[i] = null;
                }
            }
        }
        if (markedOf(item) == 0) {
            problems.remove(BuiltInRegistries.ITEM.getKey(item));
        }
        changed();
    }

    void clear() {
        for (int i = 0; i < marked.length; i++) {
            marked[i] = 0;
            markedItem[i] = null;
        }
        problems.clear();
        changed();
    }

    /** After the marks changed: the list is rebuilt, and the last sale's result no longer applies. */
    private void changed() {
        paid = null;
        refreshEntries();
        refreshButtons();
    }

    /** The lines that will be sold, each with the total it shows; null while a quote is still on its way. */
    @Nullable
    private List<MarketPayloads.ShipmentLine> lines() {
        List<MarketPayloads.ShipmentLine> lines = new ArrayList<>();
        for (Entry entry : entries) {
            if (lineProblem(entry) != null) {
                continue;
            }
            OptionalLong quoted = ClientMarketState.sellTotal(entry.item(), entry.quantity());
            if (quoted.isEmpty()) {
                return null;
            }
            lines.add(new MarketPayloads.ShipmentLine(entry.item(), entry.quantity(), quoted.getAsLong()));
        }
        return lines;
    }

    /** Sell all: asks to confirm, then sends every line that will sell with its estimate. */
    private void sellAll() {
        List<MarketPayloads.ShipmentLine> lines = lines();
        OptionalLong estimate = estimate();
        if (lines == null || lines.isEmpty() || waiting || estimate.isEmpty()) {
            return;
        }
        List<Component> text = new ArrayList<>();
        text.add(Component.translatable("screen.variable_economy_market.confirm.sell.what", PriceFormat.amount(sellingCount()), lines.size()));
        text.add(Component.translatable("screen.variable_economy_market.confirm.sell.estimate",
                PriceFormat.money(PriceFormat.amount(estimate.getAsLong()))).withColor(TEXT_GOOD));
        text.add(Component.translatable("screen.variable_economy_market.confirm.sell.guard"));
        if (lines.size() < entries.size()) {
            text.add(Component.translatable("screen.variable_economy_market.confirm.sell.left_out", entries.size() - lines.size()));
        }
        screen.confirm(Component.translatable("screen.variable_economy_market.confirm.sell.title"), text,
                Component.translatable("screen.variable_economy_market.confirm.sell"), () -> {
                    problems.clear();
                    waiting = true;
                    PacketDistributor.sendToServer(new MarketPayloads.ShipmentRequest(lines));
                    refreshButtons();
                });
    }

    /** The server's answer: sold items leave the bin, the others stay with their reason. */
    void applyOutcome(MarketPayloads.ShipmentOutcome outcome) {
        waiting = false;
        problems.clear();
        for (ShipmentService.LineOutcome line : outcome.lines()) {
            if (outcome.ok() && line.result() == MarketService.Result.OK) {
                Item item = BuiltInRegistries.ITEM.get(line.item());
                unmark(item, Integer.MAX_VALUE);
            } else {
                problems.put(line.item(), line);
            }
        }
        // Set after the unmarking, which clears it.
        paid = outcome.ok() ? outcome : null;
        refreshButtons();
    }

    private void refreshButtons() {
        if (sellButton == null) {
            return;
        }
        returnButton.active = !entries.isEmpty();
        List<MarketPayloads.ShipmentLine> lines = lines();
        boolean quoting = lines == null;
        boolean nothing = !quoting && lines.isEmpty();
        sellButton.active = !quoting && !nothing && !waiting && ClientMarketState.bulkSelling();
        sellButton.setTooltip(Tooltip.create(!ClientMarketState.bulkSelling() ? Component.translatable("screen.variable_economy_market.bin.off")
                : entries.isEmpty() ? Component.translatable("screen.variable_economy_market.bin.empty")
                : quoting ? Component.translatable("screen.variable_economy_market.quoting")
                : nothing ? Component.translatable("screen.variable_economy_market.bin.nothing_sells")
                : Component.translatable("screen.variable_economy_market.bin.sell.tooltip")));
    }

    // ---- Input -------------------------------------------------------------------------------------------------

    /**
     * In the inventory: click puts the whole stack in, right-click one more, shift-click every copy of that item. In
     * the bin: click takes one stack's worth out, right-click one, shift-click the whole line.
     */
    @Override
    boolean clicked(double mouseX, double mouseY, int button) {
        boolean rightClick = button == GLFW.GLFW_MOUSE_BUTTON_RIGHT;
        int slot = inventorySlotAt(mouseX, mouseY);
        if (slot >= 0 && slot < inventory().size()) {
            ItemStack stack = inventory().get(slot);
            if (Screen.hasShiftDown()) {
                markAll(stack.getItem());
            } else {
                mark(slot, rightClick ? 1 : Integer.MAX_VALUE);
            }
            return true;
        }
        if (!rightClick && list.clicked(mouseX, mouseY)) {
            return true;
        }
        int index = list.rowAt(mouseX, mouseY);
        if (index >= 0) {
            Entry entry = entries.get(index);
            int amount = Screen.hasShiftDown() ? Integer.MAX_VALUE : rightClick ? 1 : new ItemStack(entry.type()).getMaxStackSize();
            unmark(entry.type(), amount);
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

    /** The inventory slot under the mouse (0–8 the hotbar), or -1. */
    private int inventorySlotAt(double mouseX, double mouseY) {
        double x = mouseX - gridX;
        double y = mouseY - gridY - LABEL_HEIGHT;
        if (x < 0 || x >= GRID_WIDTH || y < 0) {
            return -1;
        }
        int column = (int) (x / SLOT);
        if (y < 3 * SLOT) {
            return 9 + (int) (y / SLOT) * INVENTORY_COLUMNS + column;
        }
        double hotbarY = y - 3 * SLOT - HOTBAR_GAP;
        return hotbarY >= 0 && hotbarY < SLOT ? column : -1;
    }

    private int slotX(int slot) {
        return gridX + slot % INVENTORY_COLUMNS * SLOT;
    }

    private int slotY(int slot) {
        return gridY + (slot < INVENTORY_COLUMNS ? LABEL_HEIGHT + 3 * SLOT + HOTBAR_GAP : LABEL_HEIGHT + (slot / INVENTORY_COLUMNS - 1) * SLOT);
    }

    // ---- Drawing -----------------------------------------------------------------------------------------------

    @Override
    void render(GuiGraphics graphics, int mouseX, int mouseY) {
        var font = screen.font();
        graphics.drawString(font, Component.translatable("screen.variable_economy_market.bin.title"), left, top + 1, TEXT_DIM, false);
        renderLines(graphics, mouseX, mouseY);
        renderFooter(graphics);
        renderInventory(graphics, mouseX, mouseY);
    }

    private void renderLines(GuiGraphics graphics, int mouseX, int mouseY) {
        int hovered = list.rowAt(mouseX, mouseY);
        int valueRight = list.right() - 2;
        for (int i = list.first(); i < list.end(); i++) {
            Entry entry = entries.get(i);
            list.rowBackground(graphics, i, false, hovered);
            int rowY = list.rowTop(i);
            int textY = rowY + 5;
            ItemStack stack = new ItemStack(entry.type());
            graphics.renderItem(stack, list.left + 2, rowY + 1);
            Component problem = lineProblem(entry);
            ShipmentService.LineOutcome refused = problems.get(entry.item());
            Component value;
            int color;
            if (problem != null) {
                value = problem;
                color = TEXT_DIM;
            } else if (refused != null) {
                value = refusedText(refused);
                color = TEXT_BAD;
            } else {
                OptionalLong quoted = ClientMarketState.sellTotal(entry.item(), entry.quantity());
                value = quoted.isPresent() ? Component.literal(PriceFormat.amount(quoted.getAsLong()))
                        : Component.translatable("screen.variable_economy_market.quoting.short");
                color = TEXT_GOOD;
            }
            String valueText = screen.font().plainSubstrByWidth(value.getString(), Math.max(40, (valueRight - list.left) / 2));
            int valueWidth = screen.font().width(valueText);
            graphics.drawString(screen.font(), valueText, valueRight - valueWidth, textY, color, false);
            String what = PriceFormat.amount(entry.quantity()) + " × " + stack.getHoverName().getString();
            screen.drawClipped(graphics, what, list.left + 22, textY, valueRight - valueWidth - 6 - list.left - 22,
                    problem != null ? TEXT_DIM : TEXT);
        }
        list.renderScrollbar(graphics);
        if (entries.isEmpty()) {
            screen.drawEmpty(graphics, Component.translatable("screen.variable_economy_market.bin.hint"), list.left, list.top - 10, list.width);
        }
    }

    /** The estimate for what will sell, and what the last sale paid. */
    private void renderFooter(GuiGraphics graphics) {
        int y = footerY;
        int r = listRight;
        graphics.fill(left, y, r, y + 1, 0x40FFFFFF);
        OptionalLong estimate = estimate();
        screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.bin.estimate"),
                entries.isEmpty() ? Component.translatable("screen.variable_economy_market.dash")
                        : estimate.isPresent() ? PriceFormat.money(PriceFormat.amount(estimate.getAsLong()))
                        : Component.translatable("screen.variable_economy_market.quoting.short"),
                TEXT_MONEY, left, r, y + 4);
        if (paid != null) {
            screen.infoLine(graphics, Component.translatable("screen.variable_economy_market.bin.paid"),
                    PriceFormat.money(PriceFormat.amount(paid.paid())), TEXT_GOOD, left, r, y + 14);
        } else if (waiting) {
            graphics.drawString(screen.font(), Component.translatable("screen.variable_economy_market.bin.selling"), left, y + 14, TEXT_DIM, false);
        }
    }

    private void renderInventory(GuiGraphics graphics, int mouseX, int mouseY) {
        var font = screen.font();
        graphics.drawString(font, Component.translatable("screen.variable_economy_market.bin.inventory"), gridX, gridY + 1, TEXT_DIM, false);
        List<ItemStack> items = inventory();
        int hoveredSlot = inventorySlotAt(mouseX, mouseY);
        for (int slot = 0; slot < MarketMenu.INVENTORY_SLOTS && slot < items.size(); slot++) {
            int sx = slotX(slot);
            int sy = slotY(slot);
            graphics.fill(sx, sy, sx + SLOT, sy + SLOT, SLOT_BORDER);
            graphics.fill(sx + 1, sy + 1, sx + SLOT - 1, sy + SLOT - 1, SLOT_BACKGROUND);
            ItemStack stack = items.get(slot);
            int remaining = stack.getCount() - marked[slot];
            if (!stack.isEmpty() && remaining > 0) {
                graphics.renderItem(stack, sx + 1, sy + 1);
                graphics.renderItemDecorations(font, stack, sx + 1, sy + 1, remaining == stack.getCount() ? null : String.valueOf(remaining));
                if (cantMark(stack) != null) {
                    graphics.pose().pushPose();
                    graphics.pose().translate(0, 0, 200);
                    graphics.fill(sx + 1, sy + 1, sx + SLOT - 1, sy + SLOT - 1, DIMMED);
                    graphics.pose().popPose();
                }
            }
            if (slot == hoveredSlot) {
                AbstractContainerScreen.renderSlotHighlight(graphics, sx + 1, sy + 1, 0);
            }
        }
    }

    private static Component refusedText(ShipmentService.LineOutcome line) {
        if (line.result() == MarketService.Result.PRICE_CHANGED) {
            return Component.translatable("screen.variable_economy_market.bin.price_dropped", PriceFormat.amount(line.total()));
        }
        return Component.translatable("screen.variable_economy_market.result." + line.result().name().toLowerCase(Locale.ROOT));
    }

    @Override
    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        int slot = inventorySlotAt(mouseX, mouseY);
        if (slot >= 0 && slot < inventory().size()) {
            ItemStack stack = inventory().get(slot);
            if (stack.isEmpty()) {
                return;
            }
            List<Component> lines = new ArrayList<>();
            Component reason = cantMark(stack);
            if (reason != null) {
                lines.add(reason.copy().withColor(TEXT_DIM));
            } else {
                MarketPayloads.Row row = ClientMarketState.rows().get(BuiltInRegistries.ITEM.getKey(stack.getItem()));
                lines.add(Component.translatable("screen.variable_economy_market.tooltip.sell",
                        PriceFormat.money(PriceFormat.unitPrice(row.exactSellPrice(), RoundingMode.FLOOR))).withColor(TEXT_GOOD));
                lines.add(Component.translatable("screen.variable_economy_market.bin.add_hint").withColor(TEXT_DIM));
            }
            screen.showTooltip(graphics, screen.tooltip(stack, lines), mouseX, mouseY);
            return;
        }
        int index = list.rowAt(mouseX, mouseY);
        if (index < 0) {
            return;
        }
        Entry entry = entries.get(index);
        List<Component> lines = new ArrayList<>();
        lines.add(new ItemStack(entry.type()).getHoverName());
        Component problem = lineProblem(entry);
        if (problem != null) {
            lines.add(Component.translatable("screen.variable_economy_market.bin.stays", problem).withColor(TEXT_DIM));
        } else {
            OptionalLong quoted = ClientMarketState.sellTotal(entry.item(), entry.quantity());
            if (quoted.isPresent()) {
                lines.add(Component.translatable("screen.variable_economy_market.bin.entry", PriceFormat.amount(entry.quantity()),
                        PriceFormat.money(PriceFormat.amount(quoted.getAsLong()))).withColor(TEXT_GOOD));
            }
        }
        ShipmentService.LineOutcome refused = problems.get(entry.item());
        if (refused != null && problem == null) {
            lines.add(refusedText(refused).copy().withColor(TEXT_BAD));
        }
        lines.add(Component.translatable("screen.variable_economy_market.bin.remove_hint").withColor(TEXT_DIM));
        screen.showTooltip(graphics, lines, mouseX, mouseY);
    }
}
