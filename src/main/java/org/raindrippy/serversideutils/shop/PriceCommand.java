package org.raindrippy.serversideutils.shop;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.raindrippy.serversideutils.pricing.ExploitMonitor;
import org.raindrippy.serversideutils.pricing.Ids;
import org.raindrippy.serversideutils.pricing.PriceTable;
import org.raindrippy.serversideutils.pricing.Report;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * {@code /mprice} -- admin tooling for the auto-priced shop.
 *
 * <pre>
 * why &lt;item&gt;              derivation tree down to base values
 * set &lt;item&gt; &lt;value&gt;      write an override, revalidate, republish
 * unset &lt;item&gt;            remove an override
 * recompute [--force]      rebuild (--force ignores the fingerprint cache)
 * publish [--force]        publish the pending table (--force: despite critical findings)
 * diff                     price changes since the last published table
 * report                   unpriced items, findings, coverage per mod
 * exploits                 validator findings + market alerts
 * probe                    what the shop makes of the item in your hand
 * </pre>
 * Item arguments accept a registry id ({@code create:cogwheel}) or {@code hand}.
 */
public final class PriceCommand implements TabExecutor {
    private static final List<String> SUBS = List.of("why", "set", "unset", "recompute", "publish", "diff", "report",
            "exploits", "probe", "selftest");
    private final ShopPricingService service;
    private final ModShop modShop;

