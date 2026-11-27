package variableeconomy.market.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * One of the market screen's four tabs. A tab shows a list (with sub-tabs, if it has them) and, once a row is picked,
 * that row's details: beside the list on a wide window, or in its place with a Back button on a narrow one. The screen
 * owns the frame (title, balance, tabs, search, status and the confirm dialog) and passes input on; coordinates here
 * are the screen's.
 */
abstract class Tab {
    protected final MarketScreen screen;
    /** The sub-tab showing, if the tab has any. */
    int subTab;

    Tab(MarketScreen screen) {
        this.screen = screen;
    }

    /** The tab's name in the tab bar. */
    abstract Component label();

    /** The tab's sub-tabs' names, shown in the toolbar while the list shows; none by default. */
    List<Component> subTabs() {
        return List.of();
    }

    /** Shows another sub-tab. */
    void selectSubTab(int index) {
        subTab = index;
    }

    /** Whether a picked row's details show in place of the list, with a Back button (on a narrow window). */
    boolean inDetails() {
        return false;
    }

    /** Back from the details to the list. */
    void back() {
    }

    /** Whether the toolbar shows the search box. */
    boolean showsSearch() {
        return !inDetails();
    }

    /** Room the tab's own toolbar controls need, right of the search box. */
    int toolbarWidth() {
        return 0;
    }

    /** Adds the tab's own toolbar controls, from {@code x} across. */
    void initToolbar(int x, int y) {
    }

    /** Adds the tab's widgets for its content, between {@code left}, {@code top}, {@code right} and {@code bottom}. */
    abstract void init(int left, int top, int right, int bottom);

    /** Called when the tab is switched to. */
    void shown() {
    }

    /** Rebuilds what the list shows, after the market or the search changed. */
    abstract void rebuild(String query);

    /** Every tick: refreshes buttons' labels and whether they can be pressed. */
    void tick() {
    }

    abstract void render(GuiGraphics graphics, int mouseX, int mouseY);

    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
    }

    /** A click that no widget took first. True if the tab used it. */
    boolean clicked(double mouseX, double mouseY, int button) {
        return false;
    }

    boolean scrolled(double mouseX, double mouseY, double amount) {
        return false;
    }

    boolean dragged(double mouseY) {
        return false;
    }

    boolean released() {
        return false;
    }
}
