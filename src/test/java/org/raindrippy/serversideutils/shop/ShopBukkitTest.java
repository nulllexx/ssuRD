package org.raindrippy.serversideutils.shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Pattern;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

/** Material resolution and the sell guard, on MockBukkit item stacks. */
class ShopBukkitTest {
    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    @DisplayName("ids resolve by namespaced key; unknown ids are reported, not guessed")
    void resolveVanilla() {
        var r = MaterialResolver.resolve(List.of("minecraft:iron_ingot", "minecraft:not_a_thing"));
        assertEquals(Material.IRON_INGOT, r.byId().get("minecraft:iron_ingot"));
        assertEquals("minecraft:iron_ingot", r.byMaterial().get(Material.IRON_INGOT));
        assertTrue(r.failures().get("minecraft:not_a_thing").contains("NOT_A_THING"));
    }

    @Test
    @DisplayName("Arclight naming, and ids that flatten to the same enum name are both refused")
    void flatNamesAndCollisions() {
        assertEquals("CREATE_COGWHEEL", MaterialResolver.flatName("create:cogwheel"));
        assertEquals("IRON_INGOT", MaterialResolver.flatName("minecraft:iron_ingot"));
        assertEquals("A_MOD_ITEM_1", MaterialResolver.flatName("a-mod:item.1"));
        var r = MaterialResolver.resolve(List.of("a_b:c", "a:b_c"));
        assertTrue(r.failures().get("a_b:c").contains("collision"));
        assertTrue(r.failures().get("a:b_c").contains("collision"));
    }

    @Test
    @DisplayName("sell guard: only pristine stacks sell")
    void sellGuard() {
        assertNull(SellGuard.reject(new ItemStack(Material.IRON_PICKAXE), "minecraft:iron_pickaxe", List.of()));

        ItemStack damaged = new ItemStack(Material.IRON_PICKAXE);
        ItemMeta m = damaged.getItemMeta();
        ((Damageable) m).setDamage(10);
        damaged.setItemMeta(m);
        assertEquals("it is damaged", SellGuard.reject(damaged, "minecraft:iron_pickaxe", List.of()));

        ItemStack enchanted = new ItemStack(Material.IRON_PICKAXE);
        enchanted.addUnsafeEnchantment(Enchantment.EFFICIENCY, 1);
        assertEquals("it is enchanted", SellGuard.reject(enchanted, "minecraft:iron_pickaxe", List.of()));

        ItemStack named = new ItemStack(Material.DIAMOND);
        ItemMeta nm = named.getItemMeta();
        nm.setDisplayName("Shiny");
        named.setItemMeta(nm);
        assertEquals("it has a custom name", SellGuard.reject(named, "minecraft:diamond", List.of()));
    }

    @Test
    @DisplayName("sell guard: allow_meta lets data-carrying ids through, but never damage")
    void allowMeta() {
        ItemStack lore = new ItemStack(Material.DIAMOND);
        ItemMeta m = lore.getItemMeta();
        m.setLore(List.of("charged"));
        lore.setItemMeta(m);
        List<Pattern> allow = List.of(Pattern.compile("minecraft:diamond"));
        assertTrue(SellGuard.reject(lore, "minecraft:diamond", List.of()).contains("extra data"));
        assertNull(SellGuard.reject(lore, "minecraft:diamond", allow));
    }
}
