package org.raindrippy.serversideutils.pricing;

import org.raindrippy.serversideutils.pricing.Recipes.Input;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;
import org.raindrippy.serversideutils.pricing.Report.Severity;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs the whole pipeline on a graph: normalize recipes, resolve base values, solve, apply item-level
 * adjustments and spreads, decide what the shop publishes, and validate. Pure: no server access, so
 * it runs off the main thread and in unit tests against a real extracted graph.
 */
public final class PricingEngine {
    public record Outcome(PriceTable table, Report report, Solver.Result solve,
                          List<RecipeNormalizer.Result> recipes, Map<String, BaseValues.Base> bases, double scale) {}

    private PricingEngine() {}

    /** Identifies one (graph, config, survey) combination; an unchanged fingerprint reuses the table. */
    public static String fingerprint(Graph graph, PricingConfig config, String surveyStamp) {
        return PricingConfig.sha256(graph.fingerprint + "|" + config.hash + "|" + surveyStamp + "|engine-1");
    }

    public static Outcome run(Graph graph, PricingConfig config, PriceTable previous, Map<String, double[]> legacyPrices,
                              String fingerprint, Instant now) {
        double scale = BaseValues.scaleFor(config);
        List<RecipeNormalizer.Result> recipes = new ArrayList<>(new RecipeNormalizer(graph, config).normalizeAll());
        for (Norm n : BaseValues.containerRecipes(graph, config)) {
            recipes.add(new RecipeNormalizer.Result(new Graph.Recipe(n.id(), n.type(), null, false, List.of(), null, null), n, null, true));
        }
        Map<String, BaseValues.Base> bases = new BaseValues(graph, config, scale, legacyPrices).compute();

        List<Norm> routes = new ArrayList<>();
        for (RecipeNormalizer.Result r : recipes) if (r.norm() != null && r.routeAllowed()) routes.add(r.norm());
        Solver.Result solve = new Solver(config, bases, routes, config.floor / scale).solve();

        Report report = new Report();
        report.fingerprint = fingerprint;
        report.generatedAt = now.toString();
        Map<String, PriceTable.Entry> entries = new LinkedHashMap<>();
        Map<String, String> unpriced = new LinkedHashMap<>();
        Map<String, String> chestSources = chestLootSources(graph);

        for (Graph.Item item : graph.items.values()) {
            Report.Coverage cov = report.coverage(item.namespace());
            cov.items++;
            report.itemsTotal++;
            Double v = solve.values().get(item.id());
            if (v == null || !Double.isFinite(v)) {
                String reason = chestSources.containsKey(item.id()) ? "chest loot only" : "no recipe or base value reaches it";
                unpriced.put(item.id(), reason);
                if (chestSources.containsKey(item.id())) report.chestOnly.put(item.id(), chestSources.get(item.id()));
                continue;
            }
            cov.itemsPriced++;
            report.itemsPriced++;
            double[] legacy = config.importManualPrices ? legacyPrices.get(item.id()) : null;
            entries.put(item.id(), finalizeEntry(item, v * scale, solve, graph, config, legacy));
        }
        for (Map.Entry<String, String> e : unpriced.entrySet()) {
            Graph.Item it = graph.items.get(e.getKey());
            if (excludedReason(it, graph, config) == null) {
                report.add(Severity.INFO, "unpriced", e.getKey(), e.getValue());
            }
        }

        for (RecipeNormalizer.Result r : recipes) {
            if (r.recipe().type().startsWith("pricecore:") || r.skip() == Recipes.Skip.SPECIAL
                    || (r.norm() != null && r.norm().id().contains("#"))
                    || r.skip() == Recipes.Skip.DECORATED_OUTPUT) continue;
            Report.Coverage cov = report.coverage(Ids.namespace(r.recipe().id()));
            cov.recipes++;
            if (r.norm() != null) cov.recipesParsed++;
            else if (r.skip() == Recipes.Skip.UNPARSED || r.skip() == Recipes.Skip.NO_OUTPUT) {
                cov.unparsedTypes.merge(r.recipe().type(), 1, Integer::sum);
            }
        }
        SellCap.apply(entries, recipes, solve, scale, config, report);
        for (PriceTable.Entry e : entries.values()) if (e.published()) report.itemsPublished++;

        PriceTable table = new PriceTable(fingerprint, now.toString(), entries, unpriced);
        new Validator(config, scale).validate(table, recipes, solve, previous, report);
        return new Outcome(table, report, solve, recipes, bases, scale);
    }

