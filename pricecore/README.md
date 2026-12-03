# PriceCore

Server-side NeoForge mod (Minecraft 1.21.1, any NeoForge 21.1.x; built against 21.1.192, the version Arclight 1.21.1-1.0.1 bundles) for the auto-priced modded shop. It only **extracts** data: pricing, validation and the shop are done by ServerSideUtils (`../src/main/java/org/raindrippy/serversideutils/pricing` and `.../shop`).

Bukkit's recipe API on a hybrid server only sees vanilla-style recipes. Create crushing, Mekanism enriching, Thermal machines and the like are only visible from the mod side (`RecipeManager`), so this half runs as a mod.

## What it writes

`pricecore/graph.json.gz` in the server root (schema 1):

| Key | Contents |
|---|---|
| `mods`, `datapacks` | mod ids, names, versions; selected data packs |
| `items` | id, name, max stack, durability, rarity, food, crafting remainder, block, creative tabs |
| `tabs` | creative tabs in display order, with icon and contents (used for shop sections) |
| `item_tags`, `fluid_tags`, `ore_blocks` | all tags (`c:` and `forge:`); blocks tagged as ores |
| `other_tags` | tags of every modded registry, e.g. Mekanism chemicals (`mekanism:carbon`), keyed by registry |
| `fluids` | source fluids and their buckets |
| `recipes` | **every** recipe: the vanilla `getIngredients()`/`getResultItem()` view plus the recipe's codec JSON (`raw`) |
| `entities` | living entity types with max health and default loot table |
| `loot_tables` | entity, chest, gameplay and archaeology loot tables as JSON |
| `fingerprint` | SHA-256 of all the above |

It is rewritten only when the fingerprint changes: after the server starts and after every `/reload`, so KubeJS/CraftTweaker recipe edits flow through. Extraction runs off the server thread and takes well under a second on vanilla.

## Commands (permission level 3)

| Command | |
|---|---|
| `/pricecore dump` | Re-extract and write the graph even if unchanged |
| `/pricecore status` | Last extraction result, survey progress |
| `/pricecore survey [radius] [dimension]` | Count blocks in `(2r+1)²` chunks around spawn (default r = 32), all dimensions or one; writes `pricecore/survey.json`. Generates missing chunks, 2 per tick, so survey a pregenerated area. Run once per pack change. |
| `/pricecore survey cancel` | Stop a running survey |

## Build

```sh
./gradlew build          # build/libs/pricecore-<version>.jar -> the server's mods/ folder
./gradlew runDumpGraph   # vanilla server: writes run/pricecore/graph.json.gz and exits
./gradlew runDumpSurvey  # the same plus a 9x9-chunk survey per dimension
```

`runDumpGraph` produces the test fixture ServerSideUtils' engine tests run against (`../src/test/resources/pricing/vanilla-graph.json.gz`). Re-run it and copy the file over when moving to a new Minecraft version.

The mod adds no blocks, items or network payloads (`displayTest = IGNORE_ALL_VERSION`), so clients don't need it.
