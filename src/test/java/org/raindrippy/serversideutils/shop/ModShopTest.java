package org.raindrippy.serversideutils.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.raindrippy.serversideutils.pricing.PriceTable;
import org.raindrippy.serversideutils.pricing.PricingConfig;

/** The shop GUI: browsing, buying, selling and the sell commands, against the priced vanilla graph. */
class ModShopTest {
    @TempDir
    Path tmp;
    private ServerMock server;
    private PluginMock plugin;
    private ShopPricingService service;
    private ModShop shop;
    private PlayerMock player;
    private final double[] balance = {1000};
    /** The admin panel's economy toggle. */
    private final boolean[] economyOn = {true};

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
                    text = text.replace("graph_path: pricecore/graph.json.gz", "graph_path: " + graph.toAbsolutePath())
                            .replace("publish_vanilla: false", "publish_vanilla: true");
                }
                Files.writeString(dir.resolve(f), text);
            }
        }
        service = new ShopPricingService(plugin);
        service.start();
        service.recompute(true, false, null);
        settle();

        Economy econ = mock(Economy.class);
        when(econ.getName()).thenReturn("TestEconomy");
        when(econ.getBalance(any(OfflinePlayer.class))).thenAnswer(i -> balance[0]);
        when(econ.format(anyDouble())).thenAnswer(i -> String.format("$%.2f", (double) i.getArgument(0)));
        when(econ.withdrawPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(i -> {
            double amount = i.getArgument(1);
            if (amount > balance[0]) return new EconomyResponse(0, balance[0], EconomyResponse.ResponseType.FAILURE, "poor");
            balance[0] -= amount;
            return new EconomyResponse(amount, balance[0], EconomyResponse.ResponseType.SUCCESS, null);
        });
        when(econ.depositPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(i -> {
            balance[0] += (double) i.getArgument(1);
            return new EconomyResponse(i.getArgument(1), balance[0], EconomyResponse.ResponseType.SUCCESS, null);
        });
        shop = new ModShop(plugin, service, econ, () -> economyOn[0]);
        server.getPluginManager().registerEvents(shop, plugin);
        player = server.addPlayer();
        // plugin.yml grants these to everyone on a real server.
        player.addAttachment(plugin, "serversideutils.modshop", true);
        player.addAttachment(plugin, "serversideutils.sell", true);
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

    @AfterEach
    void tearDown() {
        service.stop();
        MockBukkit.unmock();
    }

    /** Opens the section that lists {@code id} and returns its view and the item's slot. */
    private int[] locate(String id) {
        List<ShopLayout.Section> sections = service.shopSections();
        for (int s = 0; s < sections.size(); s++) {
            List<ShopLayout.Item> items = sections.get(s).items();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).id().equals(id)) {
                    shop.openSection(player, s, i / ModShop.PER_PAGE);
                    return new int[]{s, i % ModShop.PER_PAGE};
                }
            }
        }
        throw new AssertionError(id + " not listed");
    }

    private ModShop.View view() {
        return assertInstanceOf(ModShop.View.class, player.getOpenInventory().getTopInventory().getHolder());
    }

    /** What the player has open, or null (MockBukkit has no top inventory when nothing is open). */
    private Object openHolder() {
        Inventory top = player.getOpenInventory().getTopInventory();
        return top == null ? null : top.getHolder();
    }

    private int count(Material m) {
        int n = 0;
        for (ItemStack s : player.getInventory().getStorageContents()) if (s != null && s.getType() == m) n += s.getAmount();
        return n;
    }

    @Test
    @DisplayName("the hub lists one tile per section; clicking one opens it")
    void hub() throws Exception {
        shop.openHub(player, 0);
        ModShop.View hub = view();
        assertEquals(-1, hub.section);
        assertTrue(hub.getInventory().getItem(0).getItemMeta().getDisplayName().contains(service.shopSections().get(0).title()));
        shop.handle(player, hub, 0, ClickType.LEFT);
        assertEquals(0, view().section);
    }

    @Test
    @DisplayName("left click buys one at the listed price; shift-left buys a stack")
    void buy() throws Exception {
        PriceTable.Entry iron = service.table().get("minecraft:iron_ingot");
        int[] at = locate("minecraft:iron_ingot");
        assertTrue(String.join("\n", view().getInventory().getItem(at[1]).getItemMeta().getLore()).contains("Buy:"));
        shop.handle(player, view(), at[1], ClickType.LEFT);
        assertEquals(1, count(Material.IRON_INGOT));
        assertEquals(1000 - iron.buy(), balance[0], 1e-6);
        shop.handle(player, view(), at[1], ClickType.SHIFT_LEFT);
        assertEquals(65, count(Material.IRON_INGOT));
    }

    @Test
    @DisplayName("buying stops at what fits and what you can afford")
    void buyLimits() throws Exception {
        balance[0] = service.table().get("minecraft:iron_ingot").buy() * 3.5;
        int[] at = locate("minecraft:iron_ingot");
        shop.handle(player, view(), at[1], ClickType.SHIFT_LEFT);
        assertEquals(3, count(Material.IRON_INGOT));

        balance[0] = 1_000_000;
        for (int i = 0; i < 36; i++) player.getInventory().setItem(i, new ItemStack(Material.DIRT, 64));
        double before = balance[0];
        shop.handle(player, view(), at[1], ClickType.LEFT);
        assertEquals(0, count(Material.IRON_INGOT), "nothing added to a full inventory (the dirt replaced the 3 bought)");
        assertEquals(before, balance[0], 1e-9, "a full inventory is never charged");
    }

    @Test
    @DisplayName("selling takes plain stacks only and leaves damaged copies")
    void sellPlainOnly() throws Exception {
        PriceTable.Entry pick = service.table().get("minecraft:iron_pickaxe");
        player.getInventory().addItem(new ItemStack(Material.IRON_PICKAXE), new ItemStack(Material.IRON_PICKAXE));
        ItemStack damaged = new ItemStack(Material.IRON_PICKAXE);
        ItemMeta m = damaged.getItemMeta();
        ((Damageable) m).setDamage(100);
        damaged.setItemMeta(m);
        player.getInventory().addItem(damaged);

        int[] at = locate("minecraft:iron_pickaxe");
        shop.handle(player, view(), at[1], ClickType.SHIFT_RIGHT);
        assertEquals(1, count(Material.IRON_PICKAXE), "the damaged one stays");
        assertEquals(1000 + 2 * pick.sell(), balance[0], 1e-6);
        // Only the damaged one left: refused.
        shop.handle(player, view(), at[1], ClickType.RIGHT);
        assertEquals(1, count(Material.IRON_PICKAXE));
    }

    @Test
    @DisplayName("nothing can be taken out of or put into the shop by hand")
    void clicksCancelled() throws Exception {
        locate("minecraft:iron_ingot");
        Inventory top = player.getOpenInventory().getTopInventory();
        InventoryClickEvent e = new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER, 0,
                ClickType.LEFT, InventoryAction.PICKUP_ALL);
        server.getPluginManager().callEvent(e);
        assertTrue(e.isCancelled());
        assertTrue(top.getItem(0) != null);
    }

    @Test
    @DisplayName("transactions feed the market: heavy selling lowers the shown price")
    void market() throws Exception {
        player.getInventory().addItem(new ItemStack(Material.IRON_INGOT, 64), new ItemStack(Material.IRON_INGOT, 64));
        int[] at = locate("minecraft:iron_ingot");
        double before = service.marketMultiplier("minecraft:iron_ingot", System.currentTimeMillis());
        shop.handle(player, view(), at[1], ClickType.SHIFT_RIGHT);
        assertFalse(service.marketMultiplier("minecraft:iron_ingot", System.currentTimeMillis()) >= before);
    }

    @Test
    @DisplayName("selftest passes for every listed item")
    void selfTest() throws Exception {
        List<String> lines = shop.selfTest();
        assertTrue(lines.get(1).equals("No failures."), String.join("\n", lines));
    }

    // ---- single shop: /shop takeover, sell commands, legacy prices ----

    private PlayerCommandPreprocessEvent command(String line) {
        PlayerCommandPreprocessEvent e = new PlayerCommandPreprocessEvent(player, line);
        server.getPluginManager().callEvent(e);
        return e;
    }

    @Test
    @DisplayName("/shop and /market open our shop even if another plugin owns the label; vanilla comes first")
    void shopTakeover() throws Exception {
        assertTrue(command("/shop").isCancelled());
        assertEquals(-1, view().section);
        assertTrue(view().getInventory().getItem(0).getItemMeta().getDisplayName().contains("Minecraft"));
        player.closeInventory();
        assertTrue(command("/market").isCancelled());
        assertFalse(command("/spawn").isCancelled(), "other commands are left alone");
    }

    @Test
    @DisplayName("a command another listener cancelled (auth freeze) is not answered")
    void respectsFreeze() throws Exception {
        PlayerCommandPreprocessEvent e = new PlayerCommandPreprocessEvent(player, "/shop");
        e.setCancelled(true);
        server.getPluginManager().callEvent(e);
        Inventory top = player.getOpenInventory().getTopInventory();
        assertFalse(top != null && top.getHolder() instanceof ModShop.View, "the shop must not open");
    }

    @Test
    @DisplayName("/sellall sells the main inventory but keeps the hotbar")
    void sellAll() throws Exception {
        double sell = service.table().get("minecraft:iron_ingot").sell();
        player.getInventory().setItem(0, new ItemStack(Material.IRON_INGOT, 10));  // hotbar
        player.getInventory().setItem(10, new ItemStack(Material.IRON_INGOT, 5));
        player.getInventory().setItem(11, new ItemStack(Material.COMMAND_BLOCK));  // never listed
        assertTrue(command("/sellall").isCancelled());
        assertEquals(10, count(Material.IRON_INGOT));
        assertEquals(1, count(Material.COMMAND_BLOCK));
        assertEquals(1000 + 5 * sell, balance[0], 1e-6);
    }

    @Test
    @DisplayName("/sellhand sells the held stack, plain items only")
    void sellHand() throws Exception {
        player.getInventory().setItemInMainHand(new ItemStack(Material.IRON_INGOT, 3));
        command("/sellhand");
        assertEquals(0, count(Material.IRON_INGOT));
        ItemStack damaged = new ItemStack(Material.IRON_PICKAXE);
        ItemMeta m = damaged.getItemMeta();
        ((Damageable) m).setDamage(10);
        damaged.setItemMeta(m);
        player.getInventory().setItemInMainHand(damaged);
        double before = balance[0];
        command("/sellhand");
        assertEquals(1, count(Material.IRON_PICKAXE));
        assertEquals(before, balance[0], 1e-9);
    }

    @Test
    @DisplayName("/sellgui sells what it can when closed and hands back the rest")
    void sellBox() throws Exception {
        command("/sellgui");
        Inventory box = player.getOpenInventory().getTopInventory();
        assertInstanceOf(ModShop.SellBox.class, box.getHolder());
        box.addItem(new ItemStack(Material.IRON_INGOT, 4), new ItemStack(Material.COMMAND_BLOCK));
        server.getPluginManager().callEvent(new InventoryCloseEvent(player.getOpenInventory()));
        assertEquals(0, count(Material.IRON_INGOT));
        assertEquals(1, count(Material.COMMAND_BLOCK), "returned");
        assertEquals(1000 + 4 * service.table().get("minecraft:iron_ingot").sell(), balance[0], 1e-6);
    }

    @Test
    @DisplayName("with the economy off, the shop and every sell command are closed and move nothing")
    void economyOff() throws Exception {
        economyOn[0] = false;
        player.getInventory().setItem(10, new ItemStack(Material.IRON_INGOT, 5));
        player.getInventory().setItemInMainHand(new ItemStack(Material.IRON_INGOT, 3));
        for (String line : new String[]{"/shop", "/market", "/sellall", "/sellhand", "/sellgui"}) {
            assertTrue(command(line).isCancelled(), line + " is still answered by the shop");
            assertTrue(player.nextMessage().contains("turned off"), line);
            assertFalse(openHolder() instanceof ModShop.View, line);
            assertFalse(openHolder() instanceof ModShop.SellBox, line);
        }
        assertEquals(8, count(Material.IRON_INGOT), "nothing sold");
        assertEquals(1000, balance[0], 1e-9);
    }

    @Test
    @DisplayName("turning the economy off closes open shops, refuses clicks, and hands a sell box back")
    void economyTurnedOffWhileOpen() throws Exception {
        int[] at = locate("minecraft:iron_ingot");
        ModShop.View open = view();
        economyOn[0] = false;
        shop.handle(player, open, at[1], ClickType.LEFT);
        assertEquals(0, count(Material.IRON_INGOT), "a click after the switch buys nothing");
        assertEquals(1000, balance[0], 1e-9);
        assertTrue(player.nextMessage().contains("turned off"));

        economyOn[0] = true;
        command("/sellgui");
        Inventory box = player.getOpenInventory().getTopInventory();
        box.addItem(new ItemStack(Material.IRON_INGOT, 4));
        economyOn[0] = false;
        shop.closeAll();
        assertFalse(openHolder() instanceof ModShop.SellBox, "closed");
        assertEquals(4, count(Material.IRON_INGOT), "handed back, not sold");
        assertEquals(1000, balance[0], 1e-9);
    }

    @Test
    @DisplayName("prices in legacy-prices.yml are kept exactly; without the file everything is computed")
    void legacyPrices() throws Exception {
        PriceTable.Entry computed = service.table().get("minecraft:iron_ingot");
        assertTrue(computed.buy() != 7.0);
        Path legacy = service.dataDir().resolve("legacy-prices.yml");
        Files.writeString(legacy, "items:\n  minecraft:iron_ingot: {buy: 7.0, sell: 2.0}\n");
        service.recompute(true, false, null);
        settle();
        PriceTable.Entry iron = service.table().get("minecraft:iron_ingot");
        assertEquals(7.0, iron.buy());
        assertEquals(2.0, iron.sell());

        Files.delete(legacy);
        service.recompute(true, false, null);
        settle();
        assertEquals(computed.buy(), service.table().get("minecraft:iron_ingot").buy());
    }
}
