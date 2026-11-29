# Configuration reference

Every setting of the market add-on, for looking things up. The [admin guide](admin-guide.md) explains how to use them: pricing a pack, item classes, editing prices in game, stock, and the commands. Ready-made files to start from are in [examples](examples/README.md).

An item's settings come from six layers, weakest to strongest: the server config, the item's class, the catalog file's `defaults`, the item's catalog entry, tag rules and item edits. Each layer changes only the fields it sets (see [Where an item's settings come from](admin-guide.md#how-the-market-works)); `/market admin info <item>` shows which layer each value came from.

## Catalog fields

Prices are whole numbers of **bits**, the unit of core's bank and coins. These fields are used in catalog files, spreadsheet columns and `/market admin set`.

| Field | Default | What it does |
| --- | --- | --- |
| `item` | *required* | The exact item ID, such as `minecraft:iron_ingot`. Enchanted, damaged or renamed copies are never accepted (apart from data listed in the `ignored_components` setting of core's server config, `config/variable_economy-server.toml`). |
| `class` | server config `default_class` (none) | An [item class](admin-guide.md#item-classes) that fills in the fields nothing else sets, such as `rare_resource`. |
| `replace` | `false` | Catalog files only: `true` starts the entry over instead of changing only the fields it sets on an entry from a lower file. See [Catalog files](admin-guide.md#catalog-files). |
| `base_price` | *required*, unless a lower file already lists the item ([Changing a built-in price](admin-guide.md#changing-a-built-in-price)) | What the market pays for one unit at normal supply, in bits. At least 1; 0 or below means "not priced yet". |
| `markup` | server config (`0.5`) | Added on top when the market sells. `0.5` means buyers pay 150% of base. 0 to 1000. |
| `sell_fee` | server config (`0.0`) | Fraction kept back from what the market pays, such as `0.1` for 10%. Nobody receives it; it's a money sink. 0 to 0.99. |
| `can_sell` | server config (`true`) | Whether players may sell this item to the market. |
| `can_buy` | server config (`true`) | Whether players may buy this item from the market. |
| `stock_policy` | server config (`finite`) | `finite`, `player_supplied` or `unlimited`; see [Stock policies](#stock-policies). `unlimited_stock: true` is the older name for `unlimited`. |
| `start_stock` | server config (`0`) | Stock given only the first time the item appears. Later changes don't affect existing stock; use `/market admin setstock`. |
| `min_stock` | server config (`0`) | Finite only: kept back from buyers. |
| `max_stock` | server config (`-1`, no limit) | The most the market holds. |
| `overflow` | server config (`refuse`) | What a sale above `max_stock` does: `refuse` or `destroy`. |
| `target_stock` | none | Finite only: restocking stops here. |
| `restock` | `0` | Finite only: units added at each recovery step, up to `target_stock`. |
| `pricing` | server config (`price_factor`) | The [pricing provider](#pricing-providers) and its settings, such as `{ "provider": "stock_based", "elasticity": 0.8 }`, or just `"stock_based"`. Replaced whole by a stronger layer. |
| `min_price`, `max_price` | none | The least and most one unit may pay or cost, in bits. |
| `dynamic` | server config (`true`) | Whether supply and demand move this item's price. `false` keeps it fixed at base (the `fixed` provider). |
| `min_buy_markup` | same as `markup` | Unlimited items only: the lowest markup the buy price can fall to as players sell the item. If you set it, it must be above 0 and no higher than `markup`. |
| `sell_impact` | server config | How much each unit sold lowers the price. See [Supply and demand](admin-guide.md#supply-and-demand). |
| `buy_impact` | server config | How much each unit bought raises the price. |
| `recovery` | server config | How quickly the price returns to base. |
| `floor` | server config | The lowest the price factor can fall, 0.001 to 1. |
| `ceiling` | server config | The highest the price factor can rise, 1 to 1000. |

There are no `contract_*` fields. Contracts are defined by the [contracts add-on](https://github.com/The-Azotus/variable-economy-contracts)'s own contract definitions, which can ask for items by market class and pay a multiple of an item's `base_price`.

## Stock policies

| Policy | Players buy | Players sell | Restocks |
| --- | --- | --- | --- |
| `finite` (the default) | from the stock, down to `min_stock` | into the stock, up to `max_stock` | with `restock` and `target_stock` |
| `player_supplied` | from the stock, all of it | into the stock, up to `max_stock` | never |
| `unlimited` | always; the stock isn't used | the items leave the game | — |

- **`start_stock`** is given the first time an item is listed (finite and player-supplied). Later changes don't touch an existing stock; use `/market admin setstock`.
- **`max_stock`** (−1, the default, for no limit) caps the stock. `overflow` says what a sale above it does: `refuse` (the default) refuses the sale, so nothing changes and the screen greys out Sell; `destroy` pays for every unit and the stock stops at the maximum. A stock an admin set above the maximum is never lowered by a sale.
- **`min_stock`** (finite only) is kept back: players can buy only what's above it, and the screen shows only that.
- **`restock`** and **`target_stock`** (finite only): at each recovery step (`interval_ticks`, one minute by default) the stock grows by `restock` units until it reaches `target_stock`. It only ever goes up, and creates items, never money. `target_stock` can't be above `max_stock`.
- `min_stock`, `target_stock` and `start_stock` must be no more than `max_stock` when there is one; these are checked only where the policy uses them, so switching policy never makes an item fail. A field the policy ignores (`min_stock` on a player-supplied item, say) is listed by `/market admin diagnose`.
- Pricing works the same under every policy. Only `unlimited` changes it: buying never moves an unlimited item's price, and `min_buy_markup` applies.
- `unlimited_stock: true` is the older way to write `stock_policy: unlimited` (and `false`, `finite`). It still works everywhere; where one layer sets both, `stock_policy` wins with a warning.

## Pricing providers

An item's `pricing` names its provider and that provider's settings, as an object (`{ "provider": "stock_based", "elasticity": 0.8 }`) or just a name (`"supply_demand"`). How providers work is in the admin guide's [Pricing providers](admin-guide.md#pricing-providers).

| Provider | Prices | Settings in `pricing` |
| --- | --- | --- |
| `price_factor` (the default) | [Supply and demand](admin-guide.md#supply-and-demand): a factor that each sale lowers and each purchase raises, recovering toward normal over time. | none: it reads the fields `sell_impact`, `buy_impact`, `recovery`, `floor`, `ceiling` and `min_buy_markup` |
| `fixed` | Always the base price, less `sell_fee` or plus `markup`. Every item with `dynamic: false` is priced this way, whatever its `pricing`. | none |
| `stock_based` | From the market's stock: `base × (reference_stock ÷ stock)^elasticity`, held between `floor` and `ceiling`. An item is dear when the market holds little and cheap when it holds a lot; unlimited stock is priced at base. | `elasticity` (0–5, default 0.5); `reference_stock`, the stock at which the price is normal (default `target_stock`, else half of `max_stock`, else 64) |
| `supply_demand` | From recent demand: units bought minus units sold, fading toward 0 by `recovery` at each step. `depth` more units bought than sold doubles the price; as many more sold halves it; held between `floor` and `ceiling`. | `depth` (default 256) |
| `expression` | From your own [formulas](admin-guide.md#formulas). | `formula`, or `buy_formula` and `sell_formula`; `window` (minutes, 1–240, default 60) |

Other mods' providers have their mod's namespace, such as `examplemod:recent_demand`; `/market admin pricing providers` lists those installed, with their settings.

## Formula language

The `expression` provider's `formula`, `buy_formula` and `sell_formula`. Examples and how a formula's price is used are in the admin guide's [Formulas](admin-guide.md#formulas).

- **Operators:** `+ - * /`, `^` (power: binds tightest and to the right, so `-2^2` is −4), parentheses, `< <= > >= == !=`, `&&`, `||`, `!` (true is 1, false 0), and `condition ? a : b`.
- **Functions:** `min(a, b, …)`, `max(a, b, …)`, `clamp(x, low, high)`, `abs`, `sqrt`, `log` (natural), `log10`, `exp`, `pow(a, b)`, `floor`, `ceil`, `round`, `if(condition, a, b)`, and `bought(minutes)`, `sold(minutes)`: units players bought or sold in the last so many minutes (up to 240).
- **Variables:**

| Variable | Value |
| --- | --- |
| `base_price`, `markup`, `sell_fee`, `floor`, `ceiling` | the item's fields |
| `min_price`, `max_price` | the item's fields, 0 when unset |
| `price_factor` | the formula's factor, 1.0 at rest |
| `stock` | the market's stock at this unit: before it for a sale, after it for a purchase. For unlimited items, `target_stock`, else `max_stock`, else 64 |
| `start_stock`, `min_stock` | the item's fields |
| `max_stock`, `target_stock` | the item's fields, 0 when unset |
| `stock_ratio` | `stock ÷ max_stock`, else `stock ÷ target_stock`, else 1 (and 1 for unlimited items) |
| `unlimited` | 1 if the item's stock is unlimited, else 0 |
| `recent_bought`, `recent_sold` | units players bought or sold in the item's `window` (minutes, default 60) |
| `net_volume` | `recent_bought − recent_sold` |
| `last_buy_price`, `last_sell_price` | a unit's average cost in the last purchase, or payout in the last sale; the base price if there hasn't been one |
| `ticks_since_trade` | game ticks since the item's formula state last changed; 0 while it has none stored (never traded, or recovered back to rest) |
| `is_buy` | 1 when pricing a purchase, 0 for a sale |

- **Checked when the catalog loads:** a formula that doesn't parse, or names an unknown variable or function, or calls a function with the wrong number of arguments, refuses the entry with what's wrong and the character it's at. At most 1,000 characters and 64 levels of nesting.

## Server config

`config/variable_economy_market-server.toml`. A key such as `pricing.floor` is `floor` in the file's `[pricing]` section. Catalog entries can override everything in `[pricing]` except `interval_ticks`, and every value in `[defaults]` and `[stock]`. Change an option by editing the file or with [`/market admin config set`](admin-guide.md#changing-the-server-config-in-game); either applies at once.

| Option | Default | Range | What it does |
| --- | --- | --- | --- |
| `access_mode` | `COMMAND_AND_BLOCK` | `COMMAND_AND_BLOCK`, `BLOCK_ONLY` | How players reach the market: by command and block, or by the Market Terminal only; see [Letting players in](admin-guide.md#letting-players-in). |
| `max_quantity_per_request` | 640 | 1 – 1,000,000 | Largest quantity one buy or sell can move. |
| `pricing.sell_impact` | 0.0005 | 0 – 0.5 | Each unit sold multiplies the factor by `1 − sell_impact`. At the default, selling 640 drops a price to about 73%. |
| `pricing.buy_impact` | 0.0005 | 0 – 0.5 | Each unit bought multiplies the factor by `1 + buy_impact`. Keep it close to `sell_impact`; see [Keeping it fair](admin-guide.md#supply-and-demand). |
| `pricing.recovery` | 0.05 | 0 – 1 | Fraction of the gap back to 1.0 closed at each step. |
| `pricing.interval_ticks` | 1200 | 1 – 1,728,000 | Game ticks between recovery steps. 20 ticks is 1 second. |
| `pricing.floor` | 0.2 | 0.001 – 1 | Lowest factor selling can reach. |
| `pricing.ceiling` | 5.0 | 1 – 1000 | Highest factor buying can reach. |
| `pricing.provider` | `price_factor` | a provider's name | The [pricing provider](#pricing-providers) of items that name none. An unknown name falls back to `price_factor`. Not `expression`: a formula is set per class or item, so every item without one would fail to price. |
| `defaults.markup`, `defaults.sell_fee` | 0.5, 0.0 | as the fields | The markup and sell fee of items nothing else sets them for. |
| `defaults.can_sell`, `defaults.can_buy`, `defaults.dynamic` | true | | The same for these fields. |
| `defaults.default_class` | `""` | a class name | The class of entries that name none. Empty for none. |
| `stock.policy` | `FINITE` | `FINITE`, `PLAYER_SUPPLIED`, `UNLIMITED` | The default [stock policy](#stock-policies). |
| `stock.start_stock`, `stock.min_stock` | 0 | 0 or more | Their defaults. |
| `stock.max_stock` | -1 | -1 or more | The default maximum stock; -1 for none. |
| `stock.overflow` | `REFUSE` | `REFUSE`, `DESTROY` | What a sale above the maximum does. |
| `transactions.partial_purchases` | false | | A purchase above the stock buys what there is instead of being refused. |
| `transactions.bulk_selling` | true | | Whether players may sell from the Shipping Bin: many items at once, all or nothing. Off, the bin's **Sell all** is greyed out and says why. |
| `browse.categories` | the nine below | category names or tag IDs | The categories the screen offers, in order; see [Categories](admin-guide.md#categories). |
| `browse.creative_tab_fallback` | vanilla's tabs | `category=creative_tab_id` | The category an item in no category tag gets from a creative tab it's on. |

Players' own `config/variable_economy_market-client.toml` has one option, `show_sell_price_in_tooltips` (default true).

## Spreadsheet format

`items.csv` columns, in export order:

| Column | Used on import? | Notes |
| --- | --- | --- |
| `item_id` | Yes, required | The item to list. |
| `mod_id`, `display_name`, `max_stack_size`, `in_catalog` | No | For your reference while pricing. |
| `base_price` | Yes, required | Whole number, 1 or more. Blank means "don't import this row". |
| `class` | Yes | An [item class](admin-guide.md#item-classes), such as `rare_resource`. Blank means none. |
| `markup`, `sell_fee`, `can_sell`, `can_buy`, `stock_policy`, `start_stock`, `min_stock`, `max_stock`, `overflow`, `target_stock`, `restock`, `pricing`, `min_price`, `max_price`, `dynamic`, `min_buy_markup` | Yes | Blank means "use the class's value, or else the default". An `unlimited_stock` column (`true`/`false`), from older exports, still imports. |
| `sell_impact`, `buy_impact`, `recovery`, `floor`, `ceiling` | Yes | Per-item overrides; blank means "use the class's value, or else the server config". |

The importer is forgiving about how the file was saved:

- **Columns:** any order; extra columns are ignored; header names aren't case-sensitive.
- **Delimiters:** commas or semicolons, detected from the header row.
- **Decimals:** a decimal comma works, so `0,5` reads as 0.5.
- **True/false columns:** `true`/`false`, `yes`/`no` or `1`/`0`.
- **Quoting and encoding:** quoted fields may contain commas or line breaks; UTF-8 (with or without a byte-order mark) and Excel's Windows encoding are both read.

**Rows are rejected,** with a reason and line number, when:

- the item ID isn't a real item,
- `base_price` isn't a whole number of 1 or more,
- a value is out of range or unreadable,
- `min_buy_markup` or a stock limit breaks its rule, or
- the same item appears twice.

The rest of the file still imports. The first 15 reasons appear in chat, and all of them in the server log.
