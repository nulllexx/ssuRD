package org.raindrippy.serversideutils.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Base values, the solver, rounding and the validator on small synthetic packs. */
class EngineTest {

    private static PricingEngine.Outcome run(Graph g, PricingConfig c) {
        return PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
    }

    private static PricingConfig config(Map<String, String> texts) {
        return PricingConfig.fromTexts(texts);
    }

    @Test
    @DisplayName("materials.yml 'like' prices every mod's tin from one line")
    void materialInheritance() {
        Graph g = new G().items("minecraft:raw_copper", "a:tin_ingot", "b:tin_ingot", "a:tin_nugget", "a:tin_block")
                .tag("c:raw_materials/copper", "minecraft:raw_copper").tag("c:ingots/tin", "a:tin_ingot", "b:tin_ingot")
                .tag("c:nuggets/tin", "a:tin_nugget").tag("c:storage_blocks/tin", "a:tin_block").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {minecraft:raw_copper: 4}",
                "materials.yml", "materials:\n  tin: { like: copper, factor: 2.0 }\n"));
        var o = run(g, c);
        assertEquals(8.0, o.solve().values().get("a:tin_ingot"), 1e-9);
        assertEquals(8.0, o.solve().values().get("b:tin_ingot"), 1e-9);
        assertEquals(72.0, o.solve().values().get("a:tin_block"), 1e-9);
        assertEquals(8.0 / 9, o.solve().values().get("a:tin_nugget"), 1e-9);
        assertTrue(o.table().get("a:tin_ingot").source().contains("2.0 x copper"));
    }

    @Test
    @DisplayName("worldgen: an unseeded ore is priced by rarity against the nearest anchor")
    void worldgenRarity() {
        Graph.Survey survey = new Graph.Survey(Map.of(
                "minecraft:overworld", new Graph.Survey.Dimension(100, new HashMap<>(Map.of(
                        "minecraft:iron_ore", new long[]{1000, 1000 * 16L},
                        "minecraft:coal_ore", new long[]{2000, 2000 * 64L},
                        "minecraft:diamond_ore", new long[]{50, 50 * -50L},
                        "a:tin_ore", new long[]{500, 500 * 16L}))),
                "minecraft:the_nether", new Graph.Survey.Dimension(100, new HashMap<>(Map.of(
                        "a:hell_ore", new long[]{500, 500 * 16L})))));
        Graph g = new G().items("minecraft:raw_iron", "minecraft:coal", "minecraft:diamond", "a:raw_tin")
                .item("a:tin_ore", 64, 0, null, "a:tin_ore").item("a:hell_ore", 64, 0, null, "a:hell_ore")
                .ore("a:tin_ore").ore("a:hell_ore")
                .tag("c:ores/tin", "a:tin_ore").tag("c:raw_materials/tin", "a:raw_tin").build(survey);
        PricingConfig c = config(Map.of("seeds.yml", "items: {minecraft:raw_iron: 12, minecraft:coal: 6, minecraft:diamond: 150}"));
        var o = run(g, c);
        double expected = 12 * Math.pow(10.0 / 5.0, 0.7); // nearest anchor: iron (10/chunk vs 5/chunk)
        assertEquals(expected, o.solve().values().get("a:tin_ore"), 1e-6);
        // The ore's material carries to the raw form via c:raw_materials/tin.
        assertEquals(expected, o.solve().values().get("a:raw_tin"), 1e-6);
        assertEquals(expected * 1.3, o.solve().values().get("a:hell_ore"), 1e-6); // nether multiplier
    }

    @Test
    @DisplayName("mob drops: a kill's worth is split between drops, rarer drops are worth more")
    void mobDrops() {
        Graph g = new G().items("a:fang", "a:horn").entity("a:beast", "monster", 40, "a:entities/beast")
                .loot("a:entities/beast", """
                        {"pools":[{"rolls":1,"entries":[{"type":"minecraft:item","name":"a:fang",
                          "functions":[{"function":"minecraft:set_count","count":{"type":"minecraft:uniform","min":0,"max":2}}]}]},
                         {"rolls":1,"entries":[{"type":"minecraft:item","name":"a:horn"}],
                          "conditions":[{"condition":"minecraft:random_chance","chance":0.1}]}]}""").build();
        var o = run(g, config(Map.of()));
        assertEquals(2.0, o.solve().values().get("a:fang"), 1e-9);  // 0.1 * 40 / 2 drops / 1 per kill
        assertEquals(20.0, o.solve().values().get("a:horn"), 1e-9); // ... / 0.1 per kill
    }

    @Test
    @DisplayName("scale: seeds are in seed units, overrides in final currency")
    void scaleAndOverrides() {
        Graph g = new G().items("minecraft:cobblestone", "a:x", "a:y").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {minecraft:cobblestone: 2, a:x: 4}",
                "overrides.yml", "items: {a:y: 10}",
                "pricing.yml", "scale: {anchor: minecraft:cobblestone, anchor_value: 1.0}"));
        var o = run(g, c);
        assertEquals(1.0, o.table().get("minecraft:cobblestone").value());
        assertEquals(2.0, o.table().get("a:x").value());
        assertEquals(10.0, o.table().get("a:y").value());
    }

    @Test
    @DisplayName("nothing traceable stays unpriced instead of guessed")
    void unpricedNeverGuessed() {
        Graph g = new G().items("a:orphan", "a:made").crafting("minecraft:crafting", "a:made", 1, "a:orphan").build();
        var o = run(g, config(Map.of()));
        assertNull(o.table().get("a:orphan"));
        assertNull(o.table().get("a:made"));
        assertTrue(o.report().findings.stream().anyMatch(f -> f.check().equals("unpriced") && f.item().equals("a:made")));
    }

    @Test
    @DisplayName("a yield > 1 cycle is clamped to the floor and flagged")
    void multiplicationLoop() {
        Graph g = new G().items("a:seed").tag("c:seeds", "a:seed").crafting("minecraft:crafting", "a:seed", 2, "a:seed").build();
        var o = run(g, config(Map.of()));
        assertTrue(o.solve().loops().contains("a:seed"));
        assertEquals(0.01, o.table().get("a:seed").value());
        assertTrue(o.table().get("a:seed").flags().contains("multiplication-loop"));
        assertTrue(o.report().findings.stream().anyMatch(f -> f.check().equals("multiplication-loop")));
    }

    @Test
    @DisplayName("byproducts are credited, but a recipe that mostly makes its byproduct doesn't price the main product")
    void byproductCredit() {
        Graph g = new G().items("a:ore", "a:dust", "a:gem")
                .raw("a:crusher", "{\"input\":{\"item\":\"a:ore\"},\"output\":{\"id\":\"a:dust\"},"
                        + "\"secondary_output\":{\"id\":\"a:gem\"},\"secondary_chance\":1.0}").build();
        var o = run(g, config(Map.of("seeds.yml", "items: {a:ore: 10, a:gem: 4}")));
        assertEquals(7.0, o.solve().values().get("a:dust"), 1e-9); // 10 * 1.1 = 11, minus the gem's 4
        // The gem is worth more than 90% of the cost: the crusher says nothing about the dust's value.
        o = run(g, config(Map.of("seeds.yml", "items: {a:ore: 10, a:gem: 100}")));
        assertTrue(o.solve().values().get("a:dust") == null || !Double.isFinite(o.solve().values().get("a:dust")));
    }

    @Test
    @DisplayName("a recipe prices its byproducts too, so a conversion hidden in a cycle can't sink the main product")
    void byproductRoute() {
        // stick + charcoal -> 4 torches -> sawmill -> stick + coal. Coal isn't seeded: the sawmill prices it
        // from the charcoal it really came from, and the stick keeps its plank price.
        Graph g = new G().items("a:planks", "a:stick", "a:charcoal", "a:torch", "a:coal")
                .crafting("minecraft:crafting", "a:stick", 4, "a:planks", "a:planks")
                .crafting("minecraft:crafting", "a:torch", 4, "a:stick", "a:charcoal")
                .raw("a:sawing", "{\"input\":{\"item\":\"a:torch\",\"count\":4},\"main_output\":{\"id\":\"a:stick\"},"
                        + "\"secondary_output\":{\"id\":\"a:coal\"},\"secondary_chance\":1.0}").build();
        var o = run(g, config(Map.of("seeds.yml", "items: {a:planks: 1, a:charcoal: 2}")));
        assertTrue(o.solve().loops().isEmpty(), o.solve().loops().toString());
        assertEquals(0.525, o.solve().values().get("a:stick"), 1e-9); // 2 planks * 1.05 / 4
        double coal = o.solve().values().get("a:coal");
        assertTrue(coal > 2 && coal < 3, "coal from charcoal + processing: " + coal);
    }

    @Test
    @DisplayName("rounding: 2 significant figures, never below the floor")
    void rounding() {
        PricingConfig c = new PricingConfig();
        assertEquals(1200.0, PricingEngine.round(1234.5, c));
        assertEquals(0.01, PricingEngine.round(0.0012, c));
        assertEquals(1.3, PricingEngine.round(1.26, c));
    }

    @Test
    @DisplayName("sell at the top of an item's market band stays below buy at the bottom")
    void bandEdges() {
        Graph g = new G().items("a:x").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {a:x: 10}",
                "pricing.yml", "spread: {raw: {buy: 1.15, sell: 0.7}}\nmarket: {enabled: true, band: 0.3}"));
        var o = run(g, c);
        // 11.5 / 7: a tight spread narrows this item's market band instead of blocking it.
        assertTrue(o.report().findings.stream().noneMatch(f -> f.check().equals("buy-sell")), o.report().findings.toString());
        PriceTable.Entry e = o.table().get("a:x");
        double band = MarketModel.itemBand(0.3, e.buy(), e.sell());
        assertTrue(band < 0.3 && e.sell() * (1 + band) < e.buy() * (1 - band));
    }

    @Test
    @DisplayName("old hand-made prices become fixed values that modded items are priced from")
    void legacyAsBase() {
        Graph g = new G().items("minecraft:iron_ingot", "a:plate").crafting("minecraft:crafting", "a:plate", 1, "minecraft:iron_ingot").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {minecraft:iron_ingot: 12}"));
        Map<String, double[]> manual = Map.of("minecraft:iron_ingot", new double[]{3, 1});
        // Not imported: ignored entirely.
        c.importManualPrices = false;
        var o = PricingEngine.run(g, c, null, manual, "fp", Instant.EPOCH);
        assertEquals(12.0, o.table().get("minecraft:iron_ingot").value());
        // Imported (the default), the hand-made price becomes iron's value and plates follow it.
        c.importManualPrices = true;
        o = PricingEngine.run(g, c, null, manual, "fp", Instant.EPOCH);
        assertTrue(o.report().findings.stream().noneMatch(f -> f.severity() == Report.Severity.CRITICAL), o.report().findings.toString());
        assertEquals(3.0, o.table().get("minecraft:iron_ingot").value());
        assertEquals("hand-made shop", o.table().get("minecraft:iron_ingot").source());
        assertEquals(3.15, o.solve().values().get("a:plate"), 1e-9);
    }

    @Test
    @DisplayName("validator: big movers since the last publish are flagged")
    void diff() {
        Graph g = new G().items("a:x").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {a:x: 12}"));
        PriceTable prev = new PriceTable("old", "t", Map.of("a:x", new PriceTable.Entry("a:x", "X", 1, 1.1, 0.3, "raw", "seed",
                true, null, List.of())), Map.of());
        var o = PricingEngine.run(g, c, prev, Map.of(), "fp", Instant.EPOCH);
        assertTrue(o.report().findings.stream().anyMatch(f -> f.check().equals("moved")));
        assertEquals(1, o.report().movers.size());
    }

    @Test
    @DisplayName("loot estimator on the real vanilla zombie table")
    void vanillaZombieLoot() throws Exception {
        Graph g = Fixtures.vanilla();
        Map<String, Double> e = new LootEstimator(g.lootTables, g.itemTags).expected("minecraft:entities/zombie");
        assertEquals(1.0, e.get("minecraft:rotten_flesh"), 1e-9);              // uniform 0..2
        assertEquals(0.025 / 3, e.get("minecraft:iron_ingot"), 1e-9);          // 2.5% unenchanted, 1 of 3 entries
    }

    @Test
    @DisplayName("price table round-trips through JSON")
    void tableJson() {
        PriceTable t = new PriceTable("fp", "now", Map.of("a:x", new PriceTable.Entry("a:x", "X", 2, 2.3, 0.6, "raw", "seed",
                false, "blacklisted", List.of("f"))), Map.of("a:y", "why"));
        PriceTable back = PriceTable.fromJson(t.toJson());
        assertEquals(t.entries, back.entries);
        assertEquals(t.unpriced, back.unpriced);
        assertEquals("fp", back.fingerprint);
    }

    @Test
    @DisplayName("a real PriceCore survey (81 chunks per dimension) prices ores by rarity and dimension")
    void realSurvey() throws Exception {
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile("survey", ".json");
        try (java.io.InputStream in = getClass().getResourceAsStream("/pricing/vanilla-survey.json")) {
            java.nio.file.Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Graph.Survey survey;
        try (java.io.Reader r = java.nio.file.Files.newBufferedReader(tmp)) {
            survey = Graph.parseSurvey(com.google.gson.JsonParser.parseReader(r).getAsJsonObject());
        }
        java.nio.file.Files.deleteIfExists(tmp);
        assertEquals(81, survey.dimensions().get("minecraft:overworld").chunks());

        Graph base = Fixtures.vanilla();
        Graph g = Graph.parse(rebuild(base), survey);
        Map<String, Double> ores = new BaseValues(g, Fixtures.defaults(), 1).worldgenOreValues();
        // Every surveyed vanilla ore gets a value; nether ores carry the nether multiplier.
        assertTrue(ores.get("minecraft:nether_quartz_ore") > 0);
        assertTrue(ores.get("minecraft:nether_gold_ore") > ores.get("minecraft:nether_quartz_ore"),
                "nether gold (3217 blocks) is rarer than quartz (10154): " + ores);
        assertTrue(!ores.containsKey("minecraft:ancient_debris"), "seeded items keep their seed");
    }

    /** The graph's JSON again (Graph keeps no tree), via a minimal re-serialization of what BaseValues reads. */
    private static com.google.gson.JsonObject rebuild(Graph g) {
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        root.addProperty("schema", 1);
        com.google.gson.JsonArray items = new com.google.gson.JsonArray();
        for (Graph.Item it : g.items.values()) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("id", it.id());
            if (it.block() != null) o.addProperty("block", it.block());
            items.add(o);
        }
        root.add("items", items);
        com.google.gson.JsonArray ores = new com.google.gson.JsonArray();
        g.oreBlocks.forEach(ores::add);
        root.add("ore_blocks", ores);
        return root;
    }

    @Test
    @DisplayName("old hand-made prices are kept exactly, and exploitable sells are capped")
    void legacyPricesAndSellCap() {
        Graph g = new G().items("minecraft:cobblestone", "minecraft:gravel", "minecraft:iron_ingot")
                .raw("create:milling", "{\"ingredients\":[{\"item\":\"minecraft:cobblestone\"}],\"results\":[{\"id\":\"minecraft:gravel\"}]}")
                .build();
        PricingConfig c = config(Map.of());
        Map<String, double[]> legacy = Map.of("minecraft:cobblestone", new double[]{0.68, 0.1},
                "minecraft:gravel", new double[]{3, 2.0}, "minecraft:iron_ingot", new double[]{5, 1.5},
                "minecraft:creeper_head", new double[]{-1, 150});
        g = new G().items("minecraft:cobblestone", "minecraft:gravel", "minecraft:iron_ingot", "minecraft:creeper_head")
                .raw("create:milling", "{\"ingredients\":[{\"item\":\"minecraft:cobblestone\"}],\"results\":[{\"id\":\"minecraft:gravel\"}]}")
                .build();
        c = config(Map.of("seeds.yml", "items: {minecraft:creeper_head: 200}"));
        var o = PricingEngine.run(g, c, null, legacy, "fp", Instant.EPOCH);
        assertEquals(5.0, o.table().get("minecraft:iron_ingot").buy());
        assertEquals(1.5, o.table().get("minecraft:iron_ingot").sell());
        assertEquals(0.68, o.table().get("minecraft:cobblestone").buy());
        // Milling 0.68 of cobblestone into gravel the shop buys at 2.00 was an exploit: capped below 0.68.
        assertTrue(o.table().get("minecraft:gravel").sell() < 0.68, o.table().get("minecraft:gravel").toString());
        assertEquals(3.0, o.table().get("minecraft:gravel").buy(), "buy prices are never changed");
        assertTrue(o.table().get("minecraft:gravel").flags().contains("sell-capped"));
        assertTrue(!o.report().hasCritical(), o.report().findings.toString());
        // The old shop only bought creeper heads; it still doesn't sell them.
        assertEquals(-1.0, o.table().get("minecraft:creeper_head").buy());
        assertEquals(150.0, o.table().get("minecraft:creeper_head").sell());
    }

    @Test
    @DisplayName("overrides are never capped: the validator blocks them instead")
    void overridesNotCapped() {
        Graph g = new G().items("a:x", "a:y").crafting("minecraft:crafting", "a:y", 1, "a:x").build();
        PricingConfig c = config(Map.of("seeds.yml", "items: {a:x: 1}", "overrides.yml", "items: {a:y: 100}"));
        var o = PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
        assertTrue(o.report().hasCritical());
        assertTrue(!o.table().get("a:y").flags().contains("sell-capped"));
    }
}
