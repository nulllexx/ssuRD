package org.raindrippy.serversideutils.shop;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.raindrippy.serversideutils.pricing.Graph;
import org.raindrippy.serversideutils.pricing.PriceTable;
import org.raindrippy.serversideutils.pricing.PricingConfig;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Shop sections from a price table, and the optional legacy-prices.yml. */
class ShopLayoutTest {
    @TempDir
    Path tmp;
    private final PricingConfig config = new PricingConfig();

    private static Graph graph(String... ids) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        JsonArray mods = new JsonArray();
        for (String[] m : new String[][]{{"create", "Create"}, {"mekanism", "Mekanism"}, {"minecraft", "Minecraft"}}) {
            JsonObject o = new JsonObject();
            o.addProperty("id", m[0]);
            o.addProperty("name", m[1]);
            o.addProperty("version", "1");
            mods.add(o);
        }
        root.add("mods", mods);
        JsonArray items = new JsonArray();
        for (String id : ids) {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("name", id);
            JsonArray tabs = new JsonArray();
            tabs.add(id.startsWith("create:k") ? "create:kinetics" : "create:base");
            o.add("tabs", tabs);
            items.add(o);
        }
        root.add("items", items);
        JsonArray tabs = new JsonArray();
        for (String[] t : new String[][]{{"create:base", "Building Blocks", "create:cogwheel"}, {"create:kinetics", "Kinetics", "create:k0"}}) {
            JsonObject o = new JsonObject();
            o.addProperty("id", t[0]);
            o.addProperty("name", t[1]);
            o.addProperty("icon", t[2]);
            o.add("items", new JsonArray());
            tabs.add(o);
        }
        root.add("tabs", tabs);
        return Graph.parse(root, null);
    }

    private static PriceTable table(String... ids) {
        Map<String, PriceTable.Entry> m = new LinkedHashMap<>();
        for (String id : ids) m.put(id, new PriceTable.Entry(id, id, 10, 11, 4, "processed", "seed", true, null, List.of()));
        return new PriceTable("fp", "now", m, Map.of());
    }

    private static Map<String, String> materials(String... ids) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String id : ids) m.put(id, MaterialResolver.flatName(id));
        return m;
    }

    @Test
    @DisplayName("one section per mod, vanilla first, icon from the mod's creative tab")
    void sectionsPerMod() {
        String[] ids = {"create:cogwheel", "create:shaft", "mekanism:steel_casing", "minecraft:stone"};
        List<ShopLayout.Section> s = ShopLayout.sections(table(ids), graph(ids), materials(ids), config);
        assertEquals(List.of("minecraft", "create", "mekanism"), s.stream().map(ShopLayout.Section::name).toList());
        assertEquals("CREATE_COGWHEEL", s.get(1).icon());
        assertEquals(2, s.get(1).items().size());
    }

    @Test
    @DisplayName("big mods are split by creative tab")
    void splitByTab() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) ids.add("create:k" + i);
        for (int i = 0; i < 50; i++) ids.add("create:b" + i);
        String[] arr = ids.toArray(String[]::new);
        List<ShopLayout.Section> s = ShopLayout.sections(table(arr), graph(arr), materials(arr), config);
        assertEquals(List.of("create__base", "create__kinetics"), s.stream().map(ShopLayout.Section::name).toList());
        assertEquals("Create - Kinetics", s.get(1).title());
        assertEquals(50, s.get(1).items().size());
    }

    @Test
    @DisplayName("legacy-prices.yml: buy/sell per item, -1 kept; a missing file means none")
    void legacyFile() throws IOException {
        Path file = tmp.resolve(LegacyPrices.FILE);
        assertEquals(0, LegacyPrices.read(file).size());
        Files.writeString(file, "items:\n  minecraft:iron_ingot: {buy: 5.0, sell: 1.5}\n  minecraft:creeper_head: {buy: -1, sell: 150}\n");
        Map<String, double[]> back = LegacyPrices.read(file);
        assertArrayEquals(new double[]{5, 1.5}, back.get("minecraft:iron_ingot"));
        assertArrayEquals(new double[]{-1, 150}, back.get("minecraft:creeper_head"));
        assertNull(back.get("minecraft:stone"));
    }
}
