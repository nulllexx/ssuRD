package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Builds small synthetic graphs (schema 1) for tests, with recipes given as raw codec JSON. */
final class G {
    private final JsonObject root = new JsonObject();
    private final JsonArray items = new JsonArray();
    private final JsonArray recipes = new JsonArray();
    private final JsonArray fluids = new JsonArray();
    private final JsonArray entities = new JsonArray();
    private final JsonArray tabs = new JsonArray();
    private final JsonArray mods = new JsonArray();
    private final JsonObject itemTags = new JsonObject();
    private final JsonObject fluidTags = new JsonObject();
    private final JsonObject loot = new JsonObject();
    private final JsonArray ores = new JsonArray();
    private int recipeN;

    G() {
        root.addProperty("schema", 1);
        root.addProperty("fingerprint", "test");
    }

    G mod(String id, String name) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("version", "1.0");
        mods.add(o);
        return this;
    }

    G item(String id) {
        return item(id, 64, 0, null, null);
    }

    G item(String id, int maxStack, int maxDamage, String remainder, String block, String... tabIds) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", Ids.prettify(id));
        o.addProperty("max_stack", maxStack);
        o.addProperty("max_damage", maxDamage);
        o.addProperty("rarity", "COMMON");
        if (remainder != null) o.addProperty("remainder", remainder);
        if (block != null) o.addProperty("block", block);
        JsonArray t = new JsonArray();
        for (String tab : tabIds) t.add(tab);
        o.add("tabs", t);
        items.add(o);
        return this;
    }

    G items(String... ids) {
        for (String id : ids) item(id);
        return this;
    }

    G tag(String tag, String... ids) {
        JsonArray a = new JsonArray();
        for (String id : ids) a.add(id);
        itemTags.add(tag, a);
        return this;
    }

    G fluidTag(String tag, String... ids) {
        JsonArray a = new JsonArray();
        for (String id : ids) a.add(id);
        fluidTags.add(tag, a);
        return this;
    }

    G fluid(String id, String bucket) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        if (bucket != null) o.addProperty("bucket", bucket);
        fluids.add(o);
        return this;
    }

    G ore(String block) {
        ores.add(block);
        return this;
    }

    G tab(String id, String name, String icon, String... contents) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("icon", icon);
        o.addProperty("order", tabs.size());
        JsonArray a = new JsonArray();
        for (String c : contents) a.add(c);
        o.add("items", a);
        tabs.add(o);
        return this;
    }

    /** A recipe given only as raw codec JSON (modded shapes); "type" in the JSON is the serializer. */
    G raw(String type, String json) {
        JsonObject raw = JsonParser.parseString(json).getAsJsonObject();
        JsonObject o = new JsonObject();
        o.addProperty("id", Ids.namespace(type) + ":recipe_" + (recipeN++));
        o.addProperty("type", type);
        o.addProperty("serializer", raw.has("type") ? raw.get("type").getAsString() : type);
        o.addProperty("special", false);
        o.add("inputs", new JsonArray());
        o.add("raw", raw);
        recipes.add(o);
        return this;
    }

    /** A vanilla-style recipe through the parsed view: inputs "id*count" (alternatives with '|'). */
    G crafting(String type, String output, int count, String... inputs) {
        JsonObject o = new JsonObject();
        o.addProperty("id", "test:recipe_" + (recipeN++));
        o.addProperty("type", type);
        o.addProperty("serializer", type);
        o.addProperty("special", false);
        JsonArray ins = new JsonArray();
        for (String in : inputs) {
            String[] parts = in.split("\\*");
            JsonObject io = new JsonObject();
            JsonArray alts = new JsonArray();
            for (String a : parts[0].split("\\|")) alts.add(a);
            io.add("items", alts);
            io.addProperty("count", 1);
            int n = parts.length > 1 ? Integer.parseInt(parts[1]) : 1;
            for (int i = 0; i < n; i++) ins.add(io.deepCopy());
        }
        o.add("inputs", ins);
        JsonObject out = new JsonObject();
        out.addProperty("id", output);
        out.addProperty("count", count);
        out.addProperty("pristine", true);
        o.add("output", out);
        o.add("raw", new JsonObject());
        recipes.add(o);
        return this;
    }

    G entity(String id, String category, double health, String table) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("category", category);
        o.addProperty("max_health", health);
        o.addProperty("loot_table", table);
        entities.add(o);
        return this;
    }

    G loot(String id, String json) {
        loot.add(id, JsonParser.parseString(json));
        return this;
    }

    Graph build() {
        return build(null);
    }

    Graph build(Graph.Survey survey) {
        root.add("mods", mods);
        root.add("datapacks", new JsonArray());
        root.add("tabs", tabs);
        root.add("items", items);
        root.add("item_tags", itemTags);
        root.add("fluid_tags", fluidTags);
        root.add("ore_blocks", ores);
        root.add("fluids", fluids);
        root.add("recipes", recipes);
        root.add("entities", entities);
        root.add("loot_tables", loot);
        return Graph.parse(root, survey);
    }

    /** A config with no seeds/overrides other than the given ones, defaults otherwise. */
    static PricingConfig config(String seedsYaml) {
        return PricingConfig.fromTexts(java.util.Map.of("seeds.yml", seedsYaml));
    }
}
