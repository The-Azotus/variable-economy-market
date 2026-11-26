package variableeconomy.market.io;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The spreadsheet layout shared by export and import. Catalog columns are named exactly like the catalog's JSON
 * fields, so a row converts straight into a catalog entry. The override columns at the end go beyond the brief's
 * list; without them an export → import round trip would drop per-item settings.
 */
final class CatalogColumns {
    static final String ITEM_ID = "item_id";
    static final String MOD_ID = "mod_id";
    static final String DISPLAY_NAME = "display_name";
    static final String MAX_STACK_SIZE = "max_stack_size";
    static final String IN_CATALOG = "in_catalog";
    static final String BASE_PRICE = "base_price";

    enum Kind { BOOLEAN, WHOLE_NUMBER, DECIMAL, TEXT, JSON }

    /**
     * Optional catalog fields, in column order. A blank cell means "not set": the item's class, or else the catalog
     * default, decides it.
     */
    static final Map<String, Kind> OPTIONAL_FIELDS = new LinkedHashMap<>();

    /** Columns the import also reads, under an older name: {@code unlimited_stock} for {@code stock_policy}. */
    static final Map<String, Kind> IMPORT_ALIASES = Map.of(variableeconomy.market.catalog.Fields.UNLIMITED_STOCK, Kind.BOOLEAN);

    static {
        for (variableeconomy.market.catalog.Fields.Field field : variableeconomy.market.catalog.Fields.ALL) {
            if (!field.name().equals(BASE_PRICE)) {
                OPTIONAL_FIELDS.put(field.name(), switch (field.kind()) {
                    case BOOLEAN -> Kind.BOOLEAN;
                    case WHOLE, LONG -> Kind.WHOLE_NUMBER;
                    case DECIMAL -> Kind.DECIMAL;
                    case CLASS, CHOICE -> Kind.TEXT;
                    case OBJECT -> Kind.JSON;
                });
            }
        }
    }

    static final List<String> HEADER;

    static {
        List<String> header = new java.util.ArrayList<>(List.of(ITEM_ID, MOD_ID, DISPLAY_NAME, MAX_STACK_SIZE, IN_CATALOG, BASE_PRICE));
        header.addAll(OPTIONAL_FIELDS.keySet());
        HEADER = List.copyOf(header);
    }

    private CatalogColumns() {
    }

    /** The shortest decimal that reads back as the same double: 0.5, not 0.50000000000000000. */
    static String decimal(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
