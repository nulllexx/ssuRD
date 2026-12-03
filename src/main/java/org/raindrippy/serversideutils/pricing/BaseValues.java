package org.raindrippy.serversideutils.pricing;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Starting values for leaf items, in seed units (cobblestone = 1 with the shipped seeds), applied in
 * priority order -- the first that matches wins:
 * <ol>
 *   <li>overrides (fixed; the admin's word is final)</li>
 *   <li>seeds (fixed; the hand-set vanilla anchors that set the scale)</li>
 *   <li>tag/material inheritance: {@code c:ingots/tin} etc. resolve material {@code tin} from
 *       materials.yml, a seeded vanilla form, or the worldgen survey</li>
 *   <li>worldgen rarity of unseeded ores: {@code v_anchor * (f_anchor / f)^beta}, times dimension
 *       and depth factors</li>
 *   <li>mob drops: a kill is worth {@code k * max health}, split evenly between the distinct drops and
 *       divided by each drop's expected count (so rare drops are worth more)</li>
 *   <li>renewables (crops, saplings, flowers): low base times a renewability discount</li>
 * </ol>
 * Anything else stays unpriced: hidden from the shop and listed in the report, never guessed.
 *
 * <p>Only overrides and seeds are fixed. The rest are upper bounds the recipe solver may lower when
 * an item can be made more cheaply.
 */
public final class BaseValues {
    public record Base(double value, String source, boolean fixed) {}

    private final Graph graph;
    private final PricingConfig config;
    /** Overrides are in final currency; everything here is in seed units. */
    private final double scale;
    private final Map<String, Base> bases = new LinkedHashMap<>();
    private final Map<String, Double> materialUnits = new HashMap<>();
    private final Map<String, String> materialSources = new HashMap<>();
    private final Set<String> resolving = new HashSet<>();

    /** {buy, sell} per item (currency) kept from the old hand-made shop; buys are fixed values. */
    private final Map<String, double[]> manual;

    public BaseValues(Graph graph, PricingConfig config, double scale) {
        this(graph, config, scale, Map.of());
    }

    public BaseValues(Graph graph, PricingConfig config, double scale, Map<String, double[]> manual) {
        this.graph = graph;
        this.config = config;
        this.scale = scale;
        this.manual = manual;
    }

    /**
     * A seed on an item that hands back a container (milk bucket -> bucket, honey bottle -> glass
     * bottle) prices only its contents; {@link #containerRecipes} adds the container back. Otherwise
     * a 9-coin milk bucket would be cheaper than the 38-coin bucket it returns.
     */
    static String contentsKey(Graph graph, String id) {
        Graph.Item item = graph.items.get(id);
        if (item == null || item.remainder() == null || item.remainder().equals(id)) return id;
        return "contents:" + id;
    }

    /** Synthetic recipes: container + seeded contents -> the filled item. */
    static java.util.List<Recipes.Norm> containerRecipes(Graph graph, PricingConfig config) {
        java.util.List<Recipes.Norm> out = new java.util.ArrayList<>();
        for (String id : config.seeds.keySet()) {
            String key = contentsKey(graph, id);
            if (key.equals(id) || config.overrides.containsKey(id)) continue;
            String container = graph.items.get(id).remainder();
            out.add(new Recipes.Norm("pricecore:contents/" + id, "pricecore:contents",
                    java.util.List.of(new Recipes.Input(Recipes.Kind.ITEM, java.util.List.of(container), 1),
                            new Recipes.Input(Recipes.Kind.OTHER, java.util.List.of(key), 1)),
                    java.util.List.of(new Recipes.Output(Recipes.Kind.ITEM, id, 1, false)), 0, false, Recipes.Source.ADAPTER));
        }
        return out;
    }

    /** Seed units -> currency: {@code anchor_value / seed(anchor)}. */
    public static double scaleFor(PricingConfig config) {
        Double anchor = config.seeds.get(config.anchorItem);
        return anchor == null || anchor <= 0 ? 1.0 : config.anchorValue / anchor;
    }

    public Map<String, Base> compute() {
        config.overrides.forEach((id, v) -> bases.put(Ids.normalize(id), new Base(v / scale, "override", true)));
        if (config.importManualPrices) {
            // What the hand-made shop charges is the established economy: modded items made from those
            // items are priced from it, so the two shops can't be played against each other.
            manual.forEach((id, offer) -> {
                if (offer[0] > 0 && graph.isItem(id)) bases.putIfAbsent(id, new Base(offer[0] / scale, "hand-made shop", true));
            });
        }
        config.seeds.forEach((id, v) -> bases.putIfAbsent(contentsKey(graph, id), new Base(v, "seed", true)));

        Map<String, Double> worldgen = config.worldgenEnabled && graph.survey != null ? worldgenOreValues() : Map.of();
        inheritance(worldgen);
        worldgen.forEach((id, v) -> bases.putIfAbsent(id, new Base(v, "worldgen", false)));
        if (config.mobDropsEnabled) mobDrops();
        renewables();
        return bases;
    }

    public Map<String, Double> materialUnits() {
        return materialUnits;
    }

    // ------------------------------------------------------------------ 3. tag/material inheritance

    private void inheritance(Map<String, Double> worldgen) {
        // Ore blocks priced by the survey also tell us what their material is worth.
        Map<String, Double> worldgenMaterials = new HashMap<>();
        for (Map.Entry<String, List<String>> tag : graph.itemTags.entrySet()) {
            String[] fm = formAndMaterial(tag.getKey());
            if (fm == null || !fm[0].equals("ores")) continue;
            for (String id : tag.getValue()) {
                Double v = worldgen.get(id);
                if (v != null) worldgenMaterials.merge(fm[1], v / config.forms.getOrDefault("ores", 1.0), Math::min);
            }
        }
        for (Map.Entry<String, List<String>> tag : graph.itemTags.entrySet()) {
            String[] fm = formAndMaterial(tag.getKey());
            if (fm == null) continue;
            Double unit = unit(fm[1], worldgenMaterials);
            if (unit == null) continue;
            double v = unit * config.forms.get(fm[0]);
            for (String id : tag.getValue()) {
                Base existing = bases.get(id);
                if (existing != null && (existing.fixed() || existing.value() <= v)) continue;
                bases.put(id, new Base(v, "material:" + fm[1] + " (" + materialSources.get(fm[1]) + ")", false));
            }
        }
    }

    /** {@code c:storage_blocks/raw_iron} -> [storage_blocks, iron]; null for forms we don't price. */
    private String[] formAndMaterial(String tag) {
        String ns = Ids.namespace(tag);
        if (!ns.equals("c") && !ns.equals("forge")) return null;
        String path = Ids.path(tag);
        int slash = path.indexOf('/');
        if (slash < 0 || path.indexOf('/', slash + 1) >= 0) return null;
        String form = path.substring(0, slash);
        String material = path.substring(slash + 1);
        if (!config.forms.containsKey(form)) return null;
        if (material.startsWith("raw_")) material = material.substring(4);
        return new String[]{form, material};
    }

    /** Value of one unit (ingot/gem) of a material, or null if nothing defines it. */
    Double unit(String material, Map<String, Double> worldgenMaterials) {
        if (materialUnits.containsKey(material)) return materialUnits.get(material);
        if (!resolving.add(material)) return null; // cycle in like: references
        try {
            Double v = null;
            String source = null;
            PricingConfig.Material m = config.materials.get(material);
            if (m != null) {
                if (m.value() != null) {
                    v = m.value();
                    source = "materials.yml";
                } else if (m.like() != null) {
                    Double base = unit(m.like(), worldgenMaterials);
                    if (base != null) {
                        v = base * m.factor();
                        source = m.factor() + " x " + m.like();
                    }
                }
            }
            if (v == null) {
                v = seededForm(material);
                if (v != null) source = "seeded form";
            }
            if (v == null && worldgenMaterials.containsKey(material)) {
                v = worldgenMaterials.get(material);
                source = "worldgen";
            }
            if (v != null) {
                materialUnits.put(material, v);
                materialSources.put(material, source);
            }
            return v;
        } finally {
            resolving.remove(material);
        }
    }

    /** Cheapest seeded item among the material's unit forms (ingot, gem, raw material, dust). */
    private Double seededForm(String material) {
        Double best = null;
        for (String form : new String[]{"ingots", "gems", "raw_materials", "dusts"}) {
            for (String ns : new String[]{"c", "forge"}) {
                for (String id : graph.itemTags.getOrDefault(ns + ":" + form + "/" + material, List.of())) {
                    Double s = config.seeds.get(id);
                    if (s != null) best = best == null ? s : Math.min(best, s);
                }
            }
        }
        if (best == null) {
            for (String id : new String[]{"minecraft:" + material + "_ingot", "minecraft:" + material,
                    "minecraft:raw_" + material}) {
                Double s = config.seeds.get(id);
                if (s != null) best = best == null ? s : Math.min(best, s);
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ 4. worldgen rarity

    /** Block survey frequencies -> ore item values. */
    Map<String, Double> worldgenOreValues() {
        Map<String, Double> out = new HashMap<>();
        Map<String, String> blockToItem = new HashMap<>();
        for (Graph.Item it : graph.items.values()) if (it.block() != null) blockToItem.put(it.block(), it.id());

        // Anchors: vanilla ores whose drop is seeded, measured in the overworld (stone + deepslate variant).
        record Anchor(double freq, double value, double avgY) {}
        List<Anchor> anchors = new java.util.ArrayList<>();
        Graph.Survey.Dimension over = graph.survey.dimensions().get("minecraft:overworld");
        if (over == null || over.chunks() == 0) return out;
        config.worldgenAnchors.forEach((ore, drop) -> {
            Double v = config.seeds.get(drop);
            if (v == null) return;
            long count = 0;
            long sumY = 0;
            for (String id : new String[]{ore, "minecraft:deepslate_" + Ids.path(ore)}) {
                long[] c = over.blocks().get(id);
                if (c != null) {
                    count += c[0];
                    sumY += c[1];
                }
            }
            if (count > 0) anchors.add(new Anchor((double) count / over.chunks(), v, (double) sumY / count));
        });
        if (anchors.isEmpty()) return out;

        for (String ore : graph.oreBlocks) {
            String item = blockToItem.get(ore);
            if (item == null || config.seeds.containsKey(item)) continue;
            double best = Double.POSITIVE_INFINITY;
            for (Map.Entry<String, Graph.Survey.Dimension> d : graph.survey.dimensions().entrySet()) {
                long[] c = d.getValue().blocks().get(ore);
                if (c == null || c[0] == 0 || d.getValue().chunks() == 0) continue;
                double f = (double) c[0] / d.getValue().chunks();
                double avgY = (double) c[1] / c[0];
                Anchor a = anchors.get(0);
                for (Anchor x : anchors) {
                    if (Math.abs(Math.log(x.freq() / f)) < Math.abs(Math.log(a.freq() / f))) a = x;
                }
                double v = a.value() * Math.pow(a.freq() / f, config.worldgenBeta);
                v *= config.dimensionMultipliers.getOrDefault(Ids.path(d.getKey()), 1.0);
                v *= 1 + config.worldgenDepthPer64 * Math.max(0, (a.avgY() - avgY) / 64);
                best = Math.min(best, v); // the dimension where it is easiest to find sets the price
            }
            if (Double.isFinite(best)) out.put(item, best);
        }
        return out;
    }

    // ------------------------------------------------------------------ 5. mob drops

    private void mobDrops() {
        LootEstimator loot = new LootEstimator(graph.lootTables, graph.itemTags);
        Map<String, double[]> best = new HashMap<>();
        Map<String, String> bestMob = new HashMap<>();
        for (Graph.Entity e : graph.entities) {
            if (e.lootTable() == null || e.maxHealth() <= 0) continue;
            Map<String, Double> drops = loot.expected(e.lootTable());
            drops.values().removeIf(x -> x < 1e-4);
            if (drops.isEmpty()) continue;
            boolean passive = e.category() != null && !e.category().equals("monster");
            double kill = config.mobDropK * e.maxHealth() * (passive ? config.passiveMobDiscount : 1);
            double share = kill / drops.size();
            for (Map.Entry<String, Double> d : drops.entrySet()) {
                double v = share / d.getValue();
                double[] cur = best.get(d.getKey());
                if (cur == null || v < cur[0]) {
                    best.put(d.getKey(), new double[]{v});
                    bestMob.put(d.getKey(), e.id());
                }
            }
        }
        best.forEach((id, v) -> {
            if (graph.isItem(id)) bases.putIfAbsent(id, new Base(v[0], "mob:" + bestMob.get(id), false));
        });
    }

    // ------------------------------------------------------------------ 6. renewables

    private void renewables() {
        double v = config.renewableBase * config.renewableDiscount;
        for (String tag : config.renewableTags) {
            for (String id : graph.itemTags.getOrDefault(tag, List.of())) {
                bases.putIfAbsent(id, new Base(v, "renewable:" + tag, false));
            }
        }
    }
}