    public PriceCommand(ShopPricingService service, ModShop modShop) {
        this.service = service;
        this.modShop = modShop;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            help(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        boolean force = List.of(args).contains("--force");
        switch (sub) {
            case "why" -> why(sender, args);
            case "set" -> set(sender, args);
            case "unset" -> {
                String id = itemArg(sender, args, 1);
                if (id != null) service.setOverride(id, null, sender);
            }
            case "recompute" -> {
                msg(sender, "Recomputing" + (force ? " (ignoring the cache)" : "") + "...");
                service.recompute(force, false, sender);
            }
            case "publish" -> service.publishPending(force, sender);
            case "diff" -> diff(sender);
            case "report" -> report(sender);
            case "exploits" -> exploits(sender);
            case "probe" -> probe(sender, args);
            case "selftest" -> {
                if (modShop == null) msg(sender, "The modded shop GUI isn't running.");
                else modShop.selfTest().forEach(line -> msg(sender, line));
            }
            default -> help(sender);
        }
        return true;
    }

    private void help(CommandSender s) {
        msg(s, "/mprice why|set|unset <item>, recompute|publish [--force], diff, report, exploits, probe");
    }

    private void why(CommandSender sender, String[] args) {
        String id = itemArg(sender, args, 1);
        if (id == null) return;
        List<String> lines = service.why(id);
        if (lines == null) {
            msg(sender, "No derivation in memory (the cached table was reused). Run /mprice recompute --force first.");
            return;
        }
        PriceTable.Entry e = service.table() == null ? null : service.table().get(id);
        if (e != null) {
            msg(sender, String.format("%s: value %s, buy %s, sell %s [%s]%s", id, n(e.value()), (e.buy() < 0 ? "-" : n(e.buy())),
                    e.sell() < 0 ? "-" : n(e.sell()), e.category(), e.published() ? "" : " (not listed: " + e.excluded() + ")"));
        }
        int shown = 0;
        for (String line : lines) {
            if (shown++ >= 40) {
                sender.sendMessage(ChatColor.GRAY + "  ... (" + (lines.size() - 40) + " more lines)");
                break;
            }
            sender.sendMessage(ChatColor.GRAY + line);
        }
    }

    private void set(CommandSender sender, String[] args) {
        String id = itemArg(sender, args, 1);
        if (id == null) return;
        if (args.length < 3) {
            msg(sender, "Usage: /mprice set <item> <value>");
            return;
        }
        double v;
        try {
            v = Double.parseDouble(args[2]);
        } catch (NumberFormatException e) {
            msg(sender, "Not a number: " + args[2]);
            return;
        }
        if (!(v > 0) || Double.isInfinite(v)) {
            msg(sender, "The value must be positive.");
            return;
        }
        service.setOverride(id, v, sender);
    }

    private void diff(CommandSender sender) {
        PriceTable after = service.pending() != null ? service.pending() : service.table();
        PriceTable before = service.pending() != null ? service.table() : service.previous();
        if (after == null || before == null) {
            msg(sender, "Nothing to compare yet: needs two computed tables.");
            return;
        }
        List<String[]> rows = new ArrayList<>();
        int added = 0;
        int removed = 0;
        for (PriceTable.Entry e : after.entries.values()) {
            PriceTable.Entry b = before.get(e.id());
            if (b == null) {
                added++;
                continue;
            }
            if (Math.abs(b.value() - e.value()) > 1e-9) rows.add(new String[]{e.id(), n(b.value()), n(e.value()),
                    String.valueOf(Math.abs(Math.log(e.value() / Math.max(b.value(), 1e-9))))});
        }
        for (String id : before.entries.keySet()) if (after.get(id) == null) removed++;
        rows.sort(Comparator.comparingDouble((String[] r) -> -Double.parseDouble(r[3])));
        msg(sender, String.format("%s vs %s: %d changed, %d new, %d gone.",
                service.pending() != null ? "Pending" : "Published", service.pending() != null ? "published" : "previous",
                rows.size(), added, removed));
        for (int i = 0; i < Math.min(15, rows.size()); i++) {
            sender.sendMessage(ChatColor.GRAY + "  " + rows.get(i)[0] + ": " + rows.get(i)[1] + " -> " + rows.get(i)[2]);
        }
    }

    private void report(CommandSender sender) {
        Report r = service.report();
        if (r == null) {
            msg(sender, "No report in memory; see plugins/ServerSideUtils/pricing/report.txt or run /mprice recompute --force.");
            return;
        }
        msg(sender, String.format("%d items, %d priced, %d listed. %d critical, %d warnings, %d info. Transactions log: %s.",
                r.itemsTotal, r.itemsPriced, r.itemsPublished, r.count(Report.Severity.CRITICAL),
                r.count(Report.Severity.WARNING), r.count(Report.Severity.INFO), service.txBackend()));
        r.coverage.entrySet().stream()
                .sorted(Comparator.comparingDouble(e -> e.getValue().recipePercent()))
                .limit(10)
                .forEach(e -> sender.sendMessage(ChatColor.GRAY + String.format("  %s: recipes %.0f%%, items %.0f%%",
                        e.getKey(), e.getValue().recipePercent(), e.getValue().itemPercent())));
        long unpriced = r.findings.stream().filter(f -> f.check().equals("unpriced")).count();
        if (unpriced > 0) sender.sendMessage(ChatColor.GRAY + "  " + unpriced + " unpriced items (hidden from the shop).");
        msg(sender, "Full report: plugins/ServerSideUtils/pricing/report.txt");
    }

    private void exploits(CommandSender sender) {
        Report r = service.report();
        int shown = 0;
        if (r != null) {
            for (Report.Finding f : r.findings) {
                if (f.severity() == Report.Severity.INFO || f.check().equals("moved") || f.check().equals("material")) continue;
                if (shown++ >= 20) break;
                ChatColor c = f.severity() == Report.Severity.CRITICAL ? ChatColor.RED : ChatColor.GOLD;
                sender.sendMessage(c + "  [" + f.check() + "] " + f.item() + ": " + ChatColor.GRAY + f.detail());
            }
        }
        List<ExploitMonitor.Alert> alerts = service.alerts();
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm");
        for (int i = 0; i < Math.min(15, alerts.size()); i++) {
            ExploitMonitor.Alert a = alerts.get(i);
            sender.sendMessage(ChatColor.GOLD + "  " + fmt.format(new Date(a.at())) + " " + a.kind() + " " + a.player()
                    + " / " + a.item() + ": " + ChatColor.GRAY + a.detail());
        }
        if (shown == 0 && alerts.isEmpty()) msg(sender, "No validator findings or market alerts.");
    }

    private void probe(CommandSender sender, String[] args) {
        Player p = sender instanceof Player pl ? pl : null;
        ItemStack hand;
        if (args.length > 1 && !args[1].equalsIgnoreCase("hand")) {
            // /mprice probe <item>: works from the console too, with a plain stack of the item.
            Material mat = service.materialFor(Ids.normalize(args[1]));
            if (mat == null) {
                msg(sender, "No Bukkit material for " + Ids.normalize(args[1]) + " (not in the price table, or unmapped).");
                return;
            }
            hand = new ItemStack(mat);
        } else if (p != null) {
            hand = p.getInventory().getItemInMainHand();
        } else {
            msg(sender, "From the console: /mprice probe <item>");
            return;
        }
        Material m = hand.getType();
        String id = service.idFor(m);
        msg(sender, "Material " + m.name() + " -> " + (id == null ? "no registry id mapped (not in the price table?)" : id));
        if (id != null && service.table() != null) {
            PriceTable.Entry e = service.table().get(id);
            if (e == null) msg(sender, "Unpriced: " + service.table().unpriced.getOrDefault(id, "not in the graph"));
            else msg(sender, String.format("value %s, buy %s, sell %s, market x%.3f, listed: %s", n(e.value()), (e.buy() < 0 ? "-" : n(e.buy())),
                    e.sell() < 0 ? "-" : n(e.sell()), service.marketMultiplier(id, System.currentTimeMillis()),
                    e.published() ? "yes" : "no (" + e.excluded() + ")"));
        }
        String guard = SellGuard.reject(hand, id, service.config().sellGuardAllowMeta);
        msg(sender, "Sell guard: " + (guard == null ? "this stack can be sold" : "refused, " + guard));
    }

    /** Registry id from an argument, or the held item for "hand". */
    private String itemArg(CommandSender sender, String[] args, int i) {
        if (args.length <= i) {
            msg(sender, "Give an item id (e.g. create:cogwheel) or 'hand'.");
            return null;
        }
        if (args[i].equalsIgnoreCase("hand")) {
            if (!(sender instanceof Player p)) {
                msg(sender, "'hand' only works in game.");
                return null;
            }
            String id = service.idFor(p.getInventory().getItemInMainHand().getType());
            if (id == null) msg(sender, "The held item isn't in the price table.");
            return id;
        }
        return Ids.normalize(args[i]);
    }

    private static String n(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e12 ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.2f", d);
    }

    private static void msg(CommandSender s, String m) {
        s.sendMessage(ChatColor.AQUA + "[Shop] " + ChatColor.RESET + m);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && List.of("why", "set", "unset", "probe").contains(sub)) {
            List<String> out = new ArrayList<>();
            if ("hand".startsWith(args[1].toLowerCase(Locale.ROOT))) out.add("hand");
            if (service.table() != null && args[1].length() >= 2) {
                String q = args[1].toLowerCase(Locale.ROOT);
                service.table().entries.keySet().stream().filter(id -> id.startsWith(q) || Ids.path(id).startsWith(q))
                        .limit(30).forEach(out::add);
            }
            return out;
        }
        if (args.length == 2 && List.of("recompute", "publish").contains(sub)) return List.of("--force");
        return List.of();
    }
}
