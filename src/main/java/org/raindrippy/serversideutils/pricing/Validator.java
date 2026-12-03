package org.raindrippy.serversideutils.pricing;

import org.raindrippy.serversideutils.pricing.Recipes.Input;
import org.raindrippy.serversideutils.pricing.Recipes.Kind;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;
import org.raindrippy.serversideutils.pricing.Report.Severity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Anti-exploit checks run after every recompute (plan section 5). Critical findings block
 * publishing unless forced.
 * <ol>
 *   <li><b>buy-sell</b>: {@code sell < buy} for every item, also at the edges of the market band.</li>
 *   <li><b>craft-arbitrage</b>: for every recipe -- blacklisted recycling recipes included, they still
 *       exist in game -- buying the inputs must cost at least what selling the outputs pays.</li>
 *   <li><b>uncraft-arbitrage</b>: the same check, labelled when the recipe reverses another one
 *       (block -> ingots, packing/unpacking).</li>
 *   <li><b>multiplication-loop</b>: yield > 1 cycles, clamped to the floor by the solver.</li>
 *   <li><b>moved</b>: items whose price moved more than {@code diff_alert_factor} since the last
 *       published table; plus <b>outlier-route</b>, a winning recipe far below the next-best route.</li>
 * </ol>
 * Prices kept from the old hand-made shop are part of the table, so they are checked like any other.
 */
public final class Validator {
    private final PricingConfig config;
    private final double scale;

    public Validator(PricingConfig config, double scale) {
        this.config = config;
        this.scale = scale;
    }

