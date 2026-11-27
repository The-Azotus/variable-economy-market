package variableeconomy.market.data;

import variableeconomy.market.catalog.CatalogEntry;
import variableeconomy.market.api.pricing.ProviderState;
import variableeconomy.market.service.PriceModel;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * The market's shared state, saved with the overworld: stock per item, and each item's pricing state (its provider's
 * numbers, such as the supply/demand factor) with the overworld game tick it was last written. Kept apart from the catalog so editing prices never touches it.
 * It also counts the money and units that have gone through the market (see {@link Totals}).
 * Items dropped from the catalog keep their state in case they are listed again.
 * Only {@code MarketService} and admin commands should change it.
 */
public final class MarketStockData extends SavedData {
    public static final String ID = "variable_economy_market";
    /**
     * 5 keeps each item's pricing provider state instead of a price factor; format 4's factors load as price_factor
     * states. 6 adds the next unit's payout and charge to each history point; points from before have none.
     */
    private static final int FORMAT_VERSION = 6;
    private static final SavedData.Factory<MarketStockData> FACTORY =
            new SavedData.Factory<>(MarketStockData::new, MarketStockData::fromTag, null);
    /** Most points kept per item. At one point per recovery interval that is about an hour at the default. */
    public static final int HISTORY_CAP = 64;

    /** A factor as last written. Absent from the map means 1.0. */
    public record Factor(double value, long lastTick) {
    }

    /**
     * An item's pricing state as last written: which provider it belongs to, its numbers, and the game tick. Absent
     * means the provider's rest state.
     */
    public record StoredPrice(ResourceLocation provider, ProviderState state, long tick) {
    }

    private static final ResourceLocation PRICE_FACTOR = ResourceLocation.fromNamespaceAndPath("variable_economy_market", "price_factor");

    private final Map<ResourceLocation, Long> stock = new HashMap<>();
    private final Map<ResourceLocation, StoredPrice> prices = new HashMap<>();
    /** States of providers an item was switched away from, by item and provider, kept in case it's switched back. */
    private final Map<ResourceLocation, Map<ResourceLocation, StoredPrice>> parked = new HashMap<>();
    private final Map<ResourceLocation, History> history = new HashMap<>();
    private Totals totals = Totals.ZERO;
    private final Map<ResourceLocation, Totals> itemTotals = new HashMap<>();

    /**
     * Recent prices for one item, oldest first, at most {@link #HISTORY_CAP}. Each point holds from that game tick
     * until the next point; the last one holds until now. {@code factors} is the price index (1.0 normal); {@code pays}
     * and {@code charges} are what the market paid and charged for the next unit, NaN for points saved before they
     * were kept.
     */
    public record History(long[] ticks, float[] factors, double[] pays, double[] charges) {
        /** Points without prices. */
        public History(long[] ticks, float[] factors) {
            this(ticks, factors, nans(ticks.length), nans(ticks.length));
        }

        public int size() {
            return ticks.length;
        }

        static double[] nans(int n) {
            double[] values = new double[n];
            Arrays.fill(values, Double.NaN);
            return values;
        }

        History copy() {
            return new History(ticks.clone(), factors.clone(), pays.clone(), charges.clone());
        }
    }

    /**
     * Lifetime money and units through the market, in bits. The market keeps no balance of its own: what it pays
     * sellers is new money, and what buyers pay it leaves the economy. Counts saturate rather than overflow.
     *
     * @param paidOut   paid to players for items they sold (money created)
     * @param collected paid by players for items they bought (money destroyed)
     */
    public record Totals(long paidOut, long collected, long unitsSold, long unitsBought) {
        public static final Totals ZERO = new Totals(0, 0, 0, 0);

        Totals plus(boolean buy, long qty, long total) {
            return buy
                    ? new Totals(paidOut, add(collected, total), unitsSold, add(unitsBought, qty))
                    : new Totals(add(paidOut, total), collected, add(unitsSold, qty), unitsBought);
        }

        /** Money the market has added to the economy overall; negative when it has removed more than it created. */
        public long netCreated() {
            return paidOut - collected;
        }

        private static long add(long a, long b) {
            long sum = a + b;
            return sum < a ? Long.MAX_VALUE : sum;
        }

