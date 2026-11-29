# Player guide

The market is an add-on for Variable Economy: a market run by the server. You can sell the market items for money and buy items from what everyone has sold. Everything is paid through your bank account, so you don't need coins in your inventory.

Your bank account, coins and the Bank block are part of Variable Economy's core. Money is counted in **bits**, and the market pays into and takes from the account you're using for trades (your **active account**). [Core's player guide](https://github.com/The-Azotus/variable-economy-core/blob/main/docs/player-guide.md) covers the bank, coins, accounts and `/pay`.

## The Market Terminal

The Market Terminal is where you buy from and sell to the server's market. Right-click one to open its screen, or type `/market` if your server allows it. If you see the message *"The market is only available at a Market Terminal on this server"*, find the block instead. If you walk more than about 8 blocks away from the terminal you opened, its screen closes.

The screen fills most of the window and has four tabs: **Browse**, **Buy**, **Shipping Bin** and **History**. The tab you were on is open again the next time you use the market, until you quit the game. The balance of the account you're using shows at the top right, in bits (shortened, such as **123k**, on a narrow window). The line along the bottom of the screen tells you how your last trade went.

On a wide window, an item you click shows its details beside the list. On a narrow one the details take the list's place; **Back** returns to the list.

**The search box** (in Browse, Buy and History) filters the list as you type part of an item's name. **`@create`** shows only one mod's items (by its name or ID, so `@farmer` finds Farmer's Delight). **`#ingots`** shows items with a matching tag; `#c:ingots` matches that tag's full ID. Combine words to narrow it down: `@create #plates`, or `iron ingot` (both words must match). A mod ID followed by `:`, such as `create:`, still works too.

### Browse

Browse is for finding items and seeing what they cost. On the left, choose what the list shows (on a smaller window, the **Category** button cycles through the same choices):

- **Recent**: the items bought from or sold to the market in the last four hours, the most recently traded first. Each row shows how many units players sold to the market (**Sold**) and bought from it (**Bought**) in that time, what one costs to buy now, and when it was last traded. So when someone sells something rare or expensive, you see it here without searching for it. Only the numbers are shown, never who traded. The list refreshes every 30 seconds.
- **All items**: the whole catalog.
- **A category**, such as *Ores and Minerals* or *Farming and Food*. An item can be in more than one. The server decides the categories; modded items are sorted in too.

In **All items** and the categories, the list shows:

| Column | What it shows |
| --- | --- |
| **Stock** | How many the market has for sale. **∞** means it never runs out. **0** in red means it's sold out. |
| **Buy** | What the market charges you for the next one. Cheap items show decimals, such as **0.99**. **–** means the market doesn't sell this item. |
| **Sell** | What the market pays you for the next one. **–** means the market doesn't buy this item. |
| **Have** | How many you could sell right now. |
| **▲ / ▼** | The price is above (▲) or below (▼) normal. Hover over the row for the exact percentage. |

- **Sort** cycles the order: **Name**, **Cheapest** (lowest buy price first), **Best pay** (highest sell price first), **Stock** (most first), **Traded** (most bought and sold in the last four hours first).
- **Filter** cycles what's shown: **All** (every item in stock), **Buyable** (in stock and for sale), **Sellable** (the market buys it), **Held** (you have some and the market buys it). Sold-out items the market buys still appear under **Sellable** and **Held**, so you can sell them.

The view, sort and filter you pick stay the same the next time you open the market, until you quit the game.

Click an item to see its details:

- its buy and sell price for the next one;
- its stock, what you can buy (as `12 / 64` when the market holds at most 64; an item whose market keeps some back shows only what's for sale);
- how many you hold;
- how many were bought and sold in the last four hours, and the average price of the last purchase and the last sale;
- a chart of its buy price (yellow) and sell price (green). Hover over the chart for the prices at that time.

Two buttons go with them:

- **Buy…** opens the Buy tab with this item picked.
- **Sell…** puts every copy you hold in the Shipping Bin and opens it. It's greyed out (hover to see why) when the market doesn't buy the item, you hold none, or the market's stock of it is full.

### Buy

Buy lists every item the market sells, with its stock, price and how many you have. Out-of-stock items show **0** in red. The search, **Sort** and **Category** narrow and order the list.

Click an item to buy it. The panel shows:

- the price of the next one;
- the stock;
- how many you hold, and the room in your inventory;
- the quantity: type it, or use **−** / **+** (hold Shift to change it by 16). **Max** sets the most you can buy in one order: it counts your balance, the stock, the room in your inventory and the order limit, and allows for the price rising as you buy. The note under the total says what limited it, such as *"All you can afford"*;
- the **total** for that quantity. Each one bought raises the price, so it's more than the price × the quantity. The total comes from the server, so it shows a moment after you change the quantity.

If you ask for more than the market has, the panel says so in red (*"Only 12 in stock"*) and **Buy** is greyed out. On servers that allow it, Buy buys what there is instead.

Click **Buy**, then **Buy** again in the box that asks you to confirm. You never pay more than the total shown: if the price rises just as you click, nothing is bought and the panel shows the new total; if it falls, you pay the lower price. (The confirm box can be turned off with `confirm_purchases` in `config/variable_economy_market-client.toml`.)

### The Shipping Bin

The Shipping Bin sells many items at once. Your inventory is beside the bin (below it on a narrow window).

- **Click** a stack in your inventory to put all of it in the bin. **Right-click** puts in one. **Shift-click** puts in every copy of that item you hold.
- In the bin, **click** a line to take a stack's worth out, **right-click** to take one out, or **Shift-click** to take the whole line out. **Return all** empties the bin.
- Coins, and enchanted, damaged or renamed copies, are dimmed and can't go in. Hover over one to see why.
- Each line holds up to the order limit (640 by default), and no more than the market still has room for.

Until you sell, the items stay in your inventory: the bin only marks them. Putting items in the bin doesn't change any price or stock, and closing the screen just empties the bin. Nothing is ever lost.

Each line shows what it's estimated to fetch. A line is priced as one sale of that many, so a large line pays a little less per item than a small one, as the price falls with each one sold. **Estimated payout** under the bin is the total.

Lines the market won't take stay in the bin, greyed out with the reason, and aren't counted: an item it doesn't buy (any more), or one whose stock is full.

Click **Sell all** and confirm. The sale is **all or nothing**:

- If every line still pays at least its estimate, everything sells at once. **Paid** under the estimate shows what you actually got. If a price rose just as you clicked, you get the higher price.
- If any line's price has dropped below its estimate, or something else stops it (you no longer hold the items, for example), **nothing** is sold. The line that stopped it is marked in red with the reason or its new total, and the estimate updates. Click **Sell all** again to sell at the new prices.

### History

History lists your own last 50 trades with the market, newest first: the item, whether you **Bought** or **Sold** it, how many, the average price of one, the total, and the date and time. **All**, **Bought** and **Sold** filter the list, and the search narrows it. Click a trade to open that item in Browse. Only you see your trades.

### Trading by command

Where the server allows commands, `/market sell <item> <amount>` and `/market buy <item> <amount>` trade without the screen, at whatever the price is when the command runs. `/market stock` lists the items the market has in stock (items with unlimited stock aren't listed, since they never run out), `/market stock <item>` shows one item's stock, and `/market price <item>` an item's prices.

## Selling from anywhere: tooltips

Hover over any item, in your inventory, a chest or a recipe viewer, to see what the market pays for it:

> Value: 32 bits (636 for 20)

The first number is what one is worth; the one in brackets is the whole stack. A single item just shows *"Value: 32 bits"*. Cheap items show decimals, such as *"Value: 0.99 bits"*. Selling a whole stack still pays the exact total, rounded once. The line shows even when the market is sold out of the item, since what it pays doesn't depend on its stock.

If an item has no such line, the market doesn't buy it. To turn the line off, set `show_sell_price_in_tooltips = false` in `config/variable_economy_market-client.toml`.

## How prices move

- **Selling lowers the price** and **buying raises it**, a little with every item. A big order slides the price as it goes, so 640 items sell for less than 640 × the price shown for one.
- Splitting an order into smaller ones never gets you a better total than one big order.
- **Prices recover.** Every minute or so, each price moves part of the way back toward normal.
- Buying something and selling it straight back always loses a little money, so there's no free profit.

## What the market accepts

- **Only plain items.** Enchanted, damaged or renamed copies don't count. If you hold 10 iron ingots and 5 of them are renamed, you can sell 5. Some mod data is let through by the server (relics' levels, for example); it's lost when you sell, and what you buy always comes fresh.
- **Only your main inventory** (hotbar and backpack rows). Armour, offhand and modded slots aren't checked.
- **Only orders that fit.** If you buy more than fits in your inventory, the purchase is refused. Nothing is ever dropped on the ground.
- **Only items you've unlocked.** On servers with ProgressiveStages, items locked for you don't appear in the market until you reach their stage. Prices are the same for everyone.
- **Never coins.** The market doesn't buy or sell coins; they go in and out of your account at a Bank.

## Messages

| Message | Meaning |
| --- | --- |
| *Bought N × item for X* / *Sold N × item for X* | Done. |
| *Price changed from X to Y. Click again to confirm* | Someone else traded, or prices recovered, just as you clicked, and the new price is worse for you. Nothing was bought or sold. The button now shows the new total. |
| *Sold N items for X* | The Shipping Bin sold. If some lines stayed in the bin (the market wouldn't take them), the message says how many: hover over them to see why. |
| *Nothing was sold: a price dropped* | A price in the Shipping Bin fell below its estimate as you clicked, so nothing was sold. The bin shows the new estimate; click **Sell all** again. |
| *You don't have that many (enchanted, damaged or renamed copies don't count)* | You hold fewer plain copies than you tried to sell. |
| *The market doesn't have that many in stock* | Try a smaller quantity. The server may keep part of an item's stock back. |
| *The market can't price that item right now* | Something is wrong with how the server prices it; nothing was bought or sold. Tell an admin. |
| *The market's stock of that item is full* | The market holds as many as it takes; sell fewer, or wait until players buy some. |
| *Your bank account can't cover that* | Not enough money for this order. |
| *Not enough room in your inventory* | Make space and try again. |
| *The market does not buy this item* / *The market does not sell this item* | That direction is switched off for this item. |
| *That item is not on the market* | It was taken off the market while you had the screen open. |
| *That order is too large* | Orders are capped (640 by default). Split it up. |
| *Enter a quantity of at least 1* | The quantity box is empty or 0. |
| *You can't use that bank account for this* | Your active account is a shared one you may only deposit into, so you can sell but not buy. Switch accounts at a Bank. |
| *That bank account doesn't exist* | The account was deleted just as you traded. Try again: you're back on your personal account. |
| *The bank is unavailable right now* | The server's bank can't be reached. Tell an admin. |
| *The market is only available at a Market Terminal on this server* | The server keeps the market to its block. |

## Crafting the Market Terminal

The Market Terminal is 8 Bits around a crafting table:

```
Bit  Bit            Bit
Bit  Crafting table Bit
Bit  Bit            Bit
```

Your server may use a different recipe; check a recipe viewer if this doesn't work. The terminal faces you when you place it. Break it by hand to pick it up again; it breaks faster with an axe.
