package org.raindrippy.serversideutils.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.raindrippy.serversideutils.pricing.Recipes.Kind;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;

/**
 * Recipe shapes of the big tech mods, as their 1.21.1 codecs serialize them, through the adapters
 * and the generic reader -- and then priced.
 */
class ModdedRecipeTest {

    private static Norm only(Graph g, PricingConfig c) {
        RecipeNormalizer.Result r = new RecipeNormalizer(g, c).normalize(g.recipes.get(0));
        assertNotNull(r.norm(), "not parsed: " + r.skip());
        return r.norm();
    }

    private static double amount(Norm n, String key) {
        return n.outputs().stream().filter(o -> o.key().equals(key)).mapToDouble(Output::amount).sum();
    }

    @Test
    @DisplayName("Create crushing: chance outputs become expected amounts, extras are byproducts")
    void createCrushing() {
        Graph g = new G().items("minecraft:iron_ore", "create:crushed_raw_iron", "create:experience_nugget")
                .raw("create:crushing", """
                        {"type":"create:crushing","ingredients":[{"item":"minecraft:iron_ore"}],"processing_time":250,
                         "results":[{"id":"create:crushed_raw_iron"},{"chance":0.75,"id":"create:crushed_raw_iron"},
                                    {"chance":0.75,"id":"create:experience_nugget"}]}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals("create:crushed_raw_iron", n.primary().key());
        assertEquals(1.75, n.primary().amount(), 1e-9);
        assertTrue(n.outputs().stream().anyMatch(o -> o.key().equals("create:experience_nugget") && o.byproduct()));
        assertTrue(n.machine());
    }

    @Test
    @DisplayName("Create sequenced assembly: per-loop step inputs, transitional item skipped, weights normalized")
    void createSequencedAssembly() {
        Graph g = new G().items("create:golden_sheet", "create:cogwheel", "create:large_cogwheel", "minecraft:iron_nugget",
                        "create:precision_mechanism", "create:andesite_alloy", "create:incomplete_precision_mechanism")
                .tag("c:nuggets/iron", "minecraft:iron_nugget")
                .raw("create:sequenced_assembly", """
                        {"type":"create:sequenced_assembly","ingredient":{"item":"create:golden_sheet"},"loops":5,
                         "results":[{"chance":120.0,"id":"create:precision_mechanism"},{"chance":8.0,"id":"create:golden_sheet"},
                                    {"chance":8.0,"id":"create:andesite_alloy"}],
                         "sequence":[
                           {"type":"create:deploying","ingredients":[{"item":"create:incomplete_precision_mechanism"},{"item":"create:cogwheel"}],
                            "results":[{"id":"create:incomplete_precision_mechanism"}]},
                           {"type":"create:deploying","ingredients":[{"item":"create:incomplete_precision_mechanism"},{"item":"create:large_cogwheel"}],
                            "results":[{"id":"create:incomplete_precision_mechanism"}]},
                           {"type":"create:deploying","ingredients":[{"item":"create:incomplete_precision_mechanism"},{"tag":"c:nuggets/iron"}],
                            "results":[{"id":"create:incomplete_precision_mechanism"}]}],
                         "transitional_item":{"id":"create:incomplete_precision_mechanism"}}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals("create:precision_mechanism", n.primary().key());
        assertEquals(120.0 / 136, n.primary().amount(), 1e-9);
        assertEquals(4, n.inputs().size()); // sheet + 3 step items, no transitional item
        assertTrue(n.inputs().stream().noneMatch(i -> i.alternatives().contains("create:incomplete_precision_mechanism")));
        assertEquals(5.0, n.inputs().stream().filter(i -> i.alternatives().contains("create:cogwheel")).findFirst().orElseThrow().amount());
    }

    @Test
    @DisplayName("Create deploying with keep_held_item: the held item is not consumed")
    void createDeployingKeepsHeldItem() {
        Graph g = new G().items("create:andesite_casing", "minecraft:stripped_oak_log", "create:andesite_alloy")
                .raw("create:item_application", """
                        {"type":"create:item_application","ingredients":[{"item":"minecraft:stripped_oak_log"},
                         {"item":"create:andesite_alloy"}],"keep_held_item":false,"results":[{"id":"create:andesite_casing"}]}""")
                .build();
        assertEquals(2, only(g, new PricingConfig()).inputs().size());
        Graph kept = new G().items("create:andesite_casing", "minecraft:stripped_oak_log", "create:wrench")
                .raw("create:deploying", """
                        {"type":"create:deploying","ingredients":[{"item":"minecraft:stripped_oak_log"},{"item":"create:wrench"}],
                         "keep_held_item":true,"results":[{"id":"create:andesite_casing"}]}""").build();
        Norm n = only(kept, new PricingConfig());
        assertEquals(1, n.inputs().size());
        assertEquals("minecraft:stripped_oak_log", n.inputs().get(0).alternatives().get(0));
    }

    @Test
    @DisplayName("Create mixing with a NeoForge sized fluid ingredient by tag")
    void createMixingFluidTag() {
        Graph g = new G().items("minecraft:sugar", "create:bar_of_chocolate", "create:chocolate_bucket", "minecraft:bucket")
                .fluid("create:chocolate", "create:chocolate_bucket").fluidTag("c:chocolate", "create:chocolate")
                .fluid("minecraft:milk", null).fluidTag("c:milk", "minecraft:milk")
                .raw("create:mixing", """
                        {"type":"create:mixing","heat_requirement":"heated","ingredients":[{"item":"minecraft:sugar"},
                         {"amount":250,"tag":"c:milk"}],"results":[{"amount":250,"id":"create:chocolate"}]}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals(Kind.FLUID, n.inputs().get(1).kind());
        assertEquals("fluid:minecraft:milk", n.inputs().get(1).alternatives().get(0));
        assertEquals(250, n.inputs().get(1).amount());
        assertEquals(Kind.FLUID, n.primary().kind());
        assertEquals("fluid:create:chocolate", n.primary().key());
    }

    @Test
    @DisplayName("Mekanism enriching: sized tag input and count output")
    void mekanismEnriching() {
        Graph g = new G().items("mekanism:osmium_ore", "mekanism:dust_osmium").tag("c:ores/osmium", "mekanism:osmium_ore")
                .raw("mekanism:enriching", """
                        {"type":"mekanism:enriching","input":{"count":1,"tag":"c:ores/osmium"},
                         "output":{"count":2,"id":"mekanism:dust_osmium"}}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals(2, n.primary().amount());
        assertEquals("mekanism:osmium_ore", n.inputs().get(0).alternatives().get(0));
    }

    @Test
    @DisplayName("Mekanism sawmill: secondary output with secondary_chance")
    void mekanismSawmill() {
        Graph g = new G().items("minecraft:oak_log", "minecraft:oak_planks", "mekanism:sawdust")
                .raw("mekanism:sawing", """
                        {"type":"mekanism:sawing","input":{"count":1,"item":"minecraft:oak_log"},
                         "main_output":{"count":6,"id":"minecraft:oak_planks"},
                         "secondary_output":{"count":1,"id":"mekanism:sawdust"},"secondary_chance":0.25}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals(6, n.primary().amount());
        assertEquals(0.25, amount(n, "mekanism:sawdust"), 1e-9);
        assertTrue(n.outputs().get(1).byproduct());
    }

    @Test
    @DisplayName("chemical inputs make a recipe unpriceable unless the resource is seeded")
    void mekanismChemicals() {
        G b = new G().items("mekanism:ingot_osmium", "mekanism:alloy_reinforced").tag("c:ingots/osmium", "mekanism:ingot_osmium")
                .raw("mekanism:metallurgic_infusing", """
                        {"type":"mekanism:metallurgic_infusing","item_input":{"count":1,"tag":"c:ingots/osmium"},
                         "chemical_input":{"amount":20,"chemical":"mekanism:diamond"},
                         "output":{"count":1,"id":"mekanism:alloy_reinforced"}}""");
        Graph g = b.build();
        PricingConfig plain = G.config("items: {mekanism:ingot_osmium: 10}\n");
        var o = PricingEngine.run(g, plain, null, Map.of(), "fp", Instant.EPOCH);
        assertNull(o.table().get("mekanism:alloy_reinforced"), "a chemical nobody priced must leave it unpriced");

        PricingConfig seeded = G.config("items: {mekanism:ingot_osmium: 10}\nresources: {mekanism:diamond: 1.5}\n");
        o = PricingEngine.run(g, seeded, null, Map.of(), "fp", Instant.EPOCH);
        // (10 + 20 * 1.5) * 1.10 machine labor = 44
        assertEquals(44.0, o.solve().values().get("mekanism:alloy_reinforced"), 1e-9);
    }

    @Test
    @DisplayName("Thermal pulverizer: energy is priced, chance > 1 means extra items")
    void thermalEnergy() {
        Graph g = new G().items("minecraft:raw_iron", "thermal:iron_dust", "minecraft:gravel")
                .raw("thermal:pulverizer", """
                        {"type":"thermal:pulverizer","ingredient":{"item":"minecraft:raw_iron"},
                         "result":[{"item":"thermal:iron_dust","chance":1.25},{"item":"minecraft:gravel","chance":0.2}],
                         "experience":0.2,"energy":4000}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals(4000, n.energyFe());
        assertEquals(1.25, n.primary().amount(), 1e-9);
        PricingConfig c = G.config("items: {minecraft:raw_iron: 12, minecraft:gravel: 1, minecraft:cobblestone: 1}\n");
        var o = PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
        // ((12 + 4000 * 0.0005) * 1.10 - 0.2 * 1 gravel) / 1.25 = 12.16
        assertEquals(12.16, o.solve().values().get("thermal:iron_dust"), 1e-9);
    }

    @Test
    @DisplayName("Immersive Engineering crusher: tag outputs and chance secondaries")
    void ieCrusher() {
        Graph g = new G().items("minecraft:iron_ore", "immersiveengineering:dust_iron", "immersiveengineering:dust_nickel")
                .tag("c:ores/iron", "minecraft:iron_ore").tag("c:dusts/iron", "immersiveengineering:dust_iron")
                .tag("c:dusts/nickel", "immersiveengineering:dust_nickel")
                .raw("immersiveengineering:crusher", """
                        {"type":"immersiveengineering:crusher","energy":3200,"input":{"tag":"c:ores/iron"},
                         "result":{"basePredicate":{"tag":"c:dusts/iron"},"count":2},
                         "secondaries":[{"chance":0.1,"output":{"tag":"c:dusts/nickel"}}]}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals("immersiveengineering:dust_iron", n.primary().key());
        assertEquals(2, n.primary().amount());
        assertEquals(0.1, amount(n, "immersiveengineering:dust_nickel"), 1e-9);
        assertEquals(3200, n.energyFe());
    }

    @Test
    @DisplayName("Farmer's Delight cutting: nested item stack results; the knife is not consumed")
    void farmersDelightCutting() {
        Graph g = new G().items("minecraft:cake", "farmersdelight:cake_slice", "farmersdelight:iron_knife")
                .tag("c:tools/knife", "farmersdelight:iron_knife")
                .raw("farmersdelight:cutting", """
                        {"type":"farmersdelight:cutting","ingredients":[{"item":"minecraft:cake"}],
                         "result":[{"item":{"count":7,"id":"farmersdelight:cake_slice"}}],"tool":{"tag":"c:tools/knife"}}""")
                .build();
        Norm n = only(g, new PricingConfig());
        assertEquals(1, n.inputs().size());
        assertEquals(7, n.primary().amount());
    }

    @Test
    @DisplayName("NeoForge compound ingredients are a union of alternatives")
    void neoforgeCompound() {
        Graph g = new G().items("a:x", "a:y", "a:out")
                .raw("a:press", """
                        {"type":"a:press","input":{"type":"neoforge:compound","children":[{"item":"a:x"},{"item":"a:y"}]},
                         "output":{"id":"a:out"}}""").build();
        Norm n = only(g, new PricingConfig());
        assertEquals(java.util.List.of("a:x", "a:y"), n.inputs().get(0).alternatives());
    }

    @Test
    @DisplayName("shaped modded crafting falls back to the parsed view; unknown shapes are reported per mod")
    void fallbackAndCoverage() {
        Graph g = new G().items("a:x", "a:out", "a:mystery")
                .raw("a:weird_machine", "{\"type\":\"a:weird_machine\",\"blob\":{\"thing\":\"a:x\"},\"product\":\"a:mystery\"}")
                .crafting("create:mechanical_crafting", "a:out", 1, "a:x*4").build();
        PricingConfig c = G.config("items: {a:x: 2}\n");
        var o = PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
        assertNotNull(o.table().get("a:out"));
        assertEquals(8 * 1.05, o.solve().values().get("a:out"), 1e-9); // parsed view, crafting-type labor
        assertNull(o.table().get("a:mystery"));
        Report.Coverage cov = o.report().coverage.get("a");
        assertEquals(1, cov.unparsedTypes.get("a:weird_machine"));
    }

    @Test
    @DisplayName("ore doubling: best-route lets the machine cheapen ingots, baseline-route doesn't")
    void processingPolicy() {
        Graph g = new G().items("minecraft:raw_iron", "minecraft:iron_ingot", "minecraft:coal", "a:iron_dust", "minecraft:cobblestone")
                .crafting("minecraft:smelting", "minecraft:iron_ingot", 1, "minecraft:raw_iron")
                .raw("a:crusher", "{\"input\":{\"item\":\"minecraft:raw_iron\"},\"output\":{\"id\":\"a:iron_dust\",\"count\":2}}")
                .crafting("minecraft:smelting", "minecraft:iron_ingot", 1, "a:iron_dust").build();
        String seeds = "items: {minecraft:raw_iron: 12, minecraft:coal: 6, minecraft:cobblestone: 1}\n";
        var best = PricingEngine.run(g, G.config(seeds), null, Map.of(), "fp", Instant.EPOCH);
        PricingConfig baseline = G.config(seeds);
        baseline.bestRoute = false;
        var base = PricingEngine.run(g, baseline, null, Map.of(), "fp", Instant.EPOCH);
        double plain = (12 + 0.75) * 1.05;
        assertEquals(plain, base.solve().values().get("minecraft:iron_ingot"), 1e-9);
        assertTrue(best.solve().values().get("minecraft:iron_ingot") < plain * 0.6);
    }

    @Test
    @DisplayName("recycling recipes are not routes but are still checked for arbitrage")
    void recyclingBlacklistedButValidated() {
        Graph g = new G().items("a:gadget", "a:gear").item("a:gadget", 64, 0, null, null)
                .crafting("minecraft:crafting", "a:gadget", 1, "a:gear*2")
                .raw("a:recycling", "{\"input\":{\"item\":\"a:gadget\"},\"output\":{\"id\":\"a:gear\",\"count\":10}}").build();
        PricingConfig c = G.config("items: {a:gear: 10}\n");
        var o = PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
        RecipeNormalizer.Result rec = o.recipes().stream().filter(r -> r.recipe().type().equals("a:recycling")).findFirst().orElseThrow();
        assertFalse(rec.routeAllowed());
        // By default the sell cap closes it: gears now sell for less than a tenth of a gadget.
        assertTrue(o.table().get("a:gear").sell() * 10 < o.table().get("a:gadget").buy());
        assertTrue(o.report().findings.stream().anyMatch(f -> f.check().equals("sell-capped") && f.item().equals("a:gear")));
        // ...and with the gear's price pinned by an override, it can't: the validator must block it.
        c = G.config("items: {a:gear: 10}\n");
        c.overrides.put("a:gear", 10.0);
        o = PricingEngine.run(g, c, null, Map.of(), "fp", Instant.EPOCH);
        assertTrue(o.report().findings.stream().anyMatch(f -> f.check().endsWith("arbitrage") && f.detail().contains("a:recycling")),
                "buying a gadget (2 gears, buy 23) and recycling it into 10 gears (sell 3 each) must be flagged: " + o.report().findings);
        assertTrue(o.report().hasCritical());
    }

    // ---- Regressions found on a live Arclight server with Create 6.0.6 + Mekanism 10.7.14 ----

    @Test
    @DisplayName("modded machine recipes flagged isSpecial() (to hide from the recipe book) are still parsed")
    void specialModdedRecipe() {
        G b = new G().items("minecraft:charcoal", "minecraft:black_dye", "minecraft:gray_dye");
        b.raw("create:milling", """
                {"ingredients":[{"item":"minecraft:charcoal"}],"results":[{"id":"minecraft:black_dye"},
                 {"id":"minecraft:gray_dye","count":2,"chance":0.1}],"processing_time":100,"type":"create:milling"}""");
        Graph g = b.build();
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        Graph.Recipe special = new Graph.Recipe(g.recipes.get(0).id(), "create:milling", "create:milling", true,
                java.util.List.of(), null, g.recipes.get(0).raw());
        var r = new RecipeNormalizer(g, new PricingConfig()).normalize(special);
        assertNotNull(r.norm(), "skipped as " + r.skip());
        // Vanilla's dynamic recipes have no output in their JSON and stay skipped.
        Graph.Recipe dye = new Graph.Recipe("minecraft:armor_dye", "minecraft:crafting", "minecraft:crafting_special_armordye",
                true, java.util.List.of(), null, com.google.gson.JsonParser.parseString("{\"category\":\"misc\"}").getAsJsonObject());
        assertEquals(Recipes.Skip.SPECIAL, new RecipeNormalizer(g, new PricingConfig()).normalize(dye).skip());
    }

    @Test
    @DisplayName("Mekanism: chemical outputs ({id, amount}) and chemical-tag inputs price steel through carbon")
    void mekanismChemicalChain() {
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        Graph g = new G().items("minecraft:coal", "minecraft:iron_ingot", "mekanism:ingot_steel", "mekanism:enriched_carbon")
                .tag("c:ingots/iron", "minecraft:iron_ingot")
                .raw("mekanism:chemical_conversion", """
                        {"input":{"item":"minecraft:coal","count":1},"output":{"id":"mekanism:carbon","amount":10},
                         "type":"mekanism:chemical_conversion"}""")
                .raw("mekanism:metallurgic_infusing", """
                        {"item_input":{"tag":"c:ingots/iron","count":1},"chemical_input":{"tag":"mekanism:carbon","amount":10},
                         "output":{"id":"mekanism:ingot_steel","count":1},"per_tick_usage":false,"type":"mekanism:metallurgic_infusing"}""")
                .build();
        g.otherTags.put("mekanism:carbon", java.util.List.of("mekanism:carbon", "mekanism:carbon_dust_equivalent"));
        var o = PricingEngine.run(g, G.config("items: {minecraft:coal: 6, minecraft:iron_ingot: 12}"), null, Map.of(), "fp", Instant.EPOCH);
        // carbon: 6 * 1.1 / 10 = 0.66 per unit; steel: (12 + 10 * 0.66) * 1.1 = 20.46
        assertEquals(0.66, o.solve().values().get("chemical:mekanism:carbon"), 1e-9);
        assertEquals(20.46, o.solve().values().get("mekanism:ingot_steel"), 1e-9);
    }

    @Test
    @DisplayName("NeoForge intersection and difference ingredients use set logic")
    void intersectionAndDifference() {
        Graph g = new G().items("a:red_glass", "a:blue_glass", "a:red_wool", "a:out")
                .tag("a:glass", "a:red_glass", "a:blue_glass").tag("c:dyed/red", "a:red_glass", "a:red_wool")
                .raw("a:extract", """
                        {"input":{"children":[{"tag":"a:glass"},{"tag":"c:dyed/red"}],"type":"neoforge:intersection","count":1},
                         "output":{"id":"a:out"}}""")
                .raw("a:paint", """
                        {"item_input":{"base":{"tag":"a:glass"},"subtracted":{"item":"a:red_glass"},"type":"neoforge:difference","count":1},
                         "output":{"id":"a:out"}}""").build();
        RecipeNormalizer n = new RecipeNormalizer(g, new PricingConfig());
        assertEquals(java.util.List.of("a:red_glass"), n.normalize(g.recipes.get(0)).norm().inputs().get(0).alternatives());
        assertEquals(java.util.List.of("a:blue_glass"), n.normalize(g.recipes.get(1)).norm().inputs().get(0).alternatives());
    }

    @Test
    @DisplayName("an electrolytic separator prices both of its chemical products")
    void separatorPricesBothProducts() {
        Graph g = new G().items("a:dummy").fluid("minecraft:water", null).fluidTag("minecraft:water", "minecraft:water")
                .raw("mekanism:separating", """
                        {"input":{"tag":"minecraft:water","amount":10},"left_chemical_output":{"id":"mekanism:hydrogen","amount":2},
                         "right_chemical_output":{"id":"mekanism:oxygen","amount":1},"type":"mekanism:separating","energy":2000}""")
                .build();
        var o = PricingEngine.run(g, G.config("fluids: {minecraft:water: 0}"), null, Map.of(), "fp", Instant.EPOCH);
        assertNotNull(o.solve().values().get("chemical:mekanism:hydrogen"));
        assertNotNull(o.solve().values().get("chemical:mekanism:oxygen"), "the right-hand product must be a route too");
        assertEquals(1, o.report().coverage.get("mekanism").recipes, "mirrored routes are not counted twice");
    }
}
