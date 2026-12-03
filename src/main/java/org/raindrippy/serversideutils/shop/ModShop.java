package org.raindrippy.serversideutils.shop;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.raindrippy.serversideutils.pricing.PriceTable;

import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * The server's shop GUI: vanilla and modded items at the auto-computed prices (plus prices kept from
 * the old hand-made EconomyShopGUI shop, which it replaced: ESG can't list modded items at all).
 *
 * <ul>
 *   <li>{@code /shop} (also /market, /modshop, /mshop) opens a hub: vanilla sections first (by creative
 *       tab), then each mod; each section is a paged 54-slot chest.</li>
 *   <li>Left click: buy 1. Shift-left: buy a stack. Right: sell 1. Shift-right: sell all.
 *       {@code /sellall}, {@code /sellhand} and the {@code /sellgui} box sell from the inventory.</li>
 *   <li>Lore shows the live price (value x market multiplier), so no lore/charge mismatch.</li>
 *   <li>Selling only ever takes plain ("pristine") stacks; damaged, enchanted, charged or filled copies
 *       stay with the player. Every transaction goes to the log, the market and the exploit monitor.</li>
 *   <li>The shop's command labels are answered here first ({@link #onCommand}), whoever else registers them.</li>
 * </ul>
 */
public final class ModShop implements Listener {
    static final int ROWS = 6;
    static final int PER_PAGE = 45;
    static final int SLOT_PREV = 45;
    static final int SLOT_BACK = 49;
    static final int SLOT_INFO = 48;
    static final int SLOT_NEXT = 53;

    /** Which view an inventory shows. {@code section} is -1 for the hub. */
    static final class View implements InventoryHolder {
        final int section;
        final int page;
        Inventory inventory;

        View(int section, int page) {
            this.section = section;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** What players are told while the economy is turned off from the admin panel. */
    static final String CLOSED = ChatColor.RED + "The economy is turned off right now: the shop and selling are closed.";

    private final Plugin plugin;
    private final ShopPricingService service;
    private final Economy econ;
    /** Whether the economy is on right now (the admin panel's toggle). Checked on every action. */
    private final BooleanSupplier economyOn;

    /** A shop that is always open; for tests. */
    ModShop(Plugin plugin, ShopPricingService service, Economy econ) {
        this(plugin, service, econ, () -> true);
    }

    public ModShop(Plugin plugin, ShopPricingService service, Economy econ, BooleanSupplier economyOn) {
        this.plugin = plugin;
        this.service = service;
        this.econ = econ;
        this.economyOn = economyOn;
    }

    /** Tells the player and returns true when the economy is off. */
    private boolean closed(Player p) {
        if (economyOn.getAsBoolean()) return false;
        p.sendMessage(CLOSED);
        return true;
    }

    /**
     * Closes every open shop and sell box, for when the economy is turned off. A sell box hands
     * its items back as it closes (see {@link #onClose}), so nothing is lost or sold.
     */
    public void closeAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            Object holder = top == null ? null : top.getHolder();
            if (holder instanceof View || holder instanceof SellBox) p.closeInventory();
        }
    }

    // ------------------------------------------------------------------ opening views

    public void openHub(Player p, int page) {
        if (closed(p)) return;
        List<ShopLayout.Section> sections = service.shopSections();
        if (sections.isEmpty()) {
            p.sendMessage(ChatColor.RED + "The shop has no items yet (prices are still being computed).");
            return;
        }
        int pages = pages(sections.size());
        page = Math.max(0, Math.min(page, pages - 1));
        View view = new View(-1, page);
        Inventory inv = Bukkit.createInventory(view, ROWS * 9, title(service.config().shopTitle, page, pages));
        view.inventory = inv;
        for (int i = page * PER_PAGE; i < Math.min(sections.size(), (page + 1) * PER_PAGE); i++) {
            ShopLayout.Section s = sections.get(i);
            ItemStack icon = stack(material(s.icon(), Material.CHEST));
            named(icon, ChatColor.YELLOW + s.title(), List.of(ChatColor.GRAY + "" + s.items().size() + " items",
                    ChatColor.DARK_GRAY + "Click to open"));
            inv.setItem(i - page * PER_PAGE, icon);
        }
        navigation(inv, page, pages, false, p);
        p.openInventory(inv);
    }

