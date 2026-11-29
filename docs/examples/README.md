# Example configurations

Ready-made files to copy and change. Each one loads without a warning: the market's tests load every file here on every build. Every field is explained in the [configuration reference](../configuration.md), and how to use catalog files in the [admin guide](../admin-guide.md#catalog-files).

The `catalog` folder is laid out like the [config folder](../admin-guide.md#the-config-folder-prices-for-every-world): copy the files you want into `config/variable_economy/catalog/` (keeping the `market` and `market_classes` folders), then run `/market admin reload`. The same files also work in a datapack, under `data/<namespace>/market/` and `data/<namespace>/market_classes/`.

## Catalog files (`catalog/market/`)

| File | Shows |
| --- | --- |
| [`stock_policies.json`](catalog/market/stock_policies.json) | The three [stock policies](../configuration.md#stock-policies). Diamonds are `finite`: the market starts with 32, keeps 4 back from buyers, holds at most 256, and restocks 2 a minute up to 32. Iron is `player_supplied`: only what players sell, up to 2,000, and sales past that are paid for and the extra destroyed. Cobblestone is `unlimited`. |
| [`pricing_providers.json`](catalog/market/pricing_providers.json) | Four [pricing providers](../configuration.md#pricing-providers). Emeralds at a `fixed` price; gold by supply and demand (`price_factor`) with gentler impacts than its class; redstone priced by its stock (`stock_based`), normal at 512 in stock and held between 1 and 16 bits; wheat by recent demand (`supply_demand`). |
| [`formulas.json`](catalog/market/formulas.json) | Two [formulas](../admin-guide.md#formulas). Lapis follows supply and demand and gets dearer as its stock falls below its target (up to double, down to half), never below 6 bits. Carrots: buying costs 1.5 times base plus more as players buy more than they sell in the last 30 minutes; selling always pays 0.9 times base. |

## Item classes (`catalog/market_classes/`)

| File | Shows |
| --- | --- |
| [`scarce_goods.json`](catalog/market_classes/scarce_goods.json) | A class for goods the market keeps little of: 8 to start, at most 64, restocking 1 a minute up to 16, priced by stock, with a 5% sell fee. Entries use it as `"class": "variable_economy:scarce_goods"` (or just `"scarce_goods"`) once it's in the config folder. |

## Server configs (`server/`)

Excerpts of `config/variable_economy_market-server.toml`: copy the values you want into your own file (or set them with `/market admin config set`). Options they don't mention keep their defaults.

| File | Shows |
| --- | --- |
| [`scarce.toml`](server/scarce.toml) | A market that holds only what players sell it (up to 10,000 of each item), keeps a 5% fee on sales, moves prices by the stock, and sells what it has when a purchase asks for more. |
| [`relaxed.toml`](server/relaxed.toml) | A market where everything is always for sale, prices barely move, and the markup is low. |
