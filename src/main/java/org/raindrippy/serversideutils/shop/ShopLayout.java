package org.raindrippy.serversideutils.shop;

import org.raindrippy.serversideutils.pricing.Graph;
import org.raindrippy.serversideutils.pricing.Ids;
import org.raindrippy.serversideutils.pricing.PriceTable;
import org.raindrippy.serversideutils.pricing.PricingConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Groups the published price table into the shop GUI's sections: one per mod, vanilla first, and
 * mods with more than {@code split_threshold} items split by creative tab. Pure (no Bukkit state).
 */
public final class ShopLayout {
    /** A listed item: registry id and Bukkit material name. Prices come from the live table. */
    public record Item(String id, String material) {}

    /** {@code name} is what {@code /shop <name>} matches, e.g. {@code create} or {@code minecraft__combat}. */
    public record Section(String name, String title, String icon, List<Item> items) {}

    private ShopLayout() {}

    /** {@code materials} maps item id to Bukkit material name; items without one are left out. */
    public static List<Section> sections(PriceTable table, Graph graph, Map<String, String> materials, PricingConfig config) {
        Map<String, Integer> tabOrder = new HashMap<>();
        Map<String, Graph.Tab> tabs = new HashMap<>();
        for (Graph.Tab t : graph.tabs) {
            tabs.put(t.id(), t);
            for (int i = 0; i < t.items().size(); i++) tabOrder.putIfAbsent(t.id() + "|" + t.items().get(i), t.order() * 100000 + i);
        }

        Map<String, List<PriceTable.Entry>> byMod = new TreeMap<>();
        for (PriceTable.Entry e : table.entries.values()) {
            if (!e.published() || !materials.containsKey(e.id())) continue;
            byMod.computeIfAbsent(e.namespace(), k -> new ArrayList<>()).add(e);
        }

        List<Section> sections = new ArrayList<>();
        for (Map.Entry<String, List<PriceTable.Entry>> mod : byMod.entrySet()) {
            String ns = mod.getKey();
            String modName = graph.modName(ns);
            Map<String, List<PriceTable.Entry>> groups = new LinkedHashMap<>();
            if (mod.getValue().size() > config.splitThreshold) {
                for (PriceTable.Entry e : mod.getValue()) groups.computeIfAbsent(homeTab(graph, e.id(), ns), k -> new ArrayList<>()).add(e);
            } else {
                groups.put("", mod.getValue());
            }
            for (Map.Entry<String, List<PriceTable.Entry>> g : groups.entrySet()) {
                String tabId = g.getKey();
                List<PriceTable.Entry> entries = new ArrayList<>(g.getValue());
                sort(entries, graph, tabOrder, config);
                String name = sanitize(ns + (tabId.isEmpty() ? "" : "__" + Ids.path(tabId)));
                Graph.Tab tab = tabs.get(tabId);
                String title = tabId.isEmpty() ? modName
                        : modName + " - " + (tab != null ? tab.name() : tabId.equals("misc") ? "Misc" : Ids.prettify(tabId));
                String icon = null;
                if (tab != null && tab.icon() != null) icon = materials.get(tab.icon());
                if (icon == null) {
                    for (Graph.Tab t : graph.tabs) {
                        if (Ids.namespace(t.id()).equals(ns) && t.icon() != null && materials.containsKey(t.icon())) {
                            icon = materials.get(t.icon());
                            break;
                        }
                    }
                }
                if (icon == null) icon = materials.get(entries.get(0).id());
                List<Item> items = new ArrayList<>();
                for (PriceTable.Entry e : entries) items.add(new Item(e.id(), materials.get(e.id())));
                sections.add(new Section(name, title, icon, items));
            }
        }
        // Vanilla first, then mods alphabetically.
        sections.sort(Comparator.comparing((Section s) -> !s.name().startsWith("minecraft"))
                .thenComparing(Section::title, String.CASE_INSENSITIVE_ORDER));
        return sections;
    }

    /** The mod's own creative tab an item appears in first, or "misc". */
    private static String homeTab(Graph graph, String id, String ns) {
        Graph.Item it = graph.items.get(id);
        if (it == null || it.tabs().isEmpty()) return "misc";
        for (String t : it.tabs()) if (Ids.namespace(t).equals(ns)) return t;
        return it.tabs().get(0);
    }

    private static void sort(List<PriceTable.Entry> entries, Graph graph, Map<String, Integer> tabOrder, PricingConfig config) {
        if (config.sort.equals("value")) {
            entries.sort(Comparator.comparingDouble(PriceTable.Entry::value).thenComparing(PriceTable.Entry::id));
            return;
        }
        entries.sort(Comparator.comparingInt((PriceTable.Entry e) -> {
            Graph.Item it = graph.items.get(e.id());
            int best = Integer.MAX_VALUE;
            if (it != null) for (String t : it.tabs()) best = Math.min(best, tabOrder.getOrDefault(t + "|" + e.id(), Integer.MAX_VALUE));
            return best;
        }).thenComparing(PriceTable.Entry::id));
    }

    static String sanitize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }
}
