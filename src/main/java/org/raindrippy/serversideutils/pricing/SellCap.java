package org.raindrippy.serversideutils.pricing;

import org.raindrippy.serversideutils.pricing.Recipes.Input;
import org.raindrippy.serversideutils.pricing.Recipes.Kind;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Closes craft/uncraft arbitrage by lowering sell prices, before the validator runs.
 *
 * <p>Computed prices rarely need it (sell is 25-50% of value, buy 110-125%). It matters for prices
 * kept from the old hand-made shop: those were set without the mods in mind, and a Create mill or a
 * Mekanism crusher can turn something the shop sells cheaply into something it buys dearly. For every
 * recipe, buying (or making) the inputs must cost more than selling the outputs pays; where it
 * doesn't, the outputs' sell prices are scaled down to 98% of the input cost. Sells only ever go down,
 * buy prices never change, and overrides are left alone (the validator reports those instead).
 */
public final class SellCap {
    private static final int MAX_PASSES = 10;

    private SellCap() {}

    /** Caps sells in place; returns how many items were capped. */
    public static int apply(Map<String, PriceTable.Entry> entries, List<RecipeNormalizer.Result> recipes,
                            Solver.Result solve, double scale, PricingConfig config, Report report) {
        Map<String, double[]> original = new HashMap<>();
        Map<String, String> because = new HashMap<>();
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            Map<String, Double> factor = new HashMap<>();
            for (RecipeNormalizer.Result r : recipes) {
                Norm n = r.norm();
                if (n == null) continue;
                double cost = cost(n, entries, solve, scale, config);
                if (!Double.isFinite(cost)) continue;
                double revenue = 0;
                List<String> sellers = new ArrayList<>();
                for (Output o : n.outputs()) {
                    if (o.kind() != Kind.ITEM) continue;
                    PriceTable.Entry e = entries.get(o.key());
                    if (e == null || !e.published() || e.sell() <= 0) continue;
                    revenue += o.amount() * e.sell();
                    if (!"override".equals(e.source())) sellers.add(o.key());
                }
                if (sellers.isEmpty() || revenue <= cost * (1 + 1e-9) || revenue - cost < 0.01) continue;
                double f = cost * 0.98 / revenue;
                for (String id : sellers) {
                    if (f < factor.getOrDefault(id, 1.0)) {
                        factor.put(id, f);
                        because.put(id, n.id());
                    }
                }
            }
            if (factor.isEmpty()) break;
            factor.forEach((id, f) -> {
                PriceTable.Entry e = entries.get(id);
                original.putIfAbsent(id, new double[]{e.sell()});
                double sell = BigDecimal.valueOf(e.sell() * f).setScale(2, RoundingMode.FLOOR).doubleValue();
                if (sell < config.floor) sell = -1;
                List<String> flags = new ArrayList<>(e.flags());
                if (!flags.contains("sell-capped")) flags.add("sell-capped");
                entries.put(id, new PriceTable.Entry(e.id(), e.name(), e.value(), e.buy(), sell, e.category(), e.source(),
                        e.published(), e.excluded(), flags));
            });
        }
        original.forEach((id, was) -> report.add(Report.Severity.INFO, "sell-capped", id, String.format(
                "sell %.2f -> %s so recipe %s can't turn bought inputs into profit", was[0],
                entries.get(id).sell() < 0 ? "not bought" : String.format("%.2f", entries.get(id).sell()), because.get(id))));
        return original.size();
    }

    /** Cheapest way to get the inputs: buy them here, or make them (their computed value). */
    private static double cost(Norm n, Map<String, PriceTable.Entry> entries, Solver.Result solve, double scale,
                               PricingConfig config) {
        double cost = n.energyFe() * config.energyPricePerFe;
        for (Input in : n.inputs()) {
            double best = Double.POSITIVE_INFINITY;
            for (String alt : in.alternatives()) {
                PriceTable.Entry e = in.kind() == Kind.ITEM ? entries.get(alt) : null;
                if (e != null && e.published() && e.buy() > 0) best = Math.min(best, e.buy());
                Double v = solve.values().get(alt);
                if (v != null && Double.isFinite(v)) best = Math.min(best, v * scale);
            }
            if (!Double.isFinite(best)) return Double.POSITIVE_INFINITY;
            cost += in.amount() * best;
        }
        return cost;
    }
}