        long[] toArray() {
            return new long[] {paidOut, collected, unitsSold, unitsBought};
        }

        static Totals fromArray(long[] values) {
            return values.length == 4 ? new Totals(Math.max(0, values[0]), Math.max(0, values[1]), Math.max(0, values[2]),
                    Math.max(0, values[3])) : ZERO;
        }
    }

    public static MarketStockData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, ID);
    }

    /** Overworld game time: the clock factors recover by. It doesn't advance while the server is stopped. */
    public static long now(MinecraftServer server) {
        return server.overworld().getGameTime();
    }

    public long getStock(ResourceLocation item) {
        return stock.getOrDefault(item, 0L);
    }

    public void setStock(ResourceLocation item, long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Stock cannot be negative: " + item + " = " + amount);
        }
        stock.put(item, amount);
        setDirty();
    }

    public Map<ResourceLocation, Long> view() {
        return Collections.unmodifiableMap(stock);
    }

    /** The item's pricing state as last written, if any. */
    public java.util.Optional<StoredPrice> price(ResourceLocation item) {
        return java.util.Optional.ofNullable(prices.get(item));
    }

    /** The item's state for one provider: its current one if that provider wrote it, else one kept from before. */
    public java.util.Optional<StoredPrice> price(ResourceLocation item, ResourceLocation provider) {
        StoredPrice current = prices.get(item);
        if (current != null && current.provider().equals(provider)) {
            return java.util.Optional.of(current);
        }
        return java.util.Optional.ofNullable(parked.getOrDefault(item, Map.of()).get(provider));
    }

    /**
     * Stores an item's pricing state; null means "at rest" and removes it. A state written by another provider than
     * the current one keeps the current one aside ({@link #price(ResourceLocation, ResourceLocation)}).
     */
    public void setPrice(ResourceLocation item, StoredPrice price) {
        if (price == null) {
            prices.remove(item);
        } else {
            StoredPrice current = prices.get(item);
            if (current != null && !current.provider().equals(price.provider())) {
                parked.computeIfAbsent(item, k -> new HashMap<>()).put(current.provider(), current);
            }
            Map<ResourceLocation, StoredPrice> kept = parked.get(item);
            if (kept != null) {
                kept.remove(price.provider());
                if (kept.isEmpty()) {
                    parked.remove(item);
                }
            }
            prices.put(item, price);
        }
        setDirty();
    }

    /** Puts one provider's state of an item back to rest, whether current or kept aside. */
    public void clearPrice(ResourceLocation item, ResourceLocation provider) {
        StoredPrice current = prices.get(item);
        if (current != null && current.provider().equals(provider)) {
            prices.remove(item);
            setDirty();
        }
        Map<ResourceLocation, StoredPrice> kept = parked.get(item);
        if (kept != null && kept.remove(provider) != null) {
            if (kept.isEmpty()) {
                parked.remove(item);
            }
            setDirty();
        }
    }

    /** Every stored pricing state. */
    public Map<ResourceLocation, StoredPrice> pricesView() {
        return Collections.unmodifiableMap(prices);
    }

    /** Replaces every stored pricing state, e.g. from a backup. */
    public void replacePrices(Map<ResourceLocation, StoredPrice> restored) {
        prices.clear();
        parked.clear();
        prices.putAll(restored);
        setDirty();
    }

    /**
     * The item's price factor (its {@code price_factor} state) with recovery applied up to {@code now}; 1.0 when it has
     * none. Read only: nothing is written.
     */
    public double factor(ResourceLocation item, long now, double recovery, int intervalTicks) {
        StoredPrice stored = prices.get(item);
        if (stored == null || !stored.provider().equals(PRICE_FACTOR)) {
            return 1.0;
        }
        return PriceModel.recovered(stored.state().get("s", 1.0), stored.tick(), now, recovery, intervalTicks);
    }

    /** Stores a price factor (a {@code price_factor} state) as of {@code now}. 1.0 is stored as "no entry". */
    public void setFactor(ResourceLocation item, double value, long now) {
        setPrice(item, value == 1.0 ? null : new StoredPrice(PRICE_FACTOR, ProviderState.of("s", value), now));
    }

    /** Puts an item's price back to rest. Returns whether it had moved. */
    public boolean resetFactor(ResourceLocation item) {
        boolean had = prices.remove(item) != null;
        had |= parked.remove(item) != null;
        if (had) {
            setDirty();
        }
        return had;
    }

    /**
     * Drops everything saved about an item: stock, price factor, history and its own money counts. The overall money
     * counts keep what it traded. For items that no longer exist in the game; returns whether anything was saved.
     */
    public boolean forget(ResourceLocation item) {
        boolean had = stock.remove(item) != null;
        had |= prices.remove(item) != null;
        had |= parked.remove(item) != null;
        had |= history.remove(item) != null;
        had |= itemTotals.remove(item) != null;
        if (had) {
            setDirty();
        }
        return had;
    }

    /** Replaces all stock with {@code restored}, e.g. from a backup. Amounts must not be negative. */
    public void replaceStock(Map<ResourceLocation, Long> restored) {
        restored.forEach((id, amount) -> {
            if (amount < 0) {
                throw new IllegalArgumentException("Stock cannot be negative: " + id + " = " + amount);
            }
        });
        stock.clear();
        stock.putAll(restored);
        setDirty();
    }

    /** Replaces every pricing state with these price factors, e.g. from an older backup. Factors of exactly 1.0 aren't stored. */
    public void replaceFactors(Map<ResourceLocation, Factor> restored) {
        prices.clear();
        parked.clear();
        restored.forEach((id, factor) -> {
            if (factor.value() != 1.0) {
                prices.put(id, new StoredPrice(PRICE_FACTOR, ProviderState.of("s", factor.value()), factor.lastTick()));
            }
        });
        setDirty();
    }

    /** Puts every item's price back to rest. Returns how many had moved. */
    public int resetAllFactors() {
        java.util.Set<ResourceLocation> moved = new java.util.HashSet<>(prices.keySet());
        moved.addAll(parked.keySet());
        int count = moved.size();
        if (count > 0) {
            prices.clear();
            parked.clear();
            setDirty();
        }
        return count;
    }

    /** Adds a history point without prices; see {@link #recordHistory(ResourceLocation, double, double, double, long, int)}. */
    public void recordHistory(ResourceLocation item, double factor, long now, int intervalTicks) {
        recordHistory(item, factor, Double.NaN, Double.NaN, now, intervalTicks);
    }

    /**
     * Adds a history point: the price index and the next unit's payout and charge. At most one point is kept per
     * recovery interval: a newer point in the same interval replaces the last one, and an unchanged point adds
     * nothing. An item keeps no history until its index first leaves 1.0.
     */
    public void recordHistory(ResourceLocation item, double factor, double pays, double charges, long now, int intervalTicks) {
        History old = history.get(item);
        float value = (float) factor;
        if (old == null) {
            if (factor == 1.0) {
                return;
            }
            history.put(item, new History(new long[] {now}, new float[] {value}, new double[] {pays}, new double[] {charges}));
            setDirty();
            return;
        }
        int last = old.size() - 1;
        if (old.factors()[last] == value && Double.compare(old.pays()[last], pays) == 0
                && Double.compare(old.charges()[last], charges) == 0) {
            return;
        }
        History next;
        if (Math.floorDiv(old.ticks()[last], intervalTicks) == Math.floorDiv(now, intervalTicks)) {
            next = old.copy();
        } else {
            int keep = Math.min(old.size(), HISTORY_CAP - 1);
            next = new History(new long[keep + 1], new float[keep + 1], new double[keep + 1], new double[keep + 1]);
            System.arraycopy(old.ticks(), old.size() - keep, next.ticks(), 0, keep);
            System.arraycopy(old.factors(), old.size() - keep, next.factors(), 0, keep);
            System.arraycopy(old.pays(), old.size() - keep, next.pays(), 0, keep);
            System.arraycopy(old.charges(), old.size() - keep, next.charges(), 0, keep);
            last = keep;
        }
        next.ticks()[last] = now;
        next.factors()[last] = value;
        next.pays()[last] = pays;
        next.charges()[last] = charges;
        history.put(item, next);
        setDirty();
    }

    /** A copy of an item's history, or an empty one. */
    public History history(ResourceLocation item) {
        History stored = history.get(item);
        return stored == null ? new History(new long[0], new float[0]) : stored.copy();
    }

    /** Every item's history. A changed history is always a new {@link History} object, so identity shows change. */
    public Map<ResourceLocation, History> historyView() {
        return Collections.unmodifiableMap(history);
    }

    /** Counts a completed trade. Called after the trade can no longer fail; it can't fail itself. */
    public void recordTrade(ResourceLocation item, boolean buy, int qty, long total) {
        totals = totals.plus(buy, qty, total);
        itemTotals.put(item, itemTotals.getOrDefault(item, Totals.ZERO).plus(buy, qty, total));
        setDirty();
    }

    public Totals totals() {
        return totals;
    }

    public Totals totals(ResourceLocation item) {
        return itemTotals.getOrDefault(item, Totals.ZERO);
    }

    public Map<ResourceLocation, Totals> itemTotalsView() {
        return Collections.unmodifiableMap(itemTotals);
    }

    /** The {@code price_factor} states as factors. */
    public Map<ResourceLocation, Factor> factorsView() {
        Map<ResourceLocation, Factor> view = new HashMap<>();
        prices.forEach((id, price) -> {
            if (price.provider().equals(PRICE_FACTOR)) {
                view.put(id, new Factor(price.state().get("s", 1.0), price.tick()));
            }
        });
        return Collections.unmodifiableMap(view);
    }

    /**
     * Gives each finite entry its start_stock, but only if the item has never been in the market before. Unlimited
     * entries are skipped so their stored value, if any, is still there when the catalog makes them finite again.
     */
    public void seed(Iterable<CatalogEntry> entries) {
        for (CatalogEntry entry : entries) {
            if (!entry.unlimitedStock() && !stock.containsKey(entry.itemId())) {
                setStock(entry.itemId(), entry.startStock());
            }
        }
    }

    private static StoredPrice readPrice(CompoundTag entry) {
        ResourceLocation provider = ResourceLocation.tryParse(entry.getString("p"));
        if (provider == null) {
            return null;
        }
        CompoundTag valueTag = entry.getCompound("v");
        Map<String, Double> values = new HashMap<>();
        for (String name : valueTag.getAllKeys()) {
            double value = valueTag.getDouble(name);
            if (Double.isFinite(value)) {
                values.put(name, value);
            }
        }
        return new StoredPrice(provider, new ProviderState(values), entry.getLong("t"));
    }

    private static CompoundTag writePrice(StoredPrice price) {
        CompoundTag entry = new CompoundTag();
        entry.putString("p", price.provider().toString());
        entry.putLong("t", price.tick());
        CompoundTag valueTag = new CompoundTag();
        price.state().values().forEach(valueTag::putDouble);
        entry.put("v", valueTag);
        return entry;
    }

    /** Reads saved data. Public so tests can check that a save reads back unchanged. */
    public static MarketStockData fromTag(CompoundTag tag, HolderLookup.Provider registries) {
        MarketStockData data = new MarketStockData();
        CompoundTag stockTag = tag.getCompound("stock");
        for (String key : stockTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            if (id != null && stockTag.contains(key, Tag.TAG_LONG)) {
                data.stock.put(id, Math.max(0, stockTag.getLong(key)));
            }
        }
        // Formats 2 to 4: price factors, now price_factor states. Absent in version 1 saves: every factor starts at 1.0.
        CompoundTag factorTag = tag.getCompound("factors");
        for (String key : factorTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            CompoundTag entry = factorTag.getCompound(key);
            double value = entry.getDouble("s");
            if (id != null && value > 0 && Double.isFinite(value)) {
                data.prices.put(id, new StoredPrice(PRICE_FACTOR, ProviderState.of("s", value), entry.getLong("t")));
            }
        }
        // Format 5: each item's provider state.
        CompoundTag priceTag = tag.getCompound("prices");
        for (String key : priceTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            StoredPrice price = readPrice(priceTag.getCompound(key));
            if (id != null && price != null) {
                data.prices.put(id, price);
            }
        }
        // States kept from providers an item was switched away from; absent before they were kept.
        CompoundTag parkedTag = tag.getCompound("parked");
        for (String key : parkedTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            CompoundTag itemTag = parkedTag.getCompound(key);
            for (String providerKey : itemTag.getAllKeys()) {
                StoredPrice price = readPrice(itemTag.getCompound(providerKey));
                if (id != null && price != null) {
                    data.parked.computeIfAbsent(id, k -> new HashMap<>()).put(price.provider(), price);
                }
            }
        }
        // Absent from saves made before price history was added.
        CompoundTag historyTag = tag.getCompound("history");
        for (String key : historyTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            CompoundTag entry = historyTag.getCompound(key);
            long[] ticks = entry.getLongArray("t");
            int[] bits = entry.getIntArray("s");
            // Absent before format 6: those points have no prices.
            long[] pays = entry.getLongArray("p");
            long[] charges = entry.getLongArray("c");
            boolean priced = pays.length == ticks.length && charges.length == ticks.length;
            if (id != null && ticks.length == bits.length && ticks.length > 0) {
                int keep = Math.min(ticks.length, HISTORY_CAP);
                int from = ticks.length - keep;
                float[] values = new float[keep];
                double[] payValues = History.nans(keep);
                double[] chargeValues = History.nans(keep);
                for (int i = 0; i < keep; i++) {
                    values[i] = Float.intBitsToFloat(bits[from + i]);
                    if (priced) {
                        payValues[i] = Double.longBitsToDouble(pays[from + i]);
                        chargeValues[i] = Double.longBitsToDouble(charges[from + i]);
                    }
                }
                data.history.put(id, new History(Arrays.copyOfRange(ticks, from, ticks.length), values, payValues, chargeValues));
            }
        }
        // Absent before format 4: counting starts from zero.
        CompoundTag totalsTag = tag.getCompound("totals");
        data.totals = Totals.fromArray(totalsTag.getLongArray("all"));
        CompoundTag itemTotalsTag = totalsTag.getCompound("items");
        for (String key : itemTotalsTag.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            Totals itemTotal = Totals.fromArray(itemTotalsTag.getLongArray(key));
            if (id != null && !itemTotal.equals(Totals.ZERO)) {
                data.itemTotals.put(id, itemTotal);
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag stockTag = new CompoundTag();
        stock.forEach((id, amount) -> stockTag.putLong(id.toString(), amount));
        CompoundTag priceTag = new CompoundTag();
        prices.forEach((id, price) -> priceTag.put(id.toString(), writePrice(price)));
        CompoundTag parkedTag = new CompoundTag();
        parked.forEach((id, kept) -> {
            CompoundTag itemTag = new CompoundTag();
            kept.forEach((provider, price) -> itemTag.put(provider.toString(), writePrice(price)));
            parkedTag.put(id.toString(), itemTag);
        });
        tag.put("parked", parkedTag);
        tag.putInt("version", FORMAT_VERSION);
        tag.put("stock", stockTag);
        tag.put("prices", priceTag);
        CompoundTag historyTag = new CompoundTag();
        history.forEach((id, points) -> {
            CompoundTag entry = new CompoundTag();
            entry.putLongArray("t", points.ticks());
            int[] bits = new int[points.size()];
            for (int i = 0; i < bits.length; i++) {
                bits[i] = Float.floatToIntBits(points.factors()[i]);
            }
            entry.putIntArray("s", bits);
            long[] pays = new long[points.size()];
            long[] charges = new long[points.size()];
            for (int i = 0; i < pays.length; i++) {
                pays[i] = Double.doubleToLongBits(points.pays()[i]);
                charges[i] = Double.doubleToLongBits(points.charges()[i]);
            }
            entry.putLongArray("p", pays);
            entry.putLongArray("c", charges);
            historyTag.put(id.toString(), entry);
        });
        tag.put("history", historyTag);
        CompoundTag totalsTag = new CompoundTag();
        totalsTag.putLongArray("all", totals.toArray());
        CompoundTag itemTotalsTag = new CompoundTag();
        itemTotals.forEach((id, itemTotal) -> itemTotalsTag.putLongArray(id.toString(), itemTotal.toArray()));
        totalsTag.put("items", itemTotalsTag);
        tag.put("totals", totalsTag);
        return tag;
    }
}
