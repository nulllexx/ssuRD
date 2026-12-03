package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * The game data PriceCore extracted ({@code pricecore/graph.json.gz}, schema 1), plus the optional
 * worldgen survey. Read-only once loaded; everything the engine needs to know about the pack.
 */
public final class Graph {
    public record Mod(String id, String name, String version) {}

    public record Item(String id, String name, int maxStack, int maxDamage, String rarity,
                       boolean food, String remainder, String block, List<String> tabs) {
        public String namespace() {
            return Ids.namespace(id);
        }
    }

    public record Tab(String id, String name, String icon, int order, List<String> items) {}

    public record ParsedInput(List<String> items, int count) {}

    public record ParsedOutput(String id, int count, boolean pristine) {}

    public record Recipe(String id, String type, String serializer, boolean special,
                         List<ParsedInput> inputs, ParsedOutput output, JsonObject raw) {}

    public record Entity(String id, String category, double maxHealth, String lootTable) {}

    /** Per-dimension block counts from {@code pricecore/survey.json}. */
    public record Survey(Map<String, Dimension> dimensions) {
        public record Dimension(int chunks, Map<String, long[]> blocks) {}
    }

    public final int schema;
    public final String fingerprint;
    public final String minecraft;
    public final List<Mod> mods;
    public final List<String> datapacks;
    public final Map<String, Item> items;
    public final List<Tab> tabs;
    public final Map<String, List<String>> itemTags;
    public final Map<String, List<String>> fluidTags;
    /** Tags of modded registries (Mekanism chemicals...), all registries merged: tag -> ids. */
    public final Map<String, List<String>> otherTags = new LinkedHashMap<>();
    public final Set<String> oreBlocks;
    /** Source fluid id to its filled bucket item, where one exists. */
    public final Map<String, String> fluidBuckets;
    public final List<Recipe> recipes;
    public final List<Entity> entities;
    public final Map<String, JsonObject> lootTables;
    public final Survey survey;

    private final Map<String, List<String>> tagsByItem;

    Graph(int schema, String fingerprint, String minecraft, List<Mod> mods, List<String> datapacks,
          Map<String, Item> items, List<Tab> tabs, Map<String, List<String>> itemTags,
          Map<String, List<String>> fluidTags, Set<String> oreBlocks, Map<String, String> fluidBuckets,
          List<Recipe> recipes, List<Entity> entities, Map<String, JsonObject> lootTables, Survey survey) {
        this.schema = schema;
        this.fingerprint = fingerprint;
        this.minecraft = minecraft;
        this.mods = mods;
        this.datapacks = datapacks;
        this.items = items;
        this.tabs = tabs;
        this.itemTags = itemTags;
        this.fluidTags = fluidTags;
        this.oreBlocks = oreBlocks;
        this.fluidBuckets = fluidBuckets;
        this.recipes = recipes;
        this.entities = entities;
        this.lootTables = lootTables;
        this.survey = survey;
        Map<String, List<String>> byItem = new HashMap<>();
        itemTags.forEach((tag, ids) -> ids.forEach(id -> byItem.computeIfAbsent(id, k -> new ArrayList<>()).add(tag)));
        this.tagsByItem = byItem;
    }

    /**
     * A copy without recipes, loot tables and entities -- what the shop layout and admin commands
     * need between recomputes. The full graph of a large pack is hundreds of MB; don't keep it.
     */
    public Graph slim() {
        Graph g = new Graph(schema, fingerprint, minecraft, mods, datapacks, items, tabs, itemTags, fluidTags, oreBlocks,
                fluidBuckets, List.of(), List.of(), Map.of(), null);
        g.fluidIds.addAll(fluidIds);
        g.otherTags.putAll(otherTags);
        return g;
    }

    public List<String> tagsOf(String itemId) {
        return tagsByItem.getOrDefault(itemId, List.of());
    }

    public boolean isItem(String id) {
        return items.containsKey(id);
    }

    public boolean isFluid(String id) {
        return fluidBuckets.containsKey(id) || fluidIds.contains(id);
    }

    private final Set<String> fluidIds = new LinkedHashSet<>();

    public String modName(String namespace) {
        for (Mod m : mods) if (m.id().equals(namespace)) return m.name();
        return namespace;
    }

    // ------------------------------------------------------------------ loading