    public void openSection(Player p, int section, int page) {
        if (closed(p)) return;
        List<ShopLayout.Section> sections = service.shopSections();
        if (section < 0 || section >= sections.size()) {
            openHub(p, 0);
            return;
        }
        ShopLayout.Section s = sections.get(section);
        int pages = pages(s.items().size());
        page = Math.max(0, Math.min(page, pages - 1));
        View view = new View(section, page);
        Inventory inv = Bukkit.createInventory(view, ROWS * 9, title(s.title(), page, pages));
        view.inventory = inv;
        render(inv, s, page);
        navigation(inv, page, pages, true, p);
        p.openInventory(inv);
    }

    /** Opens a section by mod/section name ({@code /shop create}), or the hub. */
    public void open(Player p, String query) {
        if (query == null || query.isBlank()) {
            openHub(p, 0);
            return;
        }
        String q = query.toLowerCase(Locale.ROOT);
        List<ShopLayout.Section> sections = service.shopSections();
        for (int i = 0; i < sections.size(); i++) {
            ShopLayout.Section s = sections.get(i);
            if (s.name().equals(q) || s.title().toLowerCase(Locale.ROOT).startsWith(q)) {
                openSection(p, i, 0);
                return;
            }
        }
        openHub(p, 0);
    }

    private void render(Inventory inv, ShopLayout.Section s, int page) {
        long now = System.currentTimeMillis();
        for (int i = page * PER_PAGE; i < Math.min(s.items().size(), (page + 1) * PER_PAGE); i++) {
            inv.setItem(i - page * PER_PAGE, display(s.items().get(i), now));
        }
    }

