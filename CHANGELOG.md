# Changelog

What changed in each release of the market add-on, for players and server admins. Mod and add-on authors: the API's changes are in the [add-on guide's changelog](docs/api.md#changelog). The changes to Variable Economy as a whole, core and the other add-ons, are in [core's changelog](https://github.com/The-Azotus/variable-economy-core/blob/main/CHANGELOG.md).

## 0.7.0 (2026-12-01)

Requires core 0.6.3 or a later 0.6.x. A new screen, stock policies, a choice of pricing for each item (formulas included), and admin tools for all of it. With the default settings, prices and stock behave exactly as in 0.6.2.

### Upgrading from 0.6.2

- **The server and every client need 0.7.0**: the network protocol changed.
- **With the contracts add-on, update it too**: contracts 0.6.2 only accepts the market up to 0.6.x.
- **Worlds and backups from 0.6.2 load with nothing lost.** Stock, prices (each item's price factor becomes the default `price_factor` pricing's state, so prices are the same), item edits, tag rules, money counts, price history and players' trade history all carry over. An `unlimited_stock` setting, in a catalog file, an item edit, a tag rule or a spreadsheet, still works and means `stock_policy: unlimited`. A 0.6.2 backup restores.
- **The server config gains new sections** (`[defaults]`, `[stock]`, `[transactions]`, `[browse]`) and `pricing.provider`; the file keeps its values and comments, and every new option's default is what 0.6.2 did.
- **What starts counting at the upgrade:** recent trading (the screen's Recent list, `/market admin stock`'s last four hours, and pricing that reads recent demand), and the prices on price charts (older points show how a price stood against normal, without the prices).
- **Selling from the screen is only through the Shipping Bin** (it replaces the Selling box). `/market sell` is unchanged.

### Stock

- **Stock policies.** Each item's `stock_policy` is `finite` (the market holds a stock, as before), `player_supplied` (only what players sell is in stock; it never restocks) or `unlimited` (as `unlimited_stock: true` was).
- **Stock limits.** `max_stock` caps what the market holds; a sale above it is refused (`overflow: refuse`, the default) or paid in full with the excess destroyed (`overflow: destroy`). `min_stock` keeps part of a finite stock back from buyers. A finite item with `restock` and `target_stock` refills a little at each recovery step.
- **Server-wide defaults.** The server config has new `[defaults]`, `[stock]` and `[transactions]` sections: the markup, sell fee, can-sell/can-buy, dynamic pricing, a default class, every stock setting, `partial_purchases` (buy what's in stock instead of being refused) and `bulk_selling` (turns selling from the screen off).

### Pricing

- **Pricing providers.** How an item is priced is now its `pricing` setting, chosen per item, class, file, tag rule or in the server config (`pricing.provider`): `price_factor` (the supply and demand the market always had, still the default, prices unchanged), `fixed`, `stock_based` (dear when the market holds little, cheap when it holds a lot) and `supply_demand` (recent net buying raises the price, net selling lowers it, fading over time). `min_price` and `max_price` hold an item's unit price within limits.
- **Formulas.** The `expression` pricing provider prices an item from your own formula: `formula` (a price before the fees), or `buy_formula` and `sell_formula` (what players pay and get). Formulas can read the base price, a supply-and-demand factor, the stock and its limits, recent buying and selling, the last traded prices and more, with the usual arithmetic, comparisons, conditions and functions such as `min`, `clamp`, `sqrt` and `log`. A formula with a mistake is refused when the catalog loads, saying what and where.
- **Pricing from other mods.** Mods can add their own pricing providers. An item naming one that isn't installed is priced with the server's default provider until it is, with a warning, and keeps its saved state.
- **Prices come from the server.** The screen and tooltips ask the server for an order's total instead of working it out themselves; a button shows its total a moment after you change the quantity.
- A price that can't be worked out refuses the trade ("The market can't price that item right now") and changes nothing; the server log says why.
- Switching an item to another pricing provider and back picks up the first one's state where it was.
- The market keeps recent trading per item, by the minute for four hours, for formulas and providers that price by recent demand.
- `/market price <item>` names the item's pricing and how its price stands against normal.

### The screen

- **Four tabs.**
  - **Browse**: **Recent** lists what was bought from and sold to the market in the last four hours, newest first, so a rare or expensive item someone sold shows up without searching for it (counts only, never who traded). **All items** and **categories** list the catalog. A picked item shows both prices, its stock (`stock / max` for items with a maximum), what you hold, its recent trading, and a chart of its buy and sell prices.
  - **Buy**: every item the market sells, with a quantity, **Max**, the server's total, and a clear note when the stock is short. Each purchase asks to confirm; `confirm_purchases` in the client config turns that off.
  - **Shipping Bin**: the estimated payout and, after the sale, what it paid, shown apart. **Selling is all or nothing**: every line must still pay at least its estimate, or nothing is sold. Lines the market won't take stay in the bin with the reason and don't stop the rest. Lines are capped at what the market still has room for. Browse's **Sell…** puts an item in it.
  - **History**: All, Bought and Sold, with the unit price, the total and the date and time of each trade.
- **Categories.** The server config's new `[browse]` section lists the screen's categories: item tags (the market ships tags for the eight defaults, built from the common `c:` tags, plus Miscellaneous), with a creative-tab fallback for modded items in none of them. Categories only group items on screen.
- **Price charts show prices.** Each point keeps the buy and sell price at that time, for every pricing provider.
- **Fixed:** **Max** said "All the market has room for" when what limited it was the room in your inventory.

### Administration

- **Item classes in game.** `/market admin class create|set|unset|rename|delete|info` make and change classes without files. An edit changes only the fields it sets; a renamed class is still found by its old name; deleting a class in use asks for `confirm`, and its items then have no class. Class edits are in backups.
- **The server config in game.** `/market admin config` lists every option; `config <key>` explains one; `config set <key> <value>` and `config reset <key>` (level 4) change it, checked first, saved to the file and applied at once.
- **Stock commands.** `/market admin stock <item>` shows an item's stock in full; `addstock` and `takestock` change it by an amount; `restock` runs one restocking step now; `stocks <empty|low|full>` lists the items in that state. Admin stock changes (these, `setstock` and `clearstock`) add a point to the price chart.
- **`/market admin pricing <item> [quantity]`** shows how an item is priced, step by step: its provider and where it was chosen, its state and inputs, the provider's answer, each limit applied, and the totals for a quantity. `/market admin pricing test <item> <formula>` tries a formula against an item without changing anything, and `/market admin pricing providers` lists the providers installed.
- **`/market admin reload` says what changed**: items newly listed or no longer listed, and items whose base price, pricing provider or stock policy changed. After `/reload` the same goes to the server log.
- **`/market admin export config`** writes the world's in-game catalog changes (classes made or changed in game, item edits, tag rules) as files laid out like the config folder, to use in other worlds or ship in a modpack.
- `/market admin info` names each stock and pricing field and where it comes from, and describes the stock. `/market admin diagnose` also warns about stock fields an item's policy ignores, items priced by a provider that isn't installed, pricing that pays more than it charges, and formula or other mods' pricing that could profit from a round trip or that fails; and notes items whose pricing gives no lowest price (add-ons such as contracts then value them at 0 unless they have a `min_price`).
- The spreadsheet has the new fields as columns (an `unlimited_stock` column still imports).
- Catalog values that are out of range now say which field and which range, such as `markup must be a number from 0 to 1000, got 2000`.

### Docs

- A [configuration reference](docs/configuration.md): every catalog field, stock policy, pricing provider's settings, the formula language, every server option and the spreadsheet's columns, in one place.
- [Example configurations](docs/examples/README.md): catalog files for each stock policy and pricing provider, formulas, an item class, and two server configs, all checked by the market's tests.

## 0.6.2 (2026-11-23)

**Install with core 0.6.3 or a later 0.6.x.** The market's network protocol changed: the server and every client need this version.

- **The Selling box.** The market screen shows your inventory and a Selling box along the bottom. Click items to put them in the box (right-click for one, Shift-click for every copy), see what they're worth, and sell them all with one click. The items stay in your inventory until you sell, so closing the screen never loses anything. On a small window the box is a third view of the list, after Items and My trades.
- **No more "price changed" when the price moves your way.** A trade from the screen goes through if it pays at least, or costs at most, what the button showed. Only a price that moved against you asks you to confirm again.
- **The list's scrollbar can be dragged**: click it to jump there, or hold and drag.
- **Held** lists only items you hold that the market buys, as its tooltip said.
- **`/market sell` and `/market buy`** answer in plain sentences, the same ones the screen uses, and name the shared account the money went to or came from.
- **`/market stock`** without an item lists only the items in stock, by name, instead of every listed item. `/market admin info <item>` shows an item's stock.
- **Server config changes apply at once.** Saving `variable_economy_market-server.toml` while the server runs updates prices, open screens and tooltips, and re-runs the round-trip check.
- **Fixed:** a trade that reached the server after the player died, with the market screen still open, could charge them for items that were then lost. A dead player can no longer trade.
- **The example catalog** now starts its five items over, so with the built-in prices on, they really have default settings instead of their built-in classes, as the admin guide says.
- The admin guide describes the built-in prices as they ship: 55 mods, crafted items included, and which items trade only one way.

## 0.6.1 (2026-11-17)

- The market now lives in its own repository; nothing changes in game.
- The mod's jar no longer contains its test code.

## 0.6.0 (2026-11-14)

The mod was called Dynamic-Economy until this release. It is now **Variable Economy**, and it is four mods instead of one: core, which is required, and three optional add-ons. The market is one of them, **Variable Economy: Market** (`variable_economy_market`). Install it, alone or with the other add-ons, on top of core. [Core's changelog](https://github.com/The-Azotus/variable-economy-core/blob/main/CHANGELOG.md) describes the whole release.

**Before you update:** worlds from Dynamic-Economy can't be carried over. The mod's id changed, so its market, bank balances, coins and terminals don't load in a 0.6.0 world. Start a new world. Create: Numismatics is no longer supported: every world uses core's own coins and bank, counted in bits.

- Install the same mods on the server and on every client, all of the same version. A client missing an add-on the server has (or the other way round) can't join.
- Each mod has its own block and screen in place of the one tabbed Market Terminal. The market's is the **Market Terminal**, opening the market's screen alone; coins go in and out at core's **Bank** block, which also shows the leaderboard.
- The market has its own config file, `config/variable_economy_market-server.toml`, with its own `access_mode`, and its own commands under `/market`.
- The `contract_*` catalog fields are gone. Contracts come from the contracts add-on's **contract definitions** instead.