    public static Graph load(Path graphFile, Path surveyFile) throws IOException {
        JsonObject root;
        try (InputStream in = Files.newInputStream(graphFile);
             Reader r = new InputStreamReader(graphFile.toString().endsWith(".gz") ? new GZIPInputStream(in) : in,
                     StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(r).getAsJsonObject();
        }
        Survey survey = null;
        if (surveyFile != null && Files.isRegularFile(surveyFile)) {
            try (Reader r = Files.newBufferedReader(surveyFile, StandardCharsets.UTF_8)) {
                survey = parseSurvey(JsonParser.parseReader(r).getAsJsonObject());
            }
        }
        return parse(root, survey);
    }

    public static Graph parse(JsonObject root, Survey survey) {
        int schema = root.has("schema") ? root.get("schema").getAsInt() : 0;
        if (schema != 1) throw new IllegalArgumentException("Unsupported graph schema " + schema + " (expected 1)");

        List<Mod> mods = new ArrayList<>();
        for (JsonElement e : arr(root, "mods")) {
            JsonObject o = e.getAsJsonObject();
            mods.add(new Mod(str(o, "id"), str(o, "name"), str(o, "version")));
        }
        List<String> datapacks = strings(arr(root, "datapacks"));

        Map<String, Item> items = new LinkedHashMap<>();
        for (JsonElement e : arr(root, "items")) {
            JsonObject o = e.getAsJsonObject();
            String id = str(o, "id");
            items.put(id, new Item(id, str(o, "name"), intOr(o, "max_stack", 64), intOr(o, "max_damage", 0),
                    o.has("rarity") ? str(o, "rarity") : "COMMON", o.has("food"), strOrNull(o, "remainder"),
                    strOrNull(o, "block"), strings(arr(o, "tabs"))));
        }

        List<Tab> tabs = new ArrayList<>();
        for (JsonElement e : arr(root, "tabs")) {
            JsonObject o = e.getAsJsonObject();
            tabs.add(new Tab(str(o, "id"), str(o, "name"), strOrNull(o, "icon"), intOr(o, "order", tabs.size()),
                    strings(arr(o, "items"))));
        }

        Map<String, List<String>> itemTags = tagMap(root, "item_tags");
        Map<String, List<String>> fluidTags = tagMap(root, "fluid_tags");
        Set<String> ores = new LinkedHashSet<>(strings(arr(root, "ore_blocks")));

        Map<String, String> buckets = new LinkedHashMap<>();
        Set<String> fluidIds = new LinkedHashSet<>();
        for (JsonElement e : arr(root, "fluids")) {
            JsonObject o = e.getAsJsonObject();
            fluidIds.add(str(o, "id"));
            String bucket = strOrNull(o, "bucket");
            if (bucket != null) buckets.put(str(o, "id"), bucket);
        }

        List<Recipe> recipes = new ArrayList<>();
        for (JsonElement e : arr(root, "recipes")) {
            JsonObject o = e.getAsJsonObject();
            List<ParsedInput> ins = new ArrayList<>();
            for (JsonElement in : arr(o, "inputs")) {
                JsonObject io = in.getAsJsonObject();
                ins.add(new ParsedInput(strings(arr(io, "items")), intOr(io, "count", 1)));
            }
            ParsedOutput out = null;
            if (o.has("output") && o.get("output").isJsonObject()) {
                JsonObject oo = o.getAsJsonObject("output");
                out = new ParsedOutput(str(oo, "id"), intOr(oo, "count", 1),
                        !oo.has("pristine") || oo.get("pristine").getAsBoolean());
            }
            JsonObject raw = o.has("raw") && o.get("raw").isJsonObject() ? o.getAsJsonObject("raw") : null;
            recipes.add(new Recipe(str(o, "id"), str(o, "type"), strOrNull(o, "serializer"),
                    o.has("special") && o.get("special").getAsBoolean(), ins, out, raw));
        }

        List<Entity> entities = new ArrayList<>();
        for (JsonElement e : arr(root, "entities")) {
            JsonObject o = e.getAsJsonObject();
            entities.add(new Entity(str(o, "id"), strOrNull(o, "category"),
                    o.has("max_health") ? o.get("max_health").getAsDouble() : 0, strOrNull(o, "loot_table")));
        }

        Map<String, JsonObject> loot = new LinkedHashMap<>();
        if (root.has("loot_tables")) {
            for (Map.Entry<String, JsonElement> en : root.getAsJsonObject("loot_tables").entrySet()) {
                if (en.getValue().isJsonObject()) loot.put(en.getKey(), en.getValue().getAsJsonObject());
            }
        }

        Graph g = new Graph(schema, strOrNull(root, "fingerprint"), strOrNull(root, "minecraft"), mods, datapacks,
                Collections.unmodifiableMap(items), tabs, itemTags, fluidTags, ores, buckets, recipes, entities, loot,
                survey);
        g.fluidIds.addAll(fluidIds);
        if (root.has("other_tags")) {
            for (Map.Entry<String, JsonElement> reg : root.getAsJsonObject("other_tags").entrySet()) {
                tagMap(reg.getValue().getAsJsonObject(), null).forEach((tag, ids) ->
                        g.otherTags.computeIfAbsent(tag, k -> new ArrayList<>()).addAll(ids));
            }
        }
        return g;
    }

    public static Survey parseSurvey(JsonObject root) {
        Map<String, Survey.Dimension> dims = new LinkedHashMap<>();
        if (root.has("dimensions")) {
            for (Map.Entry<String, JsonElement> d : root.getAsJsonObject("dimensions").entrySet()) {
                JsonObject o = d.getValue().getAsJsonObject();
                Map<String, long[]> blocks = new HashMap<>();
                if (o.has("blocks")) {
                    for (Map.Entry<String, JsonElement> b : o.getAsJsonObject("blocks").entrySet()) {
                        JsonObject bo = b.getValue().getAsJsonObject();
                        blocks.put(b.getKey(), new long[]{bo.get("count").getAsLong(),
                                bo.has("sum_y") ? bo.get("sum_y").getAsLong() : 0});
                    }
                }
                dims.put(d.getKey(), new Survey.Dimension(intOr(o, "chunks", 0), blocks));
            }
        }
        return new Survey(dims);
    }

    private static Map<String, List<String>> tagMap(JsonObject root, String key) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        JsonObject src = key == null ? root : root.has(key) ? root.getAsJsonObject(key) : null;
        if (src != null) {
            for (Map.Entry<String, JsonElement> en : src.entrySet()) {
                out.put(en.getKey(), strings(en.getValue().getAsJsonArray()));
            }
        }
        return out;
    }

    static JsonArray arr(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
    }

    static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>(a.size());
        for (JsonElement e : a) out.add(e.getAsString());
        return out;
    }

    static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    static String strOrNull(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    static int intOr(JsonObject o, String key, int def) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : def;
    }
}
