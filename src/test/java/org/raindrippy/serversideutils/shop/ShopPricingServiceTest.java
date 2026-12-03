package org.raindrippy.serversideutils.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.raindrippy.serversideutils.pricing.PricingConfig;

/** End to end: graph on disk -> recompute -> prices.json/report -> the shop's sections. */
class ShopPricingServiceTest {
    @TempDir
    Path tmp;
    private ServerMock server;
    private PluginMock plugin;
    private ShopPricingService service;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("ServerSideUtils");
        Path graph = tmp.resolve("graph.json.gz");
        try (InputStream in = getClass().getResourceAsStream("/pricing/vanilla-graph.json.gz")) {
            Files.copy(in, graph, StandardCopyOption.REPLACE_EXISTING);
        }
        Path dir = plugin.getDataFolder().toPath().resolve("pricing");
        Files.createDirectories(dir);
        for (String f : PricingConfig.FILES) {
            try (InputStream in = getClass().getResourceAsStream("/pricing/" + f)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (f.equals("pricing.yml")) {
                    text = text.replace("graph_path: pricecore/graph.json.gz", "graph_path: " + graph.toAbsolutePath());
                }
                Files.writeString(dir.resolve(f), text);
            }
        }
        service = new ShopPricingService(plugin);
        service.start();
    }

    @AfterEach
    void tearDown() {
        service.stop();
        MockBukkit.unmock();
    }

    private void settle() throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            server.getScheduler().waitAsyncTasksFinished();
            server.getScheduler().performTicks(2);
            if (!service.working()) break;
            Thread.sleep(10);
        }
        server.getScheduler().waitAsyncTasksFinished();
        server.getScheduler().performTicks(2);
    }

    @Test
    @DisplayName("recompute prices the graph, writes the report and lays out the shop, vanilla first")
    void recomputeAndPublish() throws Exception {
        service.recompute(true, false, null);
        settle();
        Path dir = service.dataDir();
        assertTrue(Files.exists(dir.resolve("prices.json")));
        assertTrue(Files.readString(dir.resolve("report.txt")).contains("Coverage per mod"));
        assertNotNull(service.table());
        assertEquals(12.0, service.table().get("minecraft:iron_ingot").value());
        assertTrue(service.shopSections().size() > 1);
        assertTrue(service.shopSections().get(0).name().startsWith("minecraft"));

        List<String> why = service.why("minecraft:hopper");
        assertTrue(why.get(0).contains("via minecraft:hopper"));
        assertEquals("minecraft:iron_ingot", service.idFor(org.bukkit.Material.IRON_INGOT));
    }

    @Test
    @DisplayName("an unchanged pack reuses the published table")
    void fingerprintCache() throws Exception {
        service.recompute(true, false, null);
        settle();
        String fp = service.table().fingerprint;
        String generated = service.table().generatedAt;
        service.recompute(false, false, null);
        settle();
        assertEquals(fp, service.table().fingerprint);
        assertEquals(generated, service.table().generatedAt);
    }

    @Test
    @DisplayName("/mprice set writes overrides.yml and republishes at the new price")
    void override() throws Exception {
        service.recompute(true, false, null);
        settle();
        service.setOverride("minecraft:iron_ingot", 20.0, null);
        settle();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(service.dataDir().resolve("overrides.yml").toFile());
        y.options().pathSeparator('/');
        assertEquals(20.0, y.getDouble("items/minecraft:iron_ingot"));
        assertEquals(20.0, service.table().get("minecraft:iron_ingot").value());
        // Hopper (5 iron) follows the override.
        assertTrue(service.table().get("minecraft:hopper").value() > 100);
    }

    @Test
    @DisplayName("critical findings block publishing until forced")
    void blockedByValidator() throws Exception {
        // Overrides are the admin's word and never capped: a 50-coin stick made from cheap planks is an
        // exploit the validator must block.
        Files.writeString(service.dataDir().resolve("overrides.yml"), "items:\n  minecraft:stick: 50\n");
        service.recompute(true, false, null);
        settle();
        assertTrue(service.report().hasCritical());
        assertTrue(service.table() == null);
        assertNotNull(service.pending());
        service.publishPending(true, null);
        settle();
        assertNotNull(service.table());
    }
}