    ItemStack display(ShopLayout.Item item, long now) {
        Material m = service.materialFor(item.id());
        ItemStack stack = stack(m == null ? Material.BARRIER : m);
        PriceTable.Entry e = service.table() == null ? null : service.table().get(item.id());
        List<String> lore = new ArrayList<>();
        if (e == null) {
            lore.add(ChatColor.RED + "No longer for sale");
        } else {
            double mult = service.marketMultiplier(item.id(), now);
            int max = stack.getMaxStackSize();
            if (e.buy() > 0) {
                lore.add(ChatColor.GRAY + "Buy: " + ChatColor.GREEN + money(e.buy() * mult)
                        + (max > 1 ? ChatColor.DARK_GRAY + "  (" + max + " for " + money(e.buy() * mult * max) + ")" : ""));
            } else {
                lore.add(ChatColor.GRAY + "Buy: " + ChatColor.RED + "not for sale");
            }
            lore.add(e.sell() > 0 ? ChatColor.GRAY + "Sell: " + ChatColor.GOLD + money(e.sell() * mult)
                    : ChatColor.GRAY + "Sell: " + ChatColor.RED + "not bought");
            if (Math.abs(mult - 1) > 0.005) {
                lore.add(ChatColor.DARK_GRAY + String.format(Locale.ROOT, "Market: %+.0f%%", (mult - 1) * 100));
            }
            lore.add("");
            lore.add(ChatColor.DARK_GRAY + "Left: buy 1" + (max > 1 ? "  Shift: buy " + max : ""));
            lore.add(ChatColor.DARK_GRAY + "Right: sell 1  Shift: sell all");
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setLore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void navigation(Inventory inv, int page, int pages, boolean inSection, Player p) {
        ItemStack filler = named(stack(Material.GRAY_STAINED_GLASS_PANE), " ", List.of());
        for (int slot = PER_PAGE; slot < ROWS * 9; slot++) inv.setItem(slot, filler);
        if (page > 0) inv.setItem(SLOT_PREV, named(stack(Material.ARROW), ChatColor.YELLOW + "Previous page", List.of()));
        if (page < pages - 1) inv.setItem(SLOT_NEXT, named(stack(Material.ARROW), ChatColor.YELLOW + "Next page", List.of()));
        if (inSection) inv.setItem(SLOT_BACK, named(stack(Material.OAK_DOOR), ChatColor.YELLOW + "Back to all sections", List.of()));
        String balance = econ == null ? "-" : money(econ.getBalance(p));
        inv.setItem(SLOT_INFO, named(stack(Material.GOLD_INGOT), ChatColor.GOLD + "Balance: " + balance,
                List.of(ChatColor.GRAY + "Page " + (page + 1) + "/" + pages)));
    }

    // ------------------------------------------------------------------ clicks

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player p)) return;
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof View view) {
            event.setCancelled(true); // nothing moves in or out of the shop by hand
            if (event.getClickedInventory() != top) return;
            handle(p, view, event.getRawSlot(), event.getClick());
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof View) {
            for (int slot : event.getRawSlots()) {
                if (slot < ROWS * 9) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
    }

    void handle(Player p, View view, int slot, ClickType click) {
        if (closed(p)) { // turned off while this view was open
            p.closeInventory();
            return;
        }
        List<ShopLayout.Section> sections = service.shopSections();
        if (slot == SLOT_PREV || slot == SLOT_NEXT) {
            int page = view.page + (slot == SLOT_NEXT ? 1 : -1);
            if (view.section < 0) openHub(p, page);
            else openSection(p, view.section, page);
            return;
        }
        if (slot == SLOT_BACK && view.section >= 0) {
            openHub(p, 0);
            return;
        }
        if (slot < 0 || slot >= PER_PAGE) return;
        int index = view.page * PER_PAGE + slot;
        if (view.section < 0) {
            if (index < sections.size()) openSection(p, index, 0);
            return;
        }
        if (view.section >= sections.size()) return;
        ShopLayout.Section s = sections.get(view.section);
        if (index >= s.items().size()) return;
        ShopLayout.Item item = s.items().get(index);
        switch (click) {
            case LEFT -> buy(p, item, 1, s.name());
            case SHIFT_LEFT -> buy(p, item, maxStack(item), s.name());
            case RIGHT -> sell(p, item, 1, s.name());
            case SHIFT_RIGHT -> sell(p, item, Integer.MAX_VALUE, s.name());
            default -> { return; }
        }
        view.inventory.setItem(slot, display(item, System.currentTimeMillis()));
        navigation(view.inventory, view.page, pages(s.items().size()), true, p);
    }

    // ------------------------------------------------------------------ transactions

    /** Buys up to {@code want}; limited by inventory space and balance. Returns the amount bought. */
    int buy(Player p, ShopLayout.Item item, int want, String section) {
        Material m = service.materialFor(item.id());
        PriceTable.Entry e = service.table() == null ? null : service.table().get(item.id());
        if (econ == null || m == null || e == null || e.buy() <= 0) {
            p.sendMessage(ChatColor.RED + "This item can't be bought right now.");
            return 0;
        }
        ItemStack proto = new ItemStack(m);
        int qty = Math.min(want, space(p.getInventory(), proto));
        if (qty <= 0) {
            p.sendMessage(ChatColor.RED + "Your inventory is full.");
            return 0;
        }
        double unit = e.buy() * service.marketMultiplier(item.id(), System.currentTimeMillis());
        double balance = econ.getBalance(p);
        if (unit * qty > balance) qty = (int) Math.floor(balance / unit);
        if (qty <= 0) {
            p.sendMessage(ChatColor.RED + "You can't afford this (" + money(unit) + " each).");
            return 0;
        }
        double total = round(unit * qty);
        EconomyResponse r = econ.withdrawPlayer(p, total);
        if (!r.transactionSuccess()) {
            p.sendMessage(ChatColor.RED + "Payment failed: " + r.errorMessage);
            return 0;
        }
        int left = qty;
        while (left > 0) {
            int n = Math.min(left, proto.getMaxStackSize());
            ItemStack give = proto.clone();
            give.setAmount(n);
            int leftover = p.getInventory().addItem(give).values().stream().mapToInt(ItemStack::getAmount).sum();
            if (leftover > 0) { // shouldn't happen after the space check; refund what didn't fit
                econ.depositPlayer(p, round(unit * (left - n + leftover)));
                qty -= left - n + leftover;
                break;
            }
            left -= n;
        }
        if (qty > 0) {
            service.onTransaction(p, item.id(), "modshop:" + section, qty, false, "MODSHOP_BUY", round(unit * qty));
            p.sendMessage(ChatColor.GREEN + "Bought " + qty + " x " + pretty(m) + " for " + money(unit * qty) + ".");
        }
        return qty;
    }

    /** Sells up to {@code want} plain stacks of the item. Returns the amount sold. */
    int sell(Player p, ShopLayout.Item item, int want, String section) {
        Material m = service.materialFor(item.id());
        PriceTable.Entry e = service.table() == null ? null : service.table().get(item.id());
        if (econ == null || m == null || e == null || e.sell() <= 0) {
            p.sendMessage(ChatColor.RED + "The shop doesn't buy this item.");
            return 0;
        }
        Inventory inv = p.getInventory();
        ItemStack[] contents = inv.getStorageContents();
        int plain = 0;
        int skipped = 0;
        for (ItemStack s : contents) {
            if (s == null || s.getType() != m) continue;
            if (SellGuard.reject(s, item.id(), service.config().sellGuardAllowMeta) == null) plain += s.getAmount();
            else skipped += s.getAmount();
        }
        int qty = Math.min(want, plain);
        if (qty <= 0) {
            p.sendMessage(ChatColor.RED + (skipped > 0
                    ? "The shop only buys plain " + pretty(m) + "; yours are damaged, enchanted, named or carry data."
                    : "You have no " + pretty(m) + " to sell."));
            return 0;
        }
        int left = qty;
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack s = contents[i];
            if (s == null || s.getType() != m || SellGuard.reject(s, item.id(), service.config().sellGuardAllowMeta) != null) continue;
            int take = Math.min(left, s.getAmount());
            int remaining = s.getAmount() - take;
            // Storage contents are slots 0..35 of the player inventory, in order.
            if (remaining <= 0) {
                inv.setItem(i, null);
            } else {
                ItemStack kept = s.clone();
                kept.setAmount(remaining);
                inv.setItem(i, kept);
            }
            left -= take;
        }
        double unit = e.sell() * service.marketMultiplier(item.id(), System.currentTimeMillis());
        double total = round(unit * qty);
        econ.depositPlayer(p, total);
        service.onTransaction(p, item.id(), "modshop:" + section, qty, true, "MODSHOP_SELL", total);
        p.sendMessage(ChatColor.GREEN + "Sold " + qty + " x " + pretty(m) + " for " + money(total) + "."
                + (skipped > 0 && want > qty ? ChatColor.GRAY + " (" + skipped + " non-plain left in your inventory)" : ""));
        return qty;
    }

    /** How many of {@code proto} still fit in the player's storage slots. */
    static int space(Inventory inv, ItemStack proto) {
        int max = proto.getMaxStackSize();
        int space = 0;
        ItemStack[] contents = inv instanceof org.bukkit.inventory.PlayerInventory pi ? pi.getStorageContents() : inv.getContents();
        for (ItemStack s : contents) {
            if (s == null || s.getType() == Material.AIR) space += max;
            else if (s.isSimilar(proto)) space += Math.max(0, max - s.getAmount());
        }
        return space;
    }

    // ------------------------------------------------------------------ sell commands

    /** Holder of the /sellgui drop box: whatever is in it when closed is sold or handed back. */
    static final class SellBox implements InventoryHolder {
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** What a sale of loose stacks came to. */
    record Sale(int items, double total, List<ItemStack> unsold) {}

    /**
     * Sells every stack it can: listed, sellable, plain. Returns the rest untouched. Each item id is
     * logged and fed to the market once, with its total quantity.
     */
    Sale sellStacks(Player p, List<ItemStack> stacks, String source) {
        Map<String, int[]> qty = new LinkedHashMap<>();
        Map<String, Double> money = new LinkedHashMap<>();
        List<ItemStack> unsold = new ArrayList<>();
        long now = System.currentTimeMillis();
        if (!economyOn.getAsBoolean()) return new Sale(0, 0, new ArrayList<>(stacks)); // nothing is bought while off
        for (ItemStack s : stacks) {
            if (s == null || s.getType() == Material.AIR) continue;
            String id = service.idFor(s.getType());
            PriceTable.Entry e = id == null || service.table() == null ? null : service.table().get(id);
            if (econ == null || e == null || !e.published() || e.sell() <= 0
                    || SellGuard.reject(s, id, service.config().sellGuardAllowMeta) != null) {
                unsold.add(s);
                continue;
            }
            double unit = e.sell() * service.marketMultiplier(id, now);
            qty.computeIfAbsent(id, k -> new int[1])[0] += s.getAmount();
            money.merge(id, unit * s.getAmount(), Double::sum);
        }
        int items = 0;
        double total = 0;
        for (Map.Entry<String, int[]> q : qty.entrySet()) {
            double t = round(money.get(q.getKey()));
            items += q.getValue()[0];
            total += t;
            service.onTransaction(p, q.getKey(), source, q.getValue()[0], true, "SELL_ALL", t);
        }
        total = round(total);
        if (total > 0) econ.depositPlayer(p, total);
        return new Sale(items, total, unsold);
    }

    /** /sellhand: sells the stack in the main hand. */
    public void sellHand(Player p) {
        if (closed(p)) return;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType() == Material.AIR) {
            p.sendMessage(ChatColor.RED + "Hold the item you want to sell.");
            return;
        }
        Sale sale = sellStacks(p, List.of(hand.clone()), "sellhand");
        if (sale.items() == 0) {
            p.sendMessage(ChatColor.RED + "The shop doesn't buy this" + (service.idFor(hand.getType()) != null
                    && SellGuard.reject(hand, service.idFor(hand.getType()), service.config().sellGuardAllowMeta) != null
                    ? " (only plain items: not damaged, enchanted, named or carrying data)." : "."));
            return;
        }
        p.getInventory().setItemInMainHand(null);
        p.sendMessage(ChatColor.GREEN + "Sold " + sale.items() + " x " + pretty(hand.getType()) + " for " + money(sale.total()) + ".");
    }

    /** /sellall: sells everything sellable in the main inventory. The hotbar and armor are kept. */
    public void sellAll(Player p) {
        if (closed(p)) return;
        PlayerInventory inv = p.getInventory();
        List<ItemStack> stacks = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        for (int slot = 9; slot < 36; slot++) {
            ItemStack s = inv.getItem(slot);
            if (s == null || s.getType() == Material.AIR) continue;
            stacks.add(s.clone());
            slots.add(slot);
        }
        Sale sale = sellStacks(p, stacks, "sellall");
        if (sale.items() == 0) {
            p.sendMessage(ChatColor.RED + "Nothing in your inventory (outside the hotbar) can be sold.");
            return;
        }
        // Clear the slots whose stacks sold (unsold ones are the same objects as in `stacks`).
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack st = stacks.get(i);
            boolean kept = false;
            for (ItemStack u : sale.unsold()) if (u == st) kept = true;
            if (!kept) inv.setItem(slots.get(i), null);
        }
        p.sendMessage(ChatColor.GREEN + "Sold " + sale.items() + " items for " + money(sale.total()) + "."
                + ChatColor.GRAY + " (hotbar kept)");
    }

    /** /sellgui: a box to drop items into; on close, sells what it can and hands back the rest. */
    public void openSellBox(Player p) {
        if (closed(p)) return;
        SellBox box = new SellBox();
        box.inventory = Bukkit.createInventory(box, ROWS * 9, ChatColor.DARK_GREEN + "Sell: drop items, then close");
        p.openInventory(box.inventory);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof SellBox) || !(event.getPlayer() instanceof Player p)) return;
        List<ItemStack> stacks = new ArrayList<>();
        for (ItemStack s : event.getInventory().getContents()) if (s != null && s.getType() != Material.AIR) stacks.add(s.clone());
        event.getInventory().clear();
        if (stacks.isEmpty()) return;
        Sale sale = sellStacks(p, stacks, "sellgui");
        for (ItemStack back : sale.unsold()) {
            for (ItemStack left : p.getInventory().addItem(back).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
        }
        if (!economyOn.getAsBoolean()) { // turned off while the box was open: everything came back
            p.sendMessage(CLOSED + ChatColor.GRAY + " Your items were returned.");
            return;
        }
        p.sendMessage(sale.items() > 0
                ? ChatColor.GREEN + "Sold " + sale.items() + " items for " + money(sale.total()) + "."
                        + (sale.unsold().isEmpty() ? "" : ChatColor.GRAY + " Items the shop doesn't buy were returned.")
                : ChatColor.RED + "The shop doesn't buy any of those; they were returned.");
    }

    // ------------------------------------------------------------------ taking over /shop

    private static final Set<String> OPEN = Set.of("shop", "market", "modshop", "mshop");

    /**
     * /shop, /market, /sellall, /sellhand, /sellgui are answered here even when another plugin
     * (Essentials, an old shop plugin) registers the same labels. Runs after the auth freeze, which
     * cancels commands of unauthenticated players.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String msg = event.getMessage();
        if (!msg.startsWith("/")) return;
        String[] parts = msg.substring(1).trim().split("\\s+", 2);
        String label = parts[0].toLowerCase(Locale.ROOT);
        String args = parts.length > 1 ? parts[1] : null;
        Player p = event.getPlayer();
        if (OPEN.contains(label)) {
            event.setCancelled(true);
            if (p.hasPermission("serversideutils.modshop")) open(p, args);
            else p.sendMessage(ChatColor.RED + "You don't have permission to use the shop.");
        } else if (label.equals("sellall") || label.equals("sellhand") || label.equals("sellgui")) {
            event.setCancelled(true);
            if (!p.hasPermission("serversideutils.sell")) {
                p.sendMessage(ChatColor.RED + "You don't have permission to sell.");
                return;
            }
            switch (label) {
                case "sellall" -> sellAll(p);
                case "sellhand" -> sellHand(p);
                default -> openSellBox(p);
            }
        }
    }

    // ------------------------------------------------------------------ self test

    /**
     * {@code /mprice selftest}: what can be checked on the live server without a player -- every listed
     * item has a material that makes a real stack, a fresh stack passes the sell guard (catches modded
     * items whose plain stacks carry data), the shop lore renders, and every section page renders
     * into a real inventory.
     */
    public List<String> selfTest() {
        List<String> out = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        List<ShopLayout.Section> sections = service.shopSections();
        int items = 0;
        int ok = 0;
        long now = System.currentTimeMillis();
        for (ShopLayout.Section s : sections) {
            for (ShopLayout.Item it : s.items()) {
                items++;
                try {
                    Material m = service.materialFor(it.id());
                    if (m == null) {
                        failures.add(it.id() + ": no material");
                        continue;
                    }
                    ItemStack fresh = new ItemStack(m);
                    if (fresh.getType() != m || fresh.getType() == Material.AIR) {
                        failures.add(it.id() + ": new ItemStack(" + m + ") became " + fresh.getType());
                        continue;
                    }
                    String guard = SellGuard.reject(fresh, it.id(), service.config().sellGuardAllowMeta);
                    if (guard != null) {
                        failures.add(it.id() + ": a fresh stack is refused by the sell guard (" + guard
                                + "); add it to sell_guard.allow_meta");
                        continue;
                    }
                    ItemStack shown = display(it, now);
                    if (shown.getItemMeta() == null || !shown.getItemMeta().hasLore()) {
                        failures.add(it.id() + ": shop lore did not stick");
                        continue;
                    }
                    ok++;
                } catch (Throwable t) {
                    failures.add(it.id() + ": " + t);
                }
            }
        }
        int rendered = 0;
        for (ShopLayout.Section s : sections) {
            for (int page = 0; page < pages(s.items().size()); page++) {
                try {
                    Inventory inv = Bukkit.createInventory(new View(0, page), ROWS * 9, title(s.title(), page, pages(s.items().size())));
                    render(inv, s, page);
                    rendered++;
                } catch (Throwable t) {
                    failures.add("render " + s.name() + " page " + (page + 1) + ": " + t);
                }
            }
        }
        out.add(String.format("%d sections, %d pages rendered, %d/%d items OK, economy: %s.", sections.size(), rendered,
                ok, items, econ == null ? "MISSING" : econ.getName()));
        out.add(failures.isEmpty() ? "No failures." : failures.size() + " failures:");
        for (int i = 0; i < Math.min(15, failures.size()); i++) out.add("  " + failures.get(i));
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private int maxStack(ShopLayout.Item item) {
        Material m = service.materialFor(item.id());
        return m == null ? 1 : new ItemStack(m).getMaxStackSize();
    }

    static int pages(int items) {
        return Math.max(1, (items + PER_PAGE - 1) / PER_PAGE);
    }

    private static String title(String raw, int page, int pages) {
        String t = ChatColor.translateAlternateColorCodes('&', raw);
        if (pages > 1) t += ChatColor.DARK_GRAY + " (" + (page + 1) + "/" + pages + ")";
        return t.length() > 64 ? t.substring(0, 64) : t;
    }

    private static Material material(String name, Material fallback) {
        Material m = name == null ? null : Material.getMaterial(name);
        return m == null ? fallback : m;
    }

    private static ItemStack stack(Material m) {
        return new ItemStack(m);
    }

    private static ItemStack named(ItemStack stack, String name, List<String> lore) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String money(double v) {
        if (econ != null) {
            try {
                return econ.format(round(v));
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return String.format(Locale.ROOT, "%.2f", round(v));
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static String pretty(Material m) {
        return m.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