    public void validate(PriceTable table, List<RecipeNormalizer.Result> recipes, Solver.Result solve,
                         PriceTable previous, Report report) {
        double globalBand = config.marketEnabled ? config.marketBand : 0;

        // 1. buy -> sell, including the band edges (sell at its highest vs buy at its lowest).
        for (PriceTable.Entry e : table.entries.values()) {
            if (!e.published() || e.sell() < 0 || e.buy() <= 0) continue; // not sold: nothing to compare
            // Each item moves within its own band, narrowed for tight spreads (MarketModel.itemBand).
            double band = MarketModel.itemBand(globalBand, e.buy(), e.sell());
            if (e.sell() * (1 + band) >= e.buy() * (1 - band)) {
                report.add(Severity.CRITICAL, "buy-sell", e.id(), String.format(
                        "sell %.2f%s >= buy %.2f%s", e.sell(), band > 0 ? " (x" + (1 + band) + ")" : "",
                        e.buy(), band > 0 ? " (x" + (1 - band) + ")" : ""));
            }
        }

        // 2./3. arbitrage through any recipe.
        Set<String> pairs = new HashSet<>();
        for (RecipeNormalizer.Result r : recipes) {
            if (r.norm() == null) continue;
            Output p = r.norm().primary();
            if (p == null) continue;
            for (Input in : r.norm().inputs()) for (String alt : in.alternatives()) pairs.add(alt + ">" + p.key());
        }
        for (RecipeNormalizer.Result r : recipes) {
            Norm n = r.norm();
            if (n == null) continue;
            double cost = buyCost(n, table, solve);
            if (!Double.isFinite(cost)) continue;
            double revenue = revenue(n, table);
            Output p = n.primary();
            if (revenue > cost * (1 + 1e-9) && revenue - cost >= 0.01) {
                boolean reverse = false;
                for (Input in : n.inputs()) for (String alt : in.alternatives()) if (pairs.contains(p.key() + ">" + alt)) reverse = true;
                report.add(Severity.CRITICAL, reverse ? "uncraft-arbitrage" : "craft-arbitrage", p.key(), String.format(
                        "recipe %s (%s): inputs cost %.2f, outputs sell for %.2f", n.id(), n.type(), cost, revenue));
            }
            // Self-yield > 1 (seed -> 2 seeds) with nothing else of value consumed: a free multiplier,
            // even if prices converged. Template duplication (template + 7 diamonds -> 2) is not one.

            for (Input in : n.inputs()) {
                if (!in.alternatives().contains(p.key()) || p.amount() <= in.amount()) continue;
                double others = 0;
                for (Input o : n.inputs()) {
                    if (o == in) continue;
                    double c = Solver.cheapest(o, solve.values());
                    others += Double.isFinite(c) ? o.amount() * c : 0;
                }
                Double self = solve.values().get(p.key());
                if (self != null && others < 0.01 * self * (p.amount() - in.amount())) {
                    report.add(Severity.WARNING, "multiplication-loop", p.key(),
                            "recipe " + n.id() + " yields " + PricingEngine.fmt(p.amount()) + " from " + PricingEngine.fmt(in.amount()));
                }
            }
        }

        // 4. loops the solver had to clamp.
        for (String k : solve.loops()) {
            report.add(Severity.WARNING, "multiplication-loop", k, "price kept falling through a recipe cycle; clamped to the floor");
        }

        // 5a. outlier routes.
        for (Map.Entry<String, Double> e : solve.secondBest().entrySet()) {
            Double best = solve.values().get(e.getKey());
            if (best == null || !table.entries.containsKey(e.getKey())) continue;
            if (best < config.outlierRatio * e.getValue()) {
                Solver.How h = solve.how().get(e.getKey());
                report.add(Severity.WARNING, "outlier-route", e.getKey(), String.format(
                        "winning recipe %s costs %.2f, next best %.2f -- a dupe or recycling path?",
                        h != null && h.recipe() != null ? h.recipe().id() : "?", best * scale, e.getValue() * scale));
            }
        }

        // 5b. diff vs the last published table.
        if (previous != null) {
            List<Report.Mover> movers = new ArrayList<>();
            for (PriceTable.Entry e : table.entries.values()) {
                PriceTable.Entry before = previous.get(e.id());
                if (before == null || before.value() <= 0) continue;
                double f = e.value() / before.value();
                if (f > config.diffAlertFactor || f < 1 / config.diffAlertFactor) {
                    report.add(Severity.WARNING, "moved", e.id(), String.format("%.2f -> %.2f (x%.2f)", before.value(), e.value(), f));
                }
                if (Math.abs(Math.log(f)) > 1e-6) movers.add(new Report.Mover(e.id(), before.value(), e.value()));
            }
            movers.sort(Comparator.comparingDouble((Report.Mover m) -> -Math.abs(Math.log(m.factor()))));
            report.movers.addAll(movers.subList(0, Math.min(25, movers.size())));
        }
    }

    /** What selling the recipe's item outputs to the shop pays. */
    private static double revenue(Norm n, PriceTable table) {
        double revenue = 0;
        for (Output o : n.outputs()) {
            if (o.kind() != Kind.ITEM) continue;
            PriceTable.Entry e = table.get(o.key());
            if (e != null && e.published() && e.sell() > 0) revenue += o.amount() * e.sell();
        }
        return revenue;
    }

    /** Cheapest way to buy the recipe's inputs from the shop, plus energy and fluid costs. */
    private double buyCost(Norm n, PriceTable table, Solver.Result solve) {
        double cost = n.energyFe() * config.energyPricePerFe;
        for (Input in : n.inputs()) {
            double best = Double.POSITIVE_INFINITY;
            for (String alt : in.alternatives()) {
                double price;
                if (in.kind() == Kind.ITEM) {
                    PriceTable.Entry e = table.get(alt);
                    price = e != null && e.published() && e.buy() > 0 ? e.buy() : Double.POSITIVE_INFINITY;
                } else {
                    // Fluids and chemicals aren't sold by the shop: they cost what it takes to make them.
                    Double v = solve.values().get(alt);
                    price = v == null ? Double.POSITIVE_INFINITY : v * scale;
                }
                best = Math.min(best, price);
            }
            if (!Double.isFinite(best)) return Double.POSITIVE_INFINITY; // an input the shop doesn't sell
            cost += in.amount() * best;
        }
        return cost;
    }
}
