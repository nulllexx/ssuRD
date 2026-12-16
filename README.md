# ServerUtils

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)

[![CI Build](https://github.com/nulllexx/ssuRD/actions/workflows/ci.yml/badge.svg)](https://github.com/nulllexx/ssuRD/actions/workflows/ci.yml)

ServerUtils is our custom Spigot/Bukkit plugin (uses 1.21 API) created for the BakoSMP server. It provides a variety of useful commands, an authentication system / whitelist replacement, and economy features.

## Quick overview

- Authentication: Mandatory account sync using `/sync <username> <password>`. This replaces the vanilla whitelist system on the server, which is notoriously broken on our software.
- Economy Integration: Works with (and depends on) Vault to provide a status scoreboard and custom cash transferring.
- Warning System: Comprehensive warning management for both online and offline players to supplement existing moderation utilities.
- Scoreboard: A custom side-bar scoreboard displaying player balance and season information, inspired by greater servers.
- Teleportation: Quick commands for teleporting to the event hub and the main world.
- LifeSteal system, player count tracking & filtering of sensitive commands from being logged.
- The server shop (`/shop`): every vanilla and modded item, with a price derived from how hard it is to obtain (see below).

## Commands

- `/eventhub`: Teleports to the event hub.
- `/return`: Teleports to the main world.
- `/togglescoreboard`: Toggles the status scoreboard.
- `/sendmoney <player> <amount>`: Sends money to another player.
- `/sync <username> <password>`: Synchronizes the RainDrippy account.
- `/warn <player> <reason>`: Warns a player.
- `/getwarnings <player>`: Displays a player's warnings.
- `/removewarning <player> <number>`: Removes a specific warning.
- `/clearwarnings <player>`: Clears all warnings for a player.
- `/owarn`, `/oclearwarnings`, `/oremovewarning`: Admin commands for offline players.
- `/setcounter <true|false>`: Toggles player tracking.
- `/lsrev <true|false>`: Toggles LifeSteal auto-revive.
- `/shop [mod]` (aliases `/market`, `/modshop`, `/mshop`): Opens the shop, vanilla and modded items.
- `/sellall`, `/sellhand`, `/sellgui`: Sell the inventory (hotbar kept), the held stack, or whatever is dropped into a box.
- `/mprice <why|set|unset|recompute|publish|diff|report|exploits|probe|selftest>`: Auto-priced shop admin (see below).

## Permissions

- `serversideutils.*`: All permissions.
- `serversideutils.eventhub`: Default: true.
- `serversideutils.return`: Default: true.
- `serversideutils.togglescoreboard`: Default: true.
- `serversideutils.sendmoney`: Default: true.
- `serversideutils.sync`: Default: true.
- `serversideutils.warn`, `serversideutils.getwarnings`, `serversideutils.removewarning`, `serversideutils.clearwarnings`: Default: op.
- `serversideutils.setcounter`: Default: op.
- `serversideutils.lsrev`: Default: op.
- `serversideutils.modshop`: Default: true (`/shop`). `serversideutils.sell`: Default: true (sell commands).
- `serversideutils.mprice`: Default: op. `serversideutils.mprice.alerts` (op) receives exploit alerts in chat.

## Configuration & Data

- `plugins/ServerUtils/warnings.yml`: Stores player warnings.
- `plugins/ServerUtils/conf.json`: General configuration (tracking, lsrev, seed).
- `plugins/ServerSideUtils/economy.json`: Whether the economy is on (see [Economy switch](#economy-switch)). Written by the admin panel.
- `authedPlayers.json`: (Root directory) Encrypted player credentials.
- `plrCount.json`: (Root directory) Current online player count.
- `.env`: Requires `AES_KEY` for password encryption (we dont store in plaintext!).

## Auto-priced modded shop

Two parts, one repo:

| Part | Runs as | Job |
|---|---|---|
| [`pricecore/`](pricecore/) | NeoForge mod in `mods/` | Extracts items, tags, **all** recipe types (incl. modded machines), fluids and loot to `pricecore/graph.json.gz` after start-up and every `/reload` |
| `pricing/` + `shop/` packages | this plugin | Prices the graph, validates it, and runs the server's one shop (`/shop`, vanilla + modded), replacing EconomyShopGUI |

The plugin polls the graph and its config files every 30 s. When something changed it recomputes off the main thread. An unchanged pack, config and survey reuses `prices.json`. Without PriceCore it waits.

### How prices are derived

1. **Base values** for items with no recipe, first match wins: `overrides.yml` (final) > `seeds.yml` (~200 vanilla anchors, cobblestone = 1) > tag/material inheritance (`c:ingots/tin` -> `materials.yml`, e.g. `tin: {like: copper, factor: 2}`) > worldgen rarity of unseeded ores (from `/pricecore survey`) > mob drops (`k x max health`, split over the drops) > renewables. Anything else is **unpriced**: hidden from the shop, listed in the report, never guessed.
2. **Recipes**: every item costs its cheapest recipe, `[(inputs + energy) x (1 + labor) - byproducts] / output`, solved by relaxation. Vanilla recipes use the game's own view. Create (incl. sequenced assembly), Mekanism, Thermal, Immersive Engineering and Farmer's Delight shapes are read from the recipe JSON, with a generic reader for other mods. Recycling, uncrafting and transmutation types are not routes. Fluids are linked to their buckets, smelting burns 1/8 coal, and containers (milk bucket -> bucket) are credited back. `processing_policy: baseline-route` stops ore-doubling machines from cheapening metals.
3. **Adjustments**: tools/unstackables x1.15, rarity premium, 2 significant figures, floor 0.01. Then a buy/sell spread per category (raw, processed, food, tool, machine, decorative). Sell is always below buy.
4. **Validator**: sell < buy even at the market band's edges, and craft/uncraft arbitrage through **every** recipe, blacklisted ones included (prices kept from the old shop are checked like any other). Also yield > 1 loops (clamped to the floor), outlier routes, and >3x movers. **Critical findings block publishing** until fixed or `/mprice publish --force`.

### Economy switch

The whole economy is on or off together: `/shop` (and its aliases), `/sellall`, `/sellhand`, `/sellgui`, `/sendmoney`, and the balance line on the status scoreboard. It is switched from the admin panel's **Minecraft Server** view (the **Economy** line under the restart schedule, permission `economy.manage`), which writes `plugins/ServerSideUtils/economy.json`:

```json
{"enabled": true, "changed_by": "bako", "changed_at": "2026-12-03T12:00:00Z"}
```

The plugin re-reads it every 2 seconds, so a switch needs no restart; players are told in chat. Turning it off closes every open shop window and sell box (a sell box hands its items back), and a click in a window that was open at the switch buys nothing. Balances themselves are kept. `/mprice` keeps working either way, so prices can be prepared while the economy is off.

**Off unless the file says on.** No file, or a file that isn't `{"enabled": true|false, ...}`, means off, the side on which no money changes hands; the reason is logged and shown in the panel. This replaces the old built-in `DIGITAL_ECONOMY_ENABLED` constant, which was off, so a fresh deployment starts with the economy off until staff turn it on.

### The shop

ServerSideUtils is the server's shop. It replaced EconomyShopGUI, which isn't needed anymore (free ESG can't list modded items at all: it only knows vanilla materials):

- **`/shop`** (also `/market`, `/modshop`, `/mshop`; `/shop create` opens a mod directly) opens one GUI with every listed item, vanilla first (split by creative tab), then each mod. Each section is a paged chest: left-click buys 1, shift-left buys a stack, right-click sells 1, shift-right sells all. Money goes through Vault. The lore shows the live price.
- **`/sellall`** sells everything sellable in the main inventory (the hotbar and armor are kept), **`/sellhand`** the held stack, **`/sellgui`** whatever is dropped into a box (the rest is handed back on close).
- **The labels are ours**: if another plugin also registers `/shop`, `/market`, `/sellall` or `/sellgui` (Essentials, a leftover ESG), ServerSideUtils answers them first for players, after the auth freeze (frozen players still can't use them).
- **Selling only takes plain stacks.** Damaged, enchanted, renamed, charged or filled copies are never bought at the plain price; they stay in the inventory (or come back from `/sellgui`). `sell_guard.allow_meta` exempts items whose plain stacks always carry data.
- **Market** (`market.enabled`): net sales push the price down and purchases up, decaying with a 48 h half-life, within +-30%. The band is narrower for items with a tight spread, so sell always stays below buy.
- **Log + alerts**: every transaction goes to `transactions.db` (SQLite, or `transactions.jsonl` without a driver). Players selling over 10x an item's median hourly volume, and volume spikes, alert staff with `serversideutils.mprice.alerts`.

**Fixed prices (optional).** Every price is computed unless `pricing/legacy-prices.yml` exists: its items keep **exactly** the buy/sell prices listed there (`-1` = not sold / not bought), and items made from them are priced from them (`shop.import_manual_prices`). Format: `items: {minecraft:iron_ingot: {buy: 5.0, sell: 1.5}}`. Use `overrides.yml` instead to set an item's value and let buy/sell follow the usual spread.

**Exploits through mods are closed automatically.** Fixed prices may not account for the mods; e.g. Create's mill could turn 0.68 cobblestone into gravel the shop buys at 2.00. After pricing, every recipe is checked: where buying (or making) the inputs costs less than selling the outputs pays, the outputs' **sell** prices are lowered just below the input cost (`sell-capped` in the report; buy prices never change). Overrides are never capped: an override that opens an exploit is a critical finding and blocks publishing.

### Admin

| Command | |
|---|---|
| `/mprice why <item\|hand>` | Derivation tree down to base values |
| `/mprice set <item\|hand> <value>` / `unset <item>` | Write/remove an override in `overrides.yml`, revalidate, republish |
| `/mprice recompute [--force]` | Rebuild now; `--force` ignores the fingerprint cache |
| `/mprice publish [--force]` | Publish a table the validator blocked (`--force`) |
| `/mprice diff` | Pending vs published, or published vs previous |
| `/mprice report` | Counts, worst recipe coverage per mod, unpriced items |
| `/mprice exploits` | Validator findings and market alerts |
| `/mprice probe [item]` | What the shop makes of an item (held, or by id from the console): material, price, market, sell guard |
| `/mprice selftest` | Live-server check of every listed item: real stack, sell guard on a fresh stack, lore, page rendering, economy |

Files, all in `plugins/ServerSideUtils/pricing/` (viewable and editable in the admin panel's **Files** view; edits are picked up within 30 s): `pricing.yml`, `seeds.yml`, `materials.yml`, `overrides.yml`, `blacklist.yml` (config), `prices.json` (published), `prices.pending.json` (blocked), `prices.previous.json`, `report.txt` / `report.json`, `legacy-prices.yml`, `market.json`, `transactions.db`.

### First deployment

Tested on a local Arclight 1.21.1-1.0.1 server (NeoForge 21.1.192) with Create 6.0.6, Mekanism 10.7.14, EssentialsX + Vault: 1993 items in 14 sections, 0 critical findings, `/mprice selftest` passing for every item. What still needs a real player on the production server:
1. Put `pricecore-*.jar` in `mods/`, deploy ServerSideUtils, remove EconomyShopGUI (jar and folder), restart. `pricecore/graph.json.gz` should appear, then `[Shop] Priced ... items` and `[Shop] Shop: ... in /shop`. If it says "Not published", `report.txt` lists the critical findings (an override that opens an exploit).
2. Skim `report.txt` (coverage per mod, unpriced items) and adjust `seeds.yml` / `overrides.yml` where a price looks off.
3. Run `/mprice selftest` from the console; it should end with "No failures."
4. Turn the economy on from the admin panel (it starts off). In game: `/shop` opens the new shop. Buy and sell a vanilla and a modded item, try `/sellall`, `/sellgui` and selling a damaged tool (it must stay), then check `/mprice exploits` and `transactions.db`.
5. Essentials' own `/sell` and `/worth` use `worth.yml`, a separate price list: disable them in Essentials' config to keep one set of prices.
6. Optionally, `/pricecore survey 32` on a pregenerated world for rarity-priced modded ores, then `/mprice recompute`.

## Dependencies

- Spigot API: 1.21.4-R0.1-SNAPSHOT
- Vault API: fdddf25e44
- Jackson Databind: 2.20.0
- Gson: 2.10.1
- Dotenv Java: 3.0.0
