package variableeconomy.market.data;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import variableeconomy.market.api.pricing.PriceHistoryView;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Recent trading per item, saved with the overworld in its own file: units players bought and sold per minute of game
 * time (1,200 ticks) for the last four hours, and the average unit price of each item's last sale and last purchase.
 * Pricing providers read it ({@link PriceHistoryView}); nothing else depends on it, so it isn't in backups. Only
 * minutes with trades are stored, and older ones are dropped as new trades come in.
 */
public final class MarketActivity extends SavedData {
    public static final String ID = "variable_economy_market_activity";
    /** Game ticks in one counted minute. */
    public static final long MINUTE = 1200;
    /** Minutes kept. */
    public static final long KEPT_MINUTES = PriceHistoryView.MAX_WINDOW_TICKS / MINUTE;
    private static final SavedData.Factory<MarketActivity> FACTORY = new SavedData.Factory<>(MarketActivity::new, MarketActivity::fromTag, null);

    /** One item's recent trading. Minutes map to {bought, sold}. */
    public static final class Item {
        private final TreeMap<Long, long[]> minutes = new TreeMap<>();
        private BigDecimal lastSell;
        private BigDecimal lastBuy;

        /** Units bought ({@code buy}) or sold in the minutes from {@code fromMinute} on. */
        public long count(boolean buy, long fromMinute) {
            long sum = 0;
            for (long[] counts : minutes.tailMap(fromMinute, true).values()) {
                sum += counts[buy ? 0 : 1];
            }
            return sum;
        }

        public Optional<BigDecimal> lastSell() {
            return Optional.ofNullable(lastSell);
        }

        public Optional<BigDecimal> lastBuy() {
            return Optional.ofNullable(lastBuy);
        }
    }

    private final Map<ResourceLocation, Item> items = new HashMap<>();

    public static MarketActivity get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, ID);
    }

    /** An item's activity; empty if nobody has traded it in the time kept. */
    public Optional<Item> item(ResourceLocation id) {
        return Optional.ofNullable(items.get(id));
    }

    /**
     * One item in the market's recent-trades feed: the last minute it was traded in, units bought and sold in the time
     * kept, and the average unit price of its last sale and last purchase (null if none is known).
     */
    public record Recent(ResourceLocation item, long lastMinute, long bought, long sold, BigDecimal lastSell, BigDecimal lastBuy) {
    }

    /**
     * Items traded in the time kept before {@code tick}, most recently traded first (then by ID), at most {@code limit}.
     * Counts only: who traded is never kept.
     */
    public List<Recent> recent(long tick, int limit) {
        long from = minute(tick) - KEPT_MINUTES + 1;
        List<Recent> found = new ArrayList<>();
        items.forEach((id, item) -> {
            if (item.minutes.isEmpty() || item.minutes.lastKey() < from) {
                return;
            }
            found.add(new Recent(id, item.minutes.lastKey(), item.count(true, from), item.count(false, from),
                    item.lastSell, item.lastBuy));
        });
        found.sort(Comparator.comparingLong(Recent::lastMinute).reversed().thenComparing(r -> r.item().toString()));
        return found.size() > limit ? List.copyOf(found.subList(0, limit)) : found;
    }

    /** The minute a tick falls in. */
    public static long minute(long tick) {
        return Math.floorDiv(tick, MINUTE);
    }

    /**
     * Counts a trade: {@code qty} units bought ({@code buy}) or sold at {@code tick}, for {@code total} bits.
     */
    public void record(ResourceLocation id, boolean buy, long qty, long total, long tick) {
        if (qty <= 0) {
            return;
        }
        Item item = items.computeIfAbsent(id, k -> new Item());
        long minute = minute(tick);
        long[] counts = item.minutes.computeIfAbsent(minute, k -> new long[2]);
        int slot = buy ? 0 : 1;
        counts[slot] = counts[slot] > Long.MAX_VALUE - qty ? Long.MAX_VALUE : counts[slot] + qty;
        BigDecimal unit = BigDecimal.valueOf(total).divide(BigDecimal.valueOf(qty), 6, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros();
        if (buy) {
            item.lastBuy = unit;
        } else {
            item.lastSell = unit;
        }
        item.minutes.headMap(minute - KEPT_MINUTES, true).clear();
        setDirty();
    }

    /** Drops minutes older than the time kept, at {@code tick}. Items left with nothing but last prices stay. */
    public void prune(long tick) {
        long oldest = minute(tick) - KEPT_MINUTES;
        boolean changed = false;
        for (Item item : items.values()) {
            Map<Long, long[]> old = item.minutes.headMap(oldest, true);
            if (!old.isEmpty()) {
                old.clear();
                changed = true;
            }
        }
        if (changed) {
            setDirty();
        }
    }

    /** Forgets an item. */
    public void forget(ResourceLocation id) {
        if (items.remove(id) != null) {
            setDirty();
        }
    }

    public static MarketActivity fromTag(CompoundTag tag, HolderLookup.Provider registries) {
        MarketActivity data = new MarketActivity();
        CompoundTag all = tag.getCompound("items");
        for (String key : all.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            if (id == null) {
                continue;
            }
            CompoundTag entry = all.getCompound(key);
            Item item = new Item();
            long[] minutes = entry.getLongArray("m");
            long[] bought = entry.getLongArray("b");
            long[] sold = entry.getLongArray("s");
            for (int i = 0; i < minutes.length && i < bought.length && i < sold.length; i++) {
                item.minutes.put(minutes[i], new long[] {Math.max(0, bought[i]), Math.max(0, sold[i])});
            }
            item.lastBuy = decimal(entry, "lb");
            item.lastSell = decimal(entry, "ls");
            data.items.put(id, item);
        }
        return data;
    }

    private static BigDecimal decimal(CompoundTag tag, String key) {
        if (!tag.contains(key)) {
            return null;
        }
        try {
            return new BigDecimal(tag.getString(key));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag all = new CompoundTag();
        items.forEach((id, item) -> {
            CompoundTag entry = new CompoundTag();
            int n = item.minutes.size();
            long[] minutes = new long[n];
            long[] bought = new long[n];
            long[] sold = new long[n];
            int i = 0;
            for (Map.Entry<Long, long[]> minute : item.minutes.entrySet()) {
                minutes[i] = minute.getKey();
                bought[i] = minute.getValue()[0];
                sold[i] = minute.getValue()[1];
                i++;
            }
            entry.putLongArray("m", minutes);
            entry.putLongArray("b", bought);
            entry.putLongArray("s", sold);
            if (item.lastBuy != null) {
                entry.putString("lb", item.lastBuy.toPlainString());
            }
            if (item.lastSell != null) {
                entry.putString("ls", item.lastSell.toPlainString());
            }
            all.put(id.toString(), entry);
        });
        tag.putInt("version", 1);
        tag.put("items", all);
        return tag;
    }
}
