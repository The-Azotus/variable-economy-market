package variableeconomy.market.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import variableeconomy.market.menu.MarketMenu;
import variableeconomy.market.network.MarketPayloads;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The market screen, in four tabs. Browse finds items and shows their prices (with a feed of what was traded
 * recently); Buy purchases them; the Shipping Bin sells many items at once, all or nothing; History lists the player's
 * own trades. This class is the frame around the tabs: the title and balance, the tab bar, the sub-tabs or Back
 * button, the search, the status line, and the box that asks to confirm a purchase or a sale.
 *
 * <p>The screen sizes itself to the window, up to {@link #MAX_WIDTH} by {@link #MAX_HEIGHT}. On a wide window a
 * picked item's details sit beside the list; on a narrow one they take the list's place, with a Back button.
 */
public final class MarketScreen extends AbstractContainerScreen<MarketMenu> {
    /** The largest the screen grows to, so rows stay readable on a big window at GUI scale 1. */
    static final int MAX_WIDTH = 600;
    static final int MAX_HEIGHT = 400;
    /** At least this wide, a picked item's details sit beside the list. */
    static final int WIDE_MIN_WIDTH = 440;
    static final int MARGIN = 8;
    static final int TITLE_Y = 4;
    static final int TAB_Y = 20;
    static final int TOOLBAR_Y = 42;
    static final int CONTENT_Y = 64;
    /** Room left under the content for the status line. */
    static final int STATUS_HEIGHT = 14;
    /** How often the recent-trades feed is asked for again while the screen is open (30 seconds). */
    private static final int FEED_INTERVAL_TICKS = 600;

    static final int PANEL = 0xF0202024;
    static final int PANEL_BORDER = 0xFF5A5A64;
    static final int ROW_ALT = 0x18FFFFFF;
    static final int ROW_HOVER = 0x30FFFFFF;
    static final int ROW_SELECTED = 0x50FFFFFF;
    static final int TEXT = 0xFFFFFF;
    static final int TEXT_DIM = 0xA0A0A8;
    static final int TEXT_OFF = 0x606068;
    static final int TEXT_GOOD = 0x6EE07A;
    static final int TEXT_BAD = 0xFF6B6B;
    static final int TEXT_MONEY = 0xF2C94C;

    /** Lower-case mod display names by namespace, for {@code @mod} searches. The mod list never changes in a session. */
    private static final Map<String, String> MOD_NAMES = new HashMap<>();
    /** The tab showing, kept while the game runs so the screen reopens where it was. */
    private static int lastTab;

    private final BrowseTab browse = new BrowseTab(this);
    private final BuyTab buy = new BuyTab(this);
    private final ShippingBinTab bin = new ShippingBinTab(this);
    private final HistoryTab history = new HistoryTab(this);
    private final List<Tab> tabs = List.of(browse, buy, bin, history);
    private int current = lastTab;
    EditBox search;
    private String searchText = "";
    /** The confirm box showing, if any; while it shows, nothing beneath takes input. */
    @Nullable
    private ConfirmDialog dialog;
    @Nullable
    private Categories categories;

    private int seenVersion = -1;
    private String seenQuery = "";
    /** Set when a tab's list must be rebuilt now, whatever changed. */
    boolean listDirty = true;
    private int ticksSinceFeed = FEED_INTERVAL_TICKS;
    private boolean opened;

    public MarketScreen(MarketMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    // The tabs reach the screen's protected parts through these.

    Font font() {
        return font;
    }

    net.minecraft.client.Minecraft minecraft() {
        return minecraft;
    }

    int leftPos() {
        return leftPos;
    }

    int topPos() {
        return topPos;
    }

    /** Whether the screen is wide enough for a picked item's details to sit beside the list. */
    boolean wide() {
        return imageWidth >= WIDE_MIN_WIDTH;
    }

    <T extends GuiEventListener & Renderable & NarratableEntry> T add(T widget) {
        return addRenderableWidget(widget);
    }

    private Tab tab() {
        return tabs.get(current);
    }

    ShippingBinTab bin() {
        return bin;
    }

    @Override
    protected void init() {
        imageWidth = Math.min(MAX_WIDTH, width - MARGIN);
        imageHeight = Math.min(MAX_HEIGHT, height - MARGIN);
        super.init();
        int x = leftPos;
        int y = topPos;
        Tab tab = tab();
        if (!opened) {
            // init() runs again on every resize; the tab the screen opens on is shown once.
            opened = true;
            tab.shown();
        }

        // The tab bar.
        int tabWidth = Math.min(110, (imageWidth - 2 * MARGIN - 3 * 2) / tabs.size());
        for (int i = 0; i < tabs.size(); i++) {
            int index = i;
            Button button = addRenderableWidget(Button.builder(tabs.get(i).label(), b -> selectTab(index))
                    .bounds(x + MARGIN + i * (tabWidth + 2), y + TAB_Y, tabWidth, 18).build());
            button.active = i != current;
        }

        // The toolbar: Back or the sub-tabs, the search, then the tab's own controls.
        int toolX = x + MARGIN;
        int right = x + imageWidth - MARGIN;
        if (tab.inDetails()) {
            addRenderableWidget(Button.builder(Component.translatable("screen.variable_economy_market.back"), b -> back())
                    .bounds(toolX, y + TOOLBAR_Y, 50, 18).build());
            toolX += 54;
        } else {
            List<Component> subTabs = tab.subTabs();
            for (int i = 0; i < subTabs.size(); i++) {
                int index = i;
                int w = Math.max(40, font.width(subTabs.get(i)) + 10);
                Button button = addRenderableWidget(Button.builder(subTabs.get(i), b -> selectSubTab(index))
                        .bounds(toolX, y + TOOLBAR_Y, w, 18).build());
                button.active = i != tab.subTab;
                toolX += w + 2;
            }
            if (!subTabs.isEmpty()) {
                toolX += 4;
            }
        }
        int searchWidth = 0;
        if (tab.showsSearch()) {
            searchWidth = Mth.clamp(right - tab.toolbarWidth() - 4 - toolX, 60, 150);
            search = new EditBox(font, toolX, y + TOOLBAR_Y + 2, searchWidth, 14, Component.translatable("screen.variable_economy_market.search"));
            search.setHint(Component.translatable("screen.variable_economy_market.search").withColor(TEXT_DIM));
            search.setTooltip(Tooltip.create(Component.translatable("screen.variable_economy_market.search.tooltip")));
            search.setMaxLength(50);
            search.setValue(searchText);
            search.setResponder(value -> searchText = value);
            addRenderableWidget(search);
            searchWidth += 4;
        } else {
            search = null;
        }
        tab.initToolbar(toolX + searchWidth, y + TOOLBAR_Y);
        tab.init(x + MARGIN, y + CONTENT_Y, right, y + imageHeight - STATUS_HEIGHT);

        seenVersion = -1;
    }

    private void selectTab(int index) {
        click();
        showTab(index);
    }

    private void showTab(int index) {
        current = index;
        lastTab = index;
        tab().shown();
        relayout();
    }

    private void selectSubTab(int index) {
        click();
        tab().selectSubTab(index);
        relayout();
    }

    private void back() {
        click();
        tab().back();
        relayout();
    }

    /** Lays the screen out again: after the tab, sub-tab, view or picked item changed. */
    void relayout() {
        listDirty = true;
        rebuildWidgets();
    }

    void click() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    /** Shows Browse with {@code item} picked. */
    void openBrowse(ResourceLocation item) {
        browse.pick(item);
        showTab(tabs.indexOf(browse));
    }

    /** Shows Buy with {@code item} picked. */
    void openBuy(ResourceLocation item) {
        buy.pick(item);
        showTab(tabs.indexOf(buy));
    }

    /** Marks every copy of {@code item} the player holds in the Shipping Bin, and shows the bin. */
    void openBinWith(ResourceLocation item) {
        bin.markAll(BuiltInRegistries.ITEM.get(item));
        showTab(tabs.indexOf(bin));
    }

    /** Shows the box asking to confirm {@code onConfirm}. */
    void confirm(Component title, List<Component> lines, Component confirmLabel, Runnable onConfirm) {
        dialog = new ConfirmDialog(title, lines, confirmLabel, onConfirm);
        setFocused(null);
    }

    /** The screen's categories, as the server last sent them. */
    Categories categories() {
        MarketPayloads.Categories sent = ClientMarketState.categories();
        if (categories == null || !categories.from(sent)) {
            categories = new Categories(sent);
        }
        return categories;
    }

    // ---- State -----------------------------------------------------------------------------------------------

    @Override
    protected void containerTick() {
        super.containerTick();
        // The bin follows the inventory, and takes its answer, whichever tab shows.
        MarketPayloads.ShipmentOutcome outcome = ClientMarketState.takeShipmentOutcome();
        if (outcome != null) {
            bin.applyOutcome(outcome);
        }
        bin.sync();
        if (++ticksSinceFeed >= FEED_INTERVAL_TICKS) {
            ticksSinceFeed = 0;
            PacketDistributor.sendToServer(new MarketPayloads.FeedRequest());
        }
        String query = searchText.trim().toLowerCase(Locale.ROOT);
        if (listDirty || seenVersion != ClientMarketState.version() || !query.equals(seenQuery)) {
            listDirty = false;
            seenVersion = ClientMarketState.version();
            seenQuery = query;
            tab().rebuild(query);
        }
        tab().tick();
    }

    @Override
    public void removed() {
        super.removed();
        ClientMarketState.clear();
    }

    /** Every space-separated term must match: {@code @mod}, {@code #tag}, or a plain word (see {@link #matchesTerm}). */
    static boolean matches(ResourceLocation item, String query) {
        for (String term : query.split("\\s+")) {
            if (!term.isEmpty() && !matchesTerm(item, term)) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code @create} matches the mod's display name or ID; {@code #ingots} matches a tag's path, and {@code #c:ingots}
     * the full tag ID. A plain word matches the display name or the ID's path. The namespace only counts when the
     * word contains ':', or every vanilla item would match "mine".
     */
    private static boolean matchesTerm(ResourceLocation item, String term) {
        if (term.startsWith("@")) {
            String mod = term.substring(1);
            return item.getNamespace().contains(mod) || modName(item.getNamespace()).contains(mod);
        }
        if (term.startsWith("#")) {
            String tag = term.substring(1);
            boolean full = tag.contains(":");
            return BuiltInRegistries.ITEM.wrapAsHolder(BuiltInRegistries.ITEM.get(item)).tags()
                    .anyMatch(key -> (full ? key.location().toString() : key.location().getPath()).contains(tag));
        }
        if (term.contains(":")) {
            return item.toString().contains(term);
        }
        return item.getPath().contains(term) || displayName(item).toLowerCase(Locale.ROOT).contains(term);
    }

    /** A mod's display name in lower case, or "" for a namespace no loaded mod owns. */
    private static String modName(String namespace) {
        return MOD_NAMES.computeIfAbsent(namespace, ns -> ModList.get().getModContainerById(ns)
                .map(container -> container.getModInfo().getDisplayName().toLowerCase(Locale.ROOT))
                .orElse(""));
    }

    /** A mod's display name as it shows, or its namespace. */
    static String modDisplayName(String namespace) {
        return ModList.get().getModContainerById(namespace).map(c -> c.getModInfo().getDisplayName()).orElse(namespace);
    }

    // ---- Input -----------------------------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (dialog != null) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                int clicked = dialog.clicked(mouseX, mouseY, width);
                if (clicked != 0) {
                    click();
                    ConfirmDialog was = dialog;
                    dialog = null;
                    if (clicked > 0) {
                        was.confirm();
                    }
                }
            }
            return true;
        }
        if ((button == GLFW.GLFW_MOUSE_BUTTON_LEFT || button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) && tab().clicked(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (dialog != null) {
            return true;
        }
        return tab().scrolled(mouseX, mouseY, scrollY) || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (dialog == null && tab().dragged(mouseY)) {
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && tab().released()) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (dialog != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                dialog = null;
            } else if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                ConfirmDialog was = dialog;
                dialog = null;
                was.confirm();
            }
            return true;
        }
        // Keep typing in a text box from triggering the inventory key, which would close the screen.
        if (keyCode != GLFW.GLFW_KEY_ESCAPE && getFocused() instanceof EditBox box && box.canConsumeInput()) {
            // Enter leaves a number box: every box but the search.
            if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) && box != search) {
                setFocused(null);
                return true;
            }
            box.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ---- Rendering -------------------------------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Beneath the confirm box, nothing reacts to the mouse.
        int mx = dialog == null ? mouseX : -1;
        int my = dialog == null ? mouseY : -1;
        super.render(graphics, mx, my, partialTick);
        if (dialog == null) {
            tab().renderTooltip(graphics, mouseX, mouseY);
        } else {
            dialog.render(graphics, font, width, height, mouseX, mouseY);
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;
        graphics.fill(x - 1, y - 1, x + imageWidth + 1, y + imageHeight + 1, PANEL_BORDER);
        graphics.fill(x, y, x + imageWidth, y + imageHeight, PANEL);
        graphics.drawString(font, title, x + MARGIN, y + TITLE_Y + 3, TEXT, false);
        graphics.fill(x + MARGIN, y + TOOLBAR_Y - 3, x + imageWidth - MARGIN, y + TOOLBAR_Y - 2, PANEL_BORDER);
        graphics.fill(x + MARGIN, y + CONTENT_Y - 3, x + imageWidth - MARGIN, y + CONTENT_Y - 2, PANEL_BORDER);
        tab().render(graphics, mouseX, mouseY);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        // The balance, top right, in full when it fits beside the title.
        Component balance = balanceText(ClientMarketState.balance(), false);
        if (MARGIN + font.width(title) + 16 + font.width(balance) > imageWidth - MARGIN) {
            balance = balanceText(ClientMarketState.balance(), true);
        }
        drawRight(graphics, balance, imageWidth - MARGIN, TITLE_Y + 3, TEXT_MONEY);
        Component status = ClientMarketState.status();
        if (!status.getString().isEmpty()) {
            graphics.drawString(font, font.plainSubstrByWidth(status.getString(), imageWidth - 2 * MARGIN), MARGIN, imageHeight - 11,
                    ClientMarketState.statusIsError() ? TEXT_BAD : TEXT_GOOD, false);
        }
    }

    /** "Bank: 1,234 bits"; abbreviated ("Bank: 123k bits") where the full amount doesn't fit. */
    private static Component balanceText(long balance, boolean abbreviated) {
        String amount = abbreviated ? PriceFormat.compact(balance) : PriceFormat.amount(balance);
        return Component.translatable("screen.variable_economy_market.balance", PriceFormat.money(amount));
    }

    // ---- Drawing helpers the tabs share ------------------------------------------------------------------------

    void drawRight(GuiGraphics graphics, Component text, int right, int y, int color) {
        graphics.drawString(font, text, right - font.width(text), y, color, false);
    }

    /** Text cut to {@code width}. */
    void drawClipped(GuiGraphics graphics, String text, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(text, Math.max(0, width)), x, y, color, false);
    }

    /** A label on the left and its value on the right of one line. */
    void infoLine(GuiGraphics graphics, Component label, Component value, int color, int left, int right, int y) {
        graphics.drawString(font, label, left, y, TEXT_DIM, false);
        drawRight(graphics, value, right, y, color);
    }

    /** Wrapped text from {@code top} down to {@code bottom}. Returns where the next line would go. */
    int drawWrapped(GuiGraphics graphics, Component text, int left, int top, int width, int bottom, int color) {
        int y = top;
        for (FormattedCharSequence line : font.split(text, Math.max(10, width))) {
            if (y + 9 > bottom) {
                break;
            }
            graphics.drawString(font, line, left, y, color, false);
            y += 10;
        }
        return y;
    }

    /** Centred, wrapped text for an empty list. */
    void drawEmpty(GuiGraphics graphics, Component text, int left, int top, int width) {
        List<FormattedCharSequence> lines = font.split(text, Math.max(10, width - 8));
        for (int i = 0; i < lines.size(); i++) {
            graphics.drawCenteredString(font, lines.get(i), left + width / 2, top + 20 + i * 10, TEXT_DIM);
        }
    }

    /** The item's own tooltip with {@code extra} lines after it. */
    List<Component> tooltip(ItemStack stack, List<Component> extra) {
        List<Component> lines = new ArrayList<>(getTooltipFromItem(minecraft, stack));
        lines.addAll(extra);
        return lines;
    }

    void showTooltip(GuiGraphics graphics, List<Component> lines, int mouseX, int mouseY) {
        graphics.renderTooltip(font, lines, Optional.empty(), mouseX, mouseY);
    }

    static String displayName(ResourceLocation item) {
        return BuiltInRegistries.ITEM.get(item).getDescription().getString();
    }

    static String displayName(MarketPayloads.Row row) {
        return displayName(row.item());
    }

    static ItemStack stack(ResourceLocation item) {
        return new ItemStack(BuiltInRegistries.ITEM.get(item));
    }
}
