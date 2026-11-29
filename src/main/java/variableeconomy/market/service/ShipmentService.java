package variableeconomy.market.service;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import variableeconomy.core.api.AccountId;
import variableeconomy.core.api.CoreApi;
import variableeconomy.market.MarketSettings;
import variableeconomy.market.api.event.MarketTradeEvent;
import variableeconomy.market.service.MarketService.Result;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Shipments: the market screen's Shipping Bin sold in one go. A shipment is all or nothing. Lines the market can't buy
 * at all (not listed or locked, not bought, or no room under the item's maximum stock) are left out first and
 * reported; every other line is then checked in full before anything changes, and if any check fails nothing is sold.
 * <p>
 * Each line is priced as one sale of that many units (so a large line gets the falling price a large sale gets), and
 * must pay at least the total the player was shown for it. The lines are then made one after another as single sales
 * ({@link MarketService#applySale}), each paid into the account on its own, and their events are posted once all are
 * done. Server thread only.
 */
public final class ShipmentService {
    /** The most lines one shipment may hold: one per main-inventory slot. */
    public static final int MAX_LINES = 36;

    /** Results that leave a line out of the shipment instead of refusing it: the market won't take that item now. */
    private static final Set<Result> LEFT_OUT = Set.of(Result.NOT_LISTED, Result.SELL_DISABLED, Result.STOCK_FULL);

    private ShipmentService() {
    }

    /** One line of a shipment: how many of an item to sell, and the total the player was shown for them. */
    public record Line(ResourceLocation item, int quantity, long quotedTotal) {
    }

    /**
     * How one line went. When the shipment went through: {@code OK} with what it sold and paid, or the reason it was
     * left out. When it was refused: the reason for each line that refused it (with the new total for
     * {@code PRICE_CHANGED}), and the lines left out; the other lines aren't listed.
     */
    public record LineOutcome(ResourceLocation item, Result result, int quantity, long total) {
    }

    /**
     * A shipment's outcome. {@code result} is {@code OK} when it sold, with {@code paid} the bits paid; otherwise the
     * first reason it was refused, and nothing changed.
     */
    public record Outcome(Result result, long paid, List<LineOutcome> lines) {
        public boolean ok() {
            return result == Result.OK;
        }

        static Outcome refused(Result result) {
            return new Outcome(result, 0, List.of());
        }
    }

    /** Sells a shipment for {@code player}, paid into their active account. */
    public static Outcome sell(ServerPlayer player, List<Line> lines) {
        MarketService.requireServerThread(player);
        return sell(player, lines, CoreApi.accounts().active(player));
    }

    /** Sells a shipment for {@code player}, paid into {@code account}. */
    public static Outcome sell(ServerPlayer player, List<Line> lines, AccountId account) {
        MarketService.requireServerThread(player);
        Objects.requireNonNull(account, "account");
        if (!MarketService.canTrade(player)) {
            return Outcome.refused(Result.NOT_ALLOWED);
        }
        if (!MarketSettings.bulkSelling()) {
            return Outcome.refused(Result.SELL_DISABLED);
        }
        if (lines.isEmpty() || lines.size() > MAX_LINES) {
            return Outcome.refused(Result.INVALID_QUANTITY);
        }
        // By the item each name resolves to, so a registry alias can't name one item twice.
        Set<Object> seen = new HashSet<>();
        for (Line line : lines) {
            Object item = BuiltInRegistries.ITEM.getOptional(line.item()).<Object>map(i -> i).orElse(line.item());
            if (!seen.add(item)) {
                // The screen sends each item once; two lines for one item would be priced as if the other weren't there.
                return Outcome.refused(Result.INVALID_QUANTITY);
            }
        }

        // Check every line. Nothing changes here.
        List<MarketService.PreparedSale> sales = new ArrayList<>();
        List<LineOutcome> leftOut = new ArrayList<>();
        List<LineOutcome> refusing = new ArrayList<>();
        for (Line line : lines) {
            Optional<Item> item = BuiltInRegistries.ITEM.getOptional(line.item());
            if (item.isEmpty()) {
                leftOut.add(new LineOutcome(line.item(), Result.NOT_LISTED, 0, 0));
                continue;
            }
            MarketService.SaleCheck check = MarketService.checkSale(player, item.get(), line.quantity(),
                    MarketService.Expected.orBetter(line.quotedTotal()));
            if (check.sale() != null) {
                sales.add(check.sale());
            } else if (LEFT_OUT.contains(check.failure().result())) {
                leftOut.add(new LineOutcome(line.item(), check.failure().result(), 0, 0));
            } else {
                refusing.add(new LineOutcome(line.item(), check.failure().result(), 0, check.failure().total()));
            }
        }
        if (!refusing.isEmpty()) {
            return new Outcome(refusing.get(0).result(), 0, concat(refusing, leftOut));
        }
        if (sales.isEmpty()) {
            return new Outcome(leftOut.get(0).result(), 0, leftOut);
        }
        long sum = 0;
        for (MarketService.PreparedSale sale : sales) {
            try {
                sum = Math.addExact(sum, sale.total());
            } catch (ArithmeticException e) {
                return new Outcome(Result.TOO_LARGE, 0, leftOut);
            }
        }
        Result accountCheck = MarketService.checkSaleAccount(player, account, sum);
        if (accountCheck != Result.OK) {
            return new Outcome(accountCheck, 0, leftOut);
        }

        // Everything has been checked; nothing below can fail. Each sale is for a different item, so making one
        // doesn't change what another was checked against.
        List<MarketTradeEvent> events = new ArrayList<>();
        List<LineOutcome> sold = new ArrayList<>();
        for (MarketService.PreparedSale sale : sales) {
            events.add(MarketService.applySale(player, sale, account));
            sold.add(new LineOutcome(BuiltInRegistries.ITEM.getKey(sale.item()), Result.OK, sale.quantity(), sale.total()));
        }
        MarketEvents.postAll(events);
        return new Outcome(Result.OK, sum, concat(sold, leftOut));
    }

    private static List<LineOutcome> concat(List<LineOutcome> first, List<LineOutcome> second) {
        List<LineOutcome> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }
}
