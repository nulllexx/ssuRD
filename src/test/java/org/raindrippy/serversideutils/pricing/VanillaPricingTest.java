package org.raindrippy.serversideutils.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The whole engine on the real vanilla 1.21.1 graph PriceCore extracted ({@code vanilla-graph.json.gz},
 * regenerate with {@code ./gradlew runDumpGraph} in pricecore/), with the shipped seeds and settings.
 */
class VanillaPricingTest {
    private static PricingEngine.Outcome published;
    private static PricingEngine.Outcome defaults;

    @BeforeAll
    static void run() throws Exception {
        Graph g = Fixtures.vanilla();
        published = PricingEngine.run(g, Fixtures.defaults(c -> c.publishVanilla = true), null, Map.of(), "fp", Instant.EPOCH);
        defaults = PricingEngine.run(g, Fixtures.defaults(), null, Map.of(), "fp", Instant.EPOCH);
    }

    private static PriceTable.Entry e(String id) {
        PriceTable.Entry e = published.table().get(id);
        assertNotNull(e, id + " should be priced");
        return e;
    }

    @Test
    @DisplayName("every non-special vanilla recipe is understood")
    void fullRecipeCoverage() {
        Report.Coverage c = published.report().coverage.get("minecraft");
        assertEquals(c.recipes, c.recipesParsed, "unparsed: " + c.unparsedTypes);
        assertTrue(c.recipes > 1200);
    }

    @Test
    @DisplayName("with vanilla listed, the shipped seeds produce no critical findings")
    void noCriticalFindings() {
        List<Report.Finding> critical = published.report().findings.stream()
                .filter(f -> f.severity() == Report.Severity.CRITICAL).toList();
        assertTrue(critical.isEmpty(), "critical: " + critical);
    }

    @Test
    @DisplayName("seeded and inherited anchors keep their seed value")
    void anchors() {
        assertEquals(1.0, e("minecraft:cobblestone").value());
        assertEquals(150.0, e("minecraft:diamond").value());
        // c:ingots/iron inherits iron's unit from the seeded raw_iron; cheaper than smelting it.
        assertEquals(12.0, e("minecraft:iron_ingot").value());
        assertTrue(e("minecraft:iron_ingot").source().startsWith("material:iron"));
    }

    @Test
    @DisplayName("crafted items cost their inputs plus labor")
    void propagation() {
        // planks: 1 log (4) -> 4 planks, +5% labor = 1.05 each
        assertEquals(1.05, published.solve().values().get("minecraft:oak_planks"), 1e-9);
        // hopper: 5 iron (60) + chest (8 planks * 1.05 * 1.05 = 8.82) = 68.82, +5% = 72.26
        assertEquals(72.26, published.solve().values().get("minecraft:hopper"), 0.01);
        assertEquals(72.0, e("minecraft:hopper").value()); // 2 significant figures
        assertEquals("machine", e("minecraft:hopper").category());
    }

    @Test
    @DisplayName("furnace recipes consume 1/8 coal of fuel")
    void smeltingFuel() {
        // stone: cobblestone 1 + coal 6/8 = 1.75, +5% = 1.8375
        assertEquals(1.8375, published.solve().values().get("minecraft:stone"), 1e-9);
    }

    @Test
    @DisplayName("a seeded container item adds its container back (milk bucket > bucket)")
    void containerSeeds() {
        double bucket = published.solve().values().get("minecraft:bucket");
        double milk = published.solve().values().get("minecraft:milk_bucket");
        assertTrue(milk > bucket, "milk " + milk + " vs bucket " + bucket);
    }

    @Test
    @DisplayName("fluids are linked to their buckets")
    void buckets() {
        double bucket = published.solve().values().get("minecraft:bucket");
        double water = published.solve().values().get("minecraft:water_bucket");
        assertEquals(bucket * 1.05, water, 1e-6);
    }

    @Test
    @DisplayName("sell stays below buy for every item")
    void spreadInvariant() {
        for (PriceTable.Entry x : published.table().entries.values()) {
            assertTrue(x.sell() < x.buy(), x.id() + " sell " + x.sell() + " buy " + x.buy());
        }
    }

    @Test
    @DisplayName("spawn eggs and op blocks are never listed")
    void exclusions() throws Exception {
        Graph g = Fixtures.vanilla();
        PricingConfig c = Fixtures.defaults(x -> x.publishVanilla = true);
        assertEquals("spawn egg", PricingEngine.excludedReason(g.items.get("minecraft:zombie_spawn_egg"), g, c));
        assertEquals("item blacklisted", PricingEngine.excludedReason(g.items.get("minecraft:command_block"), g, c));
        assertNull(PricingEngine.excludedReason(g.items.get("minecraft:hopper"), g, c));
    }

    @Test
    @DisplayName("vanilla is listed by default; publish_vanilla: false leaves it out")
    void vanillaPublishing() throws Exception {
        assertTrue(defaults.report().itemsPublished > 900);
        var off = PricingEngine.run(Fixtures.vanilla(), Fixtures.defaults(c -> c.publishVanilla = false), null, Map.of(), "fp", Instant.EPOCH);
        assertEquals(0, off.report().itemsPublished);
        assertTrue(off.report().itemsPriced > 1000);
    }

    @Test
    @DisplayName("/mprice why walks down to base values")
    void why() {
        List<String> lines = PricingEngine.why(published, "minecraft:hopper", 4);
        assertTrue(lines.get(0).contains("via minecraft:hopper"), lines.get(0));
        assertTrue(lines.stream().anyMatch(l -> l.contains("5 x minecraft:iron_ingot")), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("minecraft:oak_log = 4  [seed]")), String.join("\n", lines));
    }

    @Test
    @DisplayName("smithing trims are decorations, not production routes")
    void smithingTrim() {
        assertNull(published.recipes().stream()
                .filter(r -> "minecraft:smithing_trim".equals(r.recipe().serializer()) && r.routeAllowed())
                .findAny().orElse(null));
    }
}
