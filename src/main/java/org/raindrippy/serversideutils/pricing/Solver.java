package org.raindrippy.serversideutils.pricing;

import org.raindrippy.serversideutils.pricing.Recipes.Input;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cheapest-route propagation (plan section 4.2), in seed units:
 *
 * <pre>v(out) = min over recipes r of [ (sum q_in*v(in) + E_r*p_FE) * (1 + labor_r) - byproducts_r ] / q_out</pre>
 *
 * Leaves start at their base value, everything else at infinity; recipes are relaxed until nothing
 * changes (a generalized shortest path; costs are positive, so it converges). Only recipes whose
 * inputs changed are re-evaluated after the first pass.
 *
 * <p>A recipe also prices its item byproducts: what is left of its cost after crediting the other
 * outputs (only when that is at least 10% of the cost). Without this, a conversion hidden in a
 * cycle -- charcoal + stick -> 4 torches -> sawmill -> stick + <i>coal</i> -- credits the coal at
 * its seed value forever and pushes the stick, and everything made from it, down to the floor.
 *
 * <p>A recipe cycle that yields more than it consumes (ore -> more ore, a dupe machine) would lower
 * prices forever; whatever is still falling after {@link #MAX_PASSES} is a multiplication loop and is
 * clamped to the floor and flagged.
 */
public final class Solver {
    public static final int MAX_PASSES = 200;
    private static final double EPS = 1e-9;

    /** How an item got its value: a base, or the winning recipe. */
    public record How(String source, Norm recipe) {}

    public record Result(Map<String, Double> values, Map<String, How> how, Set<String> loops,
                         Map<String, Double> secondBest) {}

    private final PricingConfig config;
    private final Map<String, BaseValues.Base> bases;
    private final List<Norm> routes;
    private final double floorSeedUnits;

    public Solver(PricingConfig config, Map<String, BaseValues.Base> bases, List<Norm> routes, double floorSeedUnits) {
        this.config = config;
        this.bases = bases;
        this.routes = routes;
        this.floorSeedUnits = floorSeedUnits;
    }

    public Result solve() {
        Map<String, Double> v = new HashMap<>();
        Map<String, How> how = new HashMap<>();
        Set<String> locked = new HashSet<>();
        bases.forEach((k, b) -> {
            v.put(k, b.value());
            how.put(k, new How(b.source(), null));
            if (b.fixed()) locked.add(k);
        });

        Set<String> loops = new LinkedHashSet<>();
        if (config.bestRoute) {
            relax(routes, v, how, locked, loops);
        } else {
            // baseline-route: price everything plain crafting/smelting can make without machines, lock
            // it, then let machines price only what is left (ore multipliers can't cheapen metals).
            List<Norm> plain = new ArrayList<>();
            for (Norm r : routes) if (!r.machine()) plain.add(r);
            relax(plain, v, how, locked, loops);
            for (Map.Entry<String, Double> e : v.entrySet()) if (Double.isFinite(e.getValue())) locked.add(e.getKey());
            relax(routes, v, how, locked, loops);
        }
        return new Result(v, how, loops, secondBest(v, how));
    }

    private void relax(List<Norm> rs, Map<String, Double> v, Map<String, How> how, Set<String> locked, Set<String> loops) {
        // Recipes are tracked by index: records hash all their fields, which is slow at 100k recipes.
        Map<String, List<Integer>> byInput = new HashMap<>();
        for (int i = 0; i < rs.size(); i++) {
            Norm r = rs.get(i);
            for (Input in : r.inputs()) for (String alt : in.alternatives()) byInput.computeIfAbsent(alt, k -> new ArrayList<>()).add(i);
            // Outputs too: byproducts are credited, and the primary's value prices the byproducts.
            for (Output o : r.outputs()) byInput.computeIfAbsent(o.key(), k -> new ArrayList<>()).add(i);
        }
        java.util.BitSet dirty = new java.util.BitSet(rs.size());
        dirty.set(0, rs.size());
        Set<String> changedLate = new HashSet<>();
        int pass = 0;
        while (!dirty.isEmpty() && pass < MAX_PASSES) {
            pass++;
            Set<String> changed = new HashSet<>();
            for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1)) {
                Norm r = rs.get(i);
                Output p = r.primary();
                if (p == null || p.amount() <= 0) continue;
                if (!locked.contains(p.key())) {
                    double unit = unitCost(r, v);
                    double cur = v.getOrDefault(p.key(), Double.POSITIVE_INFINITY);
                    if (Double.isFinite(unit) && unit < cur * (1 - EPS)) {
                        v.put(p.key(), unit);
                        how.put(p.key(), new How("recipe", r));
                        changed.add(p.key());
                    }
                }
                for (Output o : r.outputs()) {
                    if (!o.byproduct() || o.kind() != Recipes.Kind.ITEM || o.amount() <= 0 || locked.contains(o.key())) continue;
                    double unit = byproductUnitCost(r, o, v);
                    double cur = v.getOrDefault(o.key(), Double.POSITIVE_INFINITY);
                    if (Double.isFinite(unit) && unit < cur * (1 - EPS)) {
                        v.put(o.key(), unit);
                        how.put(o.key(), new How("recipe", r));
                        changed.add(o.key());
                    }
                }
            }
            if (pass > MAX_PASSES - 10) changedLate.addAll(changed);
            dirty = new java.util.BitSet(rs.size());
            for (String k : changed) for (int i : byInput.getOrDefault(k, List.of())) dirty.set(i);
        }
        if (!dirty.isEmpty()) {
            // Still falling after MAX_PASSES: a yield > 1 cycle. Clamp to the floor and lock.
            for (String k : changedLate) {
                v.put(k, floorSeedUnits);
                how.put(k, new How("loop-clamped", how.containsKey(k) ? how.get(k).recipe() : null));
                locked.add(k);
                loops.add(k);
            }
        }
    }

    /**
     * Cost per unit of the recipe's primary output under the current values, after crediting the
     * byproducts; infinity if unpriceable, or for an item whose byproducts carry over 90% of the cost.
     */
    public double unitCost(Norm r, Map<String, Double> v) {
        double gross = grossCost(r, v);
        if (!Double.isFinite(gross)) return Double.POSITIVE_INFINITY;
        double credit = 0;
        for (Output o : r.outputs()) {
            if (!o.byproduct()) continue;
            Double bv = v.get(o.key());
            if (bv != null && Double.isFinite(bv)) credit += o.amount() * bv;
        }
        // A recipe whose byproducts are worth over 90% of its cost mostly makes those byproducts. For an
        // item it is no route at all: flooring it at 10% compounds in cycles (stick -> sawdust ->
        // charcoal -> torch -> sawmill -> stick + coal) and items have other recipes. Chemical and fluid
        // co-products (an electrolytic separator's hydrogen and oxygen) have nothing else: they keep 10%.
        Output p = r.primary();
        double net = gross - credit;
        if (net < gross * 0.10) {
            if (p.kind() == Recipes.Kind.ITEM) return Double.POSITIVE_INFINITY;
            net = gross * 0.10;
        }
        return net / p.amount();
    }

    /** Inputs + energy, with the recipe's labor markup; infinity if an input is unpriced. */
    private double grossCost(Norm r, Map<String, Double> v) {
        double inputs = 0;
        for (Input in : r.inputs()) {
            double best = cheapest(in, v);
            if (!Double.isFinite(best)) return Double.POSITIVE_INFINITY;
            inputs += in.amount() * best;
        }
        double gross = inputs + r.energyFe() * config.energyPricePerFe / Math.max(BaseValues.scaleFor(config), 1e-12);
        double labor = r.machine()
                ? config.laborMachine + config.laborTierStep * (config.machineTier(r.type()) - 1)
                : config.laborCrafting;
        return gross * (1 + labor);
    }

    /**
     * Cost per unit of byproduct {@code b}: the recipe's cost minus every other output at its current
     * value. Infinity unless the other outputs are priced and {@code b} carries at least 10% of the cost.
     */
    double byproductUnitCost(Norm r, Output b, Map<String, Double> v) {
        double gross = grossCost(r, v);
        if (!Double.isFinite(gross)) return Double.POSITIVE_INFINITY;
        double others = 0;
        for (Output o : r.outputs()) {
            if (o == b) continue;
            Double ov = v.get(o.key());
            if (o == r.primary() && (ov == null || !Double.isFinite(ov))) return Double.POSITIVE_INFINITY;
            if (ov != null && Double.isFinite(ov)) others += o.amount() * ov;
        }
        double net = gross - others;
        return net < gross * 0.10 ? Double.POSITIVE_INFINITY : net / b.amount();
    }

    public static double cheapest(Input in, Map<String, Double> v) {
        double best = Double.POSITIVE_INFINITY;
        for (String alt : in.alternatives()) {
            Double x = v.get(alt);
            if (x != null && x < best) best = x;
        }
        return best;
    }

    /** Next-best route cost per item, for the outlier check (a winner far below it is suspicious). */
    private Map<String, Double> secondBest(Map<String, Double> v, Map<String, How> how) {
        Map<String, Double> out = new HashMap<>();
        for (Norm r : routes) {
            Output p = r.primary();
            if (p == null) continue;
            How h = how.get(p.key());
            if (h == null || h.recipe() == null || h.recipe() == r) continue;
            double c = unitCost(r, v);
            if (Double.isFinite(c)) out.merge(p.key(), c, Math::min);
        }
        return out;
    }
}