    // ------------------------------------------------------------------ item-level adjustments

    /**
     * {@code legacy}: {buy, sell} kept from the old hand-made shop, or null. Those
     * prices are used exactly as they were, so players see the same vanilla prices as before.
     */
    private static PriceTable.Entry finalizeEntry(Graph.Item item, double value, Solver.Result solve, Graph graph,
                                                  PricingConfig config, double[] legacy) {
        List<String> flags = new ArrayList<>();
        boolean durable = item.maxStack() == 1 || item.maxDamage() > 0;
        if (durable) value *= config.utilityMultiplier;
        value *= config.rarityPremium.getOrDefault(item.rarity(), 1.0);
        value = round(value, config);

        Solver.How how = solve.how().get(item.id());
        boolean crafted = how != null && how.recipe() != null;
        String source = how == null ? "?" : crafted ? "recipe:" + how.recipe().id() : how.source();
        if (solve.loops().contains(item.id())) flags.add("multiplication-loop");

        String category = category(item, value, crafted, graph, config);
        PricingConfig.Spread s = config.spread(category);
        double buy = round(value * s.buy(), config);
        double sell = round(value * s.sell(), config);
        if (legacy != null) {
            // Exactly as the old shop had it, including what it deliberately didn't sell or buy (-1).
            buy = legacy[0] > 0 ? Math.round(legacy[0] * 100) / 100.0 : -1;
            sell = legacy[1] > 0 ? Math.round(legacy[1] * 100) / 100.0 : -1;
            source = legacy[0] > 0 ? "hand-made shop" : source;
            flags.add("legacy-price");
        }
        if (buy > 0 && sell >= buy) {
            sell = -1; // can't keep sell below buy at this price: buy-only
            flags.add("sell-disabled");
        }
        String excluded = excludedReason(item, graph, config);
        return new PriceTable.Entry(item.id(), item.name() == null || item.name().isBlank() ? Ids.prettify(item.id()) : item.name(),
                value, buy, sell, category, source, excluded == null, excluded, flags);
    }

    /** 2 significant figures (configurable), 2 decimals, never below the floor. */
    static double round(double v, PricingConfig config) {
        if (!(v > 0)) return config.floor;
        double r = new BigDecimal(v).round(new MathContext(config.sigFigs, RoundingMode.HALF_UP))
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        return Math.max(config.floor, r);
    }

    static String category(Graph.Item item, double value, boolean crafted, Graph graph, PricingConfig config) {
        for (Map.Entry<String, String> o : config.categoryOverrides.entrySet()) {
            String k = o.getKey();
            if (k.startsWith("#") ? graph.tagsOf(item.id()).contains(Ids.normalize(k)) : Ids.glob(Ids.normalize(k)).matcher(item.id()).matches()) {
                return o.getValue();
            }
        }
        if (item.food()) return "food";
        if (item.maxDamage() > 0 || item.maxStack() == 1) return "tool";
        if (!crafted) return "raw";
        if (item.block() != null) return value >= config.machineMinValue ? "machine" : "decorative";
        return "processed";
    }

