package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a recompute found: validator findings, recipe coverage per mod, unpriced items and the
 * biggest movers since the last published table. Written as {@code report.json} and a readable
 * {@code report.txt} (both viewable in the admin panel's server file browser).
 */
public final class Report {
    public enum Severity { CRITICAL, WARNING, INFO }

    public record Finding(Severity severity, String check, String item, String detail) {}

    /** Per mod namespace: recipes seen / understood, items seen / priced. */
    public static final class Coverage {
        public int recipes;
        public int recipesParsed;
        public int items;
        public int itemsPriced;
        public final Map<String, Integer> unparsedTypes = new TreeMap<>();

        public double recipePercent() {
            return recipes == 0 ? 100 : 100.0 * recipesParsed / recipes;
        }

        public double itemPercent() {
            return items == 0 ? 100 : 100.0 * itemsPriced / items;
        }
    }

    public record Mover(String item, double before, double after) {
        public double factor() {
            return before <= 0 ? Double.POSITIVE_INFINITY : after / before;
        }
    }

    public final List<Finding> findings = new ArrayList<>();
    public final Map<String, Coverage> coverage = new TreeMap<>();
    public final List<Mover> movers = new ArrayList<>();
    public final Map<String, String> chestOnly = new TreeMap<>();
    public String fingerprint = "";
    public String generatedAt = "";
    public int itemsTotal;
    public int itemsPriced;
    public int itemsPublished;

    public void add(Severity s, String check, String item, String detail) {
        findings.add(new Finding(s, check, item, detail));
    }

    public boolean hasCritical() {
        return findings.stream().anyMatch(f -> f.severity() == Severity.CRITICAL);
    }

    public long count(Severity s) {
        return findings.stream().filter(f -> f.severity() == s).count();
    }

    public Coverage coverage(String namespace) {
        return coverage.computeIfAbsent(namespace, k -> new Coverage());
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("fingerprint", fingerprint);
        root.addProperty("generated_at", generatedAt);
        JsonObject summary = new JsonObject();
        summary.addProperty("items", itemsTotal);
        summary.addProperty("priced", itemsPriced);
        summary.addProperty("published", itemsPublished);
        for (Severity s : Severity.values()) summary.addProperty(s.name().toLowerCase(), count(s));
        root.add("summary", summary);
        JsonArray f = new JsonArray();
        for (Finding x : findings) {
            JsonObject o = new JsonObject();
            o.addProperty("severity", x.severity().name());
            o.addProperty("check", x.check());
            o.addProperty("item", x.item());
            o.addProperty("detail", x.detail());
            f.add(o);
        }
        root.add("findings", f);
        JsonObject cov = new JsonObject();
        coverage.forEach((ns, c) -> {
            JsonObject o = new JsonObject();
            o.addProperty("recipes", c.recipes);
            o.addProperty("recipes_parsed", c.recipesParsed);
            o.addProperty("items", c.items);
            o.addProperty("items_priced", c.itemsPriced);
            JsonObject types = new JsonObject();
            c.unparsedTypes.forEach(types::addProperty);
            o.add("unparsed_types", types);
            cov.add(ns, o);
        });
        root.add("coverage", cov);
        JsonArray mv = new JsonArray();
        for (Mover m : movers) {
            JsonObject o = new JsonObject();
            o.addProperty("item", m.item());
            o.addProperty("before", m.before());
            o.addProperty("after", m.after());
            mv.add(o);
        }
        root.add("movers", mv);
        JsonObject chest = new JsonObject();
        chestOnly.forEach(chest::addProperty);
        root.add("chest_loot_only", chest);
        return root;
    }

    public String toText() {
        StringBuilder b = new StringBuilder();
        b.append("PriceCore report  ").append(generatedAt).append('\n');
        b.append("fingerprint ").append(fingerprint).append("\n\n");
        b.append(String.format("Items: %d, priced %d, published %d%n", itemsTotal, itemsPriced, itemsPublished));
        b.append(String.format("Findings: %d critical, %d warnings, %d info%n%n", count(Severity.CRITICAL),
                count(Severity.WARNING), count(Severity.INFO)));
        b.append("Coverage per mod (recipes understood / items priced)\n");
        coverage.forEach((ns, c) -> {
            b.append(String.format("  %-28s recipes %5d/%-5d (%5.1f%%)  items %5d/%-5d (%5.1f%%)%n", ns,
                    c.recipesParsed, c.recipes, c.recipePercent(), c.itemsPriced, c.items, c.itemPercent()));
            c.unparsedTypes.forEach((t, n) -> b.append(String.format("      unparsed %-40s x%d%n", t, n)));
        });
        for (Severity s : Severity.values()) {
            List<Finding> fs = findings.stream().filter(f -> f.severity() == s).toList();
            if (fs.isEmpty()) continue;
            b.append('\n').append(s).append(" (").append(fs.size()).append(")\n");
            Map<String, Integer> perCheck = new LinkedHashMap<>();
            for (Finding f : fs) {
                int n = perCheck.merge(f.check(), 1, Integer::sum);
                if (n <= 200) b.append("  [").append(f.check()).append("] ").append(f.item()).append(": ").append(f.detail()).append('\n');
            }
            perCheck.forEach((c, n) -> {
                if (n > 200) b.append("  ... ").append(n - 200).append(" more ").append(c).append('\n');
            });
        }
        if (!movers.isEmpty()) {
            b.append("\nBiggest movers since last publish\n");
            for (Mover m : movers) b.append(String.format("  %-40s %10.2f -> %10.2f%n", m.item(), m.before(), m.after()));
        }
        if (!chestOnly.isEmpty()) {
            b.append("\nChest-loot-only items (unpriced unless seeded)\n");
            chestOnly.forEach((id, t) -> b.append("  ").append(id).append("  (").append(t).append(")\n"));
        }
        return b.toString();
    }
}
