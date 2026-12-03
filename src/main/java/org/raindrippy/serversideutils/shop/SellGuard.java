package org.raindrippy.serversideutils.shop;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The shop prices default ("pristine") stacks only. A stack carrying data -- damage, enchantments, a
 * custom name, stored energy, a filled tank, upgrades, inventory contents (backpacks) -- is worth
 * something else, so selling it at the default price is either an exploit (damaged tools) or a loss
 * for the player (a charged battery, a full backpack). The shop leaves such stacks with the player.
 *
 * <p>On Arclight, modded data components without a Bukkit meta class still show up as item meta, so
 * "no item meta" is the pristine test. {@code allow_meta} ids are let through unless damaged.
 */
public final class SellGuard {
    private SellGuard() {}

    /** Why this stack can't be sold at the default price, or null if it is pristine. */
    public static String reject(ItemStack stack, String itemId, List<Pattern> allowMeta) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) return null;
        ItemMeta meta = stack.getItemMeta();
        if (isDefault(stack.getType(), meta)) return null;
        if (meta instanceof Damageable d && d.hasDamage()) return "it is damaged";
        if (meta != null && meta.hasEnchants()) return "it is enchanted";
        if (meta != null && meta.hasDisplayName()) return "it has a custom name";
        if (itemId != null) {
            for (Pattern p : allowMeta) if (p.matcher(itemId).matches()) return null;
        }
        return "it carries extra data (stored energy, contents, upgrades...)";
    }

    /** Same meta a freshly created stack of the material has (implementations differ on hasItemMeta). */
    private static boolean isDefault(Material type, ItemMeta meta) {
        try {
            ItemFactory f = Bukkit.getItemFactory();
            return f.equals(meta, f.getItemMeta(type));
        } catch (Throwable t) {
            return false;
        }
    }
}
