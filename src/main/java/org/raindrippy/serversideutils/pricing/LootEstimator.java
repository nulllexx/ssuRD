package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Expected item counts per roll of a loot table, read from its codec JSON. Approximations, on the
 * conservative side for pricing: no looting/fortune/luck, {@code killed_by_player} and other context
 * conditions assumed true, {@code alternatives} take their first child, nested tables are followed
 * a few levels deep.
 */
public final class LootEstimator {
    private static final int MAX_DEPTH = 4;
    private final Map<String, JsonObject> tables;
    private final Map<String, List<String>> itemTags;

    public LootEstimator(Map<String, JsonObject> tables, Map<String, List<String>> itemTags) {
        this.tables = tables;
        this.itemTags = itemTags;
    }

    /** Expected count of each item from one evaluation of {@code tableId}. */
    public Map<String, Double> expected(String tableId) {
        Map<String, Double> out = new LinkedHashMap<>();
        JsonObject t = tables.get(tableId);
        if (t != null) table(t, 1.0, out, 0);
        return out;
    }

    private void table(JsonObject t, double factor, Map<String, Double> out, int depth) {
        if (depth > MAX_DEPTH) return;
        for (JsonElement p : RecipeNormalizer.array(t.get("pools"))) {
            if (!p.isJsonObject()) continue;
            JsonObject pool = p.getAsJsonObject();
            double rolls = pool.has("rolls") ? numberProvider(pool.get("rolls")) : 1;
            double pf = factor * rolls * conditions(pool.get("conditions"));
            entries(RecipeNormalizer.array(pool.get("entries")), pf, out, depth);
        }
    }

    /** Weighted pick among the pool's entries: each entry's share is weight / total weight. */
    private void entries(JsonArray entries, double factor, Map<String, Double> out, int depth) {
        double total = 0;
        for (JsonElement e : entries) total += weight(e);
        if (total <= 0) return;
        for (JsonElement e : entries) {
            if (!e.isJsonObject()) continue;
            entry(e.getAsJsonObject(), factor * weight(e) / total, out, depth);
        }
    }

    private void entry(JsonObject e, double factor, Map<String, Double> out, int depth) {
        String type = e.has("type") ? e.get("type").getAsString() : "minecraft:item";
        double f = factor * conditions(e.get("conditions"));
        if (f <= 0) return;
        switch (Ids.normalize(type)) {
            case "minecraft:item" -> {
                if (e.has("name")) out.merge(Ids.normalize(e.get("name").getAsString()), f * count(e), Double::sum);
            }
            case "minecraft:tag" -> {
                List<String> ids = itemTags.getOrDefault(Ids.normalize(e.get("name").getAsString()), List.of());
                boolean expand = e.has("expand") && e.get("expand").getAsBoolean();
                double each = expand && !ids.isEmpty() ? f / ids.size() : f;
                for (String id : ids) out.merge(id, each * count(e), Double::sum);
            }
            case "minecraft:loot_table" -> {
                JsonElement v = e.get("value");
                if (v != null && v.isJsonPrimitive()) {
                    JsonObject nested = tables.get(Ids.normalize(v.getAsString()));
                    if (nested != null) table(nested, f, out, depth + 1);
                } else if (v != null && v.isJsonObject()) {
                    table(v.getAsJsonObject(), f, out, depth + 1);
                }
            }
            case "minecraft:alternatives" -> {
                JsonArray children = RecipeNormalizer.array(e.get("children"));
                if (!children.isEmpty() && children.get(0).isJsonObject()) entry(children.get(0).getAsJsonObject(), f, out, depth);
            }
            case "minecraft:group", "minecraft:sequence" -> {
                for (JsonElement c : RecipeNormalizer.array(e.get("children"))) {
                    if (c.isJsonObject()) entry(c.getAsJsonObject(), f, out, depth);
                }
            }
            default -> { } // empty, dynamic
        }
    }

    private static double weight(JsonElement e) {
        if (!e.isJsonObject()) return 0;
        JsonObject o = e.getAsJsonObject();
        return o.has("weight") ? o.get("weight").getAsDouble() : 1;
    }

    /** Expected stack size after the entry's functions ({@code set_count}, {@code limit_count}). */
    private static double count(JsonObject e) {
        double c = 1;
        for (JsonElement fe : RecipeNormalizer.array(e.get("functions"))) {
            if (!fe.isJsonObject()) continue;
            JsonObject fn = fe.getAsJsonObject();
            String name = fn.has("function") ? Ids.normalize(fn.get("function").getAsString()) : "";
            double p = conditions(fn.get("conditions"));
            if (name.equals("minecraft:set_count") && fn.has("count")) {
                double n = numberProvider(fn.get("count"));
                boolean add = fn.has("add") && fn.get("add").getAsBoolean();
                c = add ? c + p * n : (1 - p) * c + p * n;
            } else if (name.equals("minecraft:limit_count") && fn.has("limit")) {
                JsonObject lim = fn.getAsJsonObject("limit");
                if (lim.has("max")) c = Math.min(c, numberProvider(lim.get("max")));
                if (lim.has("min")) c = Math.max(c, numberProvider(lim.get("min")));
            }
        }
        return Math.max(0, c);
    }

    /** Probability that all conditions pass. Unknown context checks count as passing. */
    static double conditions(JsonElement cs) {
        double p = 1;
        for (JsonElement ce : RecipeNormalizer.array(cs)) {
            if (!ce.isJsonObject()) continue;
            JsonObject c = ce.getAsJsonObject();
            String name = c.has("condition") ? Ids.normalize(c.get("condition").getAsString()) : "";
            switch (name) {
                case "minecraft:random_chance" -> p *= c.has("chance") ? numberProvider(c.get("chance")) : 1;
                case "minecraft:random_chance_with_enchanted_bonus" ->
                        p *= c.has("unenchanted_chance") ? numberProvider(c.get("unenchanted_chance")) : 1;
                case "minecraft:inverted" -> p *= 1 - conditions(c.get("term"));
                default -> { }
            }
        }
        return Math.max(0, Math.min(1, p));
    }

    /** Mean of a number provider: constants, uniform, binomial, or {min,max}. */
    public static double numberProvider(JsonElement e) {
        if (e == null || e.isJsonNull()) return 0;
        if (e.isJsonPrimitive()) return e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : 0;
        if (!e.isJsonObject()) return 0;
        JsonObject o = e.getAsJsonObject();
        String type = o.has("type") ? Ids.normalize(o.get("type").getAsString()) : "";
        switch (type) {
            case "minecraft:constant":
                return o.has("value") ? o.get("value").getAsDouble() : 0;
            case "minecraft:binomial":
                return numberProvider(o.get("n")) * numberProvider(o.get("p"));
            default:
                if (o.has("min") || o.has("max")) {
                    double min = o.has("min") ? numberProvider(o.get("min")) : 0;
                    double max = o.has("max") ? numberProvider(o.get("max")) : min;
                    return (min + max) / 2;
                }
                if (o.has("value")) return numberProvider(o.get("value"));
                return 1;
        }
    }
}
