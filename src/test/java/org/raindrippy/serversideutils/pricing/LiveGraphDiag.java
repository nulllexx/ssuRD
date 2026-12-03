package org.raindrippy.serversideutils.pricing;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Diagnostic against a live server's graph: -Ddiag.graph=... -Ddiag.config=... (not part of CI). */
@EnabledIfSystemProperty(named = "diag.graph", matches = ".+")
class LiveGraphDiag {
    @Test
    void diagnose() throws Exception {
        Graph g = Graph.load(Path.of(System.getProperty("diag.graph")), null);
        PricingConfig c = PricingConfig.load(Path.of(System.getProperty("diag.config")));
        var o = PricingEngine.run(g, c, null, Map.of(), "diag", Instant.now());
        Map<String, Map<String, Integer>> byType = new TreeMap<>();
        for (var r : o.recipes()) {
            String ns = Ids.namespace(r.recipe().id());
            if (!ns.equals("mekanism") && !ns.equals("create")) continue;
            String status = r.norm() == null ? "SKIP " + r.skip() : r.routeAllowed() ? (r.skip() == null ? "route " + r.norm().source() : "UNPRICEABLE") : "not-route";
            if (r.skip() == Recipes.Skip.UNPRICEABLE_INPUT) status = "UNPRICEABLE_INPUT";
            byType.computeIfAbsent(r.recipe().type(), k -> new TreeMap<>()).merge(status, 1, Integer::sum);
        }
        byType.forEach((t, m) -> System.out.println("TYPE " + t + " " + m));
        // For unpriced mod items: which recipes produce them and why are those unusable.
        Map<String, List<RecipeNormalizer.Result>> producers = new HashMap<>();
        for (var r : o.recipes()) if (r.norm() != null) for (var out : r.norm().outputs()) producers.computeIfAbsent(out.key(), k -> new ArrayList<>()).add(r);
        Map<String, Integer> blockers = new TreeMap<>();
        int shown = 0;
        for (String id : o.table().unpriced.keySet()) {
            if (!(id.startsWith("mekanism:") || id.startsWith("create:"))) continue;
            var ps = producers.getOrDefault(id, List.of());
            if (ps.isEmpty()) { blockers.merge("no producing recipe", 1, Integer::sum); continue; }
            for (var p : ps) for (var in : p.norm().inputs()) {
                boolean priced = in.alternatives().stream().anyMatch(a -> o.solve().values().containsKey(a) && Double.isFinite(o.solve().values().get(a)));
                if (!priced) blockers.merge(in.kind() + " " + (in.alternatives().isEmpty() ? "<empty>" : in.alternatives().get(0)), 1, Integer::sum);
            }
            if (shown++ < 12) System.out.println("UNPRICED " + id + " <- " + ps.get(0).recipe().id() + " " + ps.get(0).norm().inputs());
        }
        blockers.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(40).forEach(e -> System.out.println("BLOCKER " + e.getValue() + " " + e.getKey()));
        // raw shapes of a few mekanism types
        Set<String> seen = new HashSet<>();
        for (var r : g.recipes) if (r.type().startsWith("mekanism:") && seen.add(r.type()) && r.raw() != null)
            System.out.println("RAW " + r.type() + " " + r.raw().toString().substring(0, Math.min(400, r.raw().toString().length())));
    }
}