    /** Why the shop must not list this item, or null to publish it. */
    public static String excludedReason(Graph.Item item, Graph graph, PricingConfig config) {
        if (item == null) return "unknown item";
        String ns = item.namespace();
        if (config.blacklistNamespaces.contains(ns)) return "namespace " + ns + " blacklisted";
        for (Pattern p : config.blacklistItems) if (p.matcher(item.id()).matches()) return "item blacklisted";
        for (String t : graph.tagsOf(item.id())) if (config.blacklistTags.contains(t)) return "tag #" + t;
        if (config.blacklistSpawnEggs && Ids.path(item.id()).endsWith("_spawn_egg")) return "spawn egg";
        if (!item.tabs().isEmpty() && config.blacklistTabs.containsAll(item.tabs())) return "creative tab " + item.tabs().get(0);
        if (!config.publishVanilla && ns.equals("minecraft")) return "vanilla (left to the hand-made shop)";
        return null;
    }

    /** Items that chest/archaeology loot contains, with one table they come from. */
    private static Map<String, String> chestLootSources(Graph graph) {
        Map<String, String> out = new LinkedHashMap<>();
        LootEstimator est = new LootEstimator(graph.lootTables, graph.itemTags);
        for (String table : graph.lootTables.keySet()) {
            String p = Ids.path(table);
            if (!(p.startsWith("chests/") || p.startsWith("archaeology/"))) continue;
            for (String id : est.expected(table).keySet()) out.putIfAbsent(id, table);
        }
        return out;
    }

    // ------------------------------------------------------------------ /mprice why

    /** The derivation tree for one item, as indented lines, down to base values. */
    public static List<String> why(Solver.Result solve, double scale, String id, int maxDepth) {
        List<String> lines = new ArrayList<>();
        why(new Outcome(null, null, solve, List.of(), Map.of(), scale), id, 0, maxDepth, 1, lines, new HashSet<>());
        return lines;
    }

    public static List<String> why(Outcome o, String id, int maxDepth) {
        return why(o.solve(), o.scale(), id, maxDepth);
    }

    private static void why(Outcome o, String key, int depth, int maxDepth, double qty, List<String> lines, Set<String> seen) {
        String pad = "  ".repeat(depth);
        Double v = o.solve().values().get(key);
        String qtyStr = qty == 1 ? "" : fmt(qty) + " x ";
        if (v == null || !Double.isFinite(v)) {
            lines.add(pad + qtyStr + key + " = unpriced");
            return;
        }
        Solver.How how = o.solve().how().get(key);
        String val = fmt(v * o.scale()) + (Ids.isFluidKey(key) ? " per mB" : "");
        if (how == null || how.recipe() == null) {
            lines.add(pad + qtyStr + key + " = " + val + "  [" + (how == null ? "?" : how.source()) + "]");
            return;
        }
        Norm r = how.recipe();
        lines.add(pad + qtyStr + key + " = " + val + "  via " + r.id() + " (" + r.type() + ", makes "
                + fmt(r.primary().amount()) + (r.energyFe() > 0 ? ", " + fmt(r.energyFe()) + " FE" : "") + ")");
        if (depth >= maxDepth || !seen.add(key)) {
            if (depth >= maxDepth) lines.add(pad + "  ...");
            return;
        }
        for (Input in : r.inputs()) {
            String best = null;
            double bv = Double.POSITIVE_INFINITY;
            for (String alt : in.alternatives()) {
                Double x = o.solve().values().get(alt);
                if (x != null && x < bv) {
                    bv = x;
                    best = alt;
                }
            }
            if (best == null) best = in.alternatives().isEmpty() ? "?" : in.alternatives().get(0);
            why(o, best, depth + 1, maxDepth, in.amount(), lines, seen);
        }
        for (Output out : r.outputs()) {
            if (!out.byproduct()) continue;
            Double x = o.solve().values().get(out.key());
            lines.add(pad + "  - byproduct " + fmt(out.amount()) + " x " + out.key()
                    + (x == null ? "" : " (credit " + fmt(x * o.scale() * out.amount()) + ")"));
        }
        seen.remove(key);
    }

    static String fmt(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e9) return String.valueOf((long) d);
        return new BigDecimal(d).round(new MathContext(3)).stripTrailingZeros().toPlainString();
    }
}
