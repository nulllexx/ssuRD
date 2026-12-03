package org.raindrippy.serversideutils.shop;

import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.raindrippy.serversideutils.pricing.ExploitMonitor;
import org.raindrippy.serversideutils.pricing.Graph;
import org.raindrippy.serversideutils.pricing.MarketModel;
import org.raindrippy.serversideutils.pricing.PriceTable;
import org.raindrippy.serversideutils.pricing.PricingConfig;
import org.raindrippy.serversideutils.pricing.PricingEngine;
import org.raindrippy.serversideutils.pricing.Report;
import org.raindrippy.serversideutils.pricing.Solver;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Prices the server shop ({@link ModShop}).
 *
 * <ol>
 *   <li>Watches {@code pricecore/graph.json.gz} (written by the PriceCore mod after start-up and every
 *       {@code /reload}) and the config files; on change, prices the graph off the main thread.</li>
 *   <li>An unchanged (graph, config, survey) fingerprint reuses the published table.</li>
 *   <li>A table with critical validator findings is not published unless forced
 *       ({@code /mprice publish --force}).</li>
 *   <li>Publishing maps ids to materials and lays out the shop's sections.</li>
 *   <li>During play, the shop reports transactions back: log, market volume, exploit alerts.</li>
 * </ol>
 *
 * Files live in {@code plugins/ServerSideUtils/pricing/}.
 */
public final class ShopPricingService {
    private static final long POLL_TICKS = 20L * 30;

    private final JavaPlugin plugin;
    private final Logger log;
    private final Path dir;
    private final AtomicBoolean busy = new AtomicBoolean();

    private volatile PricingConfig config = new PricingConfig();
    /** What the shop currently shows. */
    private volatile PriceTable published;
    /** Computed but not published (blocked by critical findings). */
    private volatile PriceTable pending;
    private volatile Report lastReport;
    private volatile Solver.Result lastSolve;
    private volatile double lastScale = 1;
    private volatile Graph slimGraph;
    private volatile Map<String, Material> materialsById = Map.of();
    private volatile Map<Material, String> idsByMaterial = Map.of();
    private volatile long seenGraphStamp = -1;

    private MarketModel market;
    private ExploitMonitor monitor;
    private TransactionLog txLog;
    private final List<Integer> tasks = new ArrayList<>();

    public ShopPricingService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.dir = plugin.getDataFolder().toPath().resolve("pricing");
    }

    // ------------------------------------------------------------------ lifecycle

    public void start() {
        try {
            saveDefaults();
            config = PricingConfig.load(dir);
        } catch (IOException e) {
            log.severe("[Shop] Could not load pricing config: " + e.getMessage());
        }
        market = new MarketModel(config);
        monitor = new ExploitMonitor(config);
        txLog = new TransactionLog(dir, log);
        loadState();

        // First check shortly after start-up, then poll. PriceCore writes the graph once the server
        // has fully started, which on Arclight is after plugins enable -- polling avoids depending on order.
        tasks.add(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::poll, 40L, POLL_TICKS).getTaskId());
        tasks.add(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::saveMarket, 20L * 300, 20L * 300).getTaskId());
    }

    public void stop() {
        for (int id : tasks) Bukkit.getScheduler().cancelTask(id);
        saveMarket();
        if (txLog != null) txLog.close();
    }

    private void saveDefaults() throws IOException {
        Files.createDirectories(dir);
        for (String f : PricingConfig.FILES) {
            Path p = dir.resolve(f);
            if (Files.exists(p)) continue;
            try (InputStream in = plugin.getResource("pricing/" + f)) {
                if (in != null) Files.copy(in, p);
            }
        }
    }

    private void loadState() {
        try {
            published = PriceTable.read(dir.resolve("prices.json"));
        } catch (Exception e) {
            log.warning("[Shop] prices.json unreadable, will recompute: " + e.getMessage());
        }
        try {
            Path m = dir.resolve("market.json");
            if (Files.isRegularFile(m)) market.load(JsonParser.parseString(Files.readString(m)).getAsJsonObject());
        } catch (Exception e) {
            log.warning("[Shop] market.json unreadable, starting the market fresh: " + e.getMessage());
        }
        if (published != null) refreshMaterials(published.entries.keySet());
    }

    private void saveMarket() {
        if (market == null) return;
        try {
            Files.writeString(dir.resolve("market.json"), market.toJson().toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warning("[Shop] Could not save market.json: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ recompute + publish

    private Path graphPath() {
        return serverRoot().resolve(config.graphPath);
    }

    private Path surveyPath() {
        return serverRoot().resolve(config.surveyPath);
    }

    private static Path serverRoot() {
        return Path.of(System.getProperty("user.dir"));
    }

    /** Async: recompute when the graph, survey or config files changed since the last look. */
    private void poll() {
        long stamp = stamp(graphPath()) ^ (stamp(surveyPath()) * 31);
        for (String f : PricingConfig.FILES) stamp = stamp * 31 + stamp(dir.resolve(f));
        if (stamp == seenGraphStamp || !Files.isRegularFile(graphPath())) return;
        seenGraphStamp = stamp;
        recompute(false, false, null);
    }

    /** Identifies the running ServerSideUtils build (its jar's size and modification time). */
    private String codeStamp() {
        try {
            Path jar = Path.of(plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isRegularFile(jar) ? jar.getFileName() + ":" + stamp(jar) : plugin.getDescription().getVersion();
        } catch (Exception e) {
            return plugin.getDescription().getVersion();
        }
    }

    private static long stamp(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.getLastModifiedTime(p).toMillis() ^ Files.size(p) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Recomputes off the main thread. {@code force} ignores the fingerprint cache; {@code forcePublish}
     * publishes despite critical findings. Progress goes to {@code reply} (may be null).
     */
    public void recompute(boolean force, boolean forcePublish, CommandSender reply) {
        if (!busy.compareAndSet(false, true)) {
            // Don't drop it (an override written by /mprice set must apply): run once more afterwards.
            synchronized (this) {
                queued = true;
                queuedForce |= force;
                queuedForcePublish |= forcePublish;
                if (reply != null) queuedReply = reply;
            }
            tell(reply, "A recompute is running; yours is queued right after it.");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                config = PricingConfig.load(dir);
                market.configure(config);
                monitor.configure(config);
                if (!Files.isRegularFile(graphPath())) {
                    tell(reply, "No graph at " + config.graphPath + " yet. Is the PriceCore mod installed? (/pricecore dump)");
                    return;
                }
                long t0 = System.currentTimeMillis();
                Graph graph = Graph.load(graphPath(), surveyPath());
                // The plugin's own jar is part of it: an update with new pricing logic must re-price.
                String fp = PricingEngine.fingerprint(graph, config, stamp(surveyPath()) + "|" + codeStamp());
                if (!force && published != null && fp.equals(published.fingerprint)) {
                    slimGraph = graph.slim();
                    refreshMaterials(graph.items.keySet());
                    refreshShop(null, false);
                    if (reply == null) log.info("[Shop] Prices are current (pack, config and survey unchanged); reusing prices.json.");
                    tell(reply, "Prices are current (pack, config and survey unchanged).");
                    return;
                }
                MaterialResolver.Resolution res = MaterialResolver.resolve(graph.items.keySet());
                Map<String, double[]> legacy = legacyPrices();
                PriceTable previous = published;
                PricingEngine.Outcome o = PricingEngine.run(graph, config, previous, legacy, fp, Instant.now());
                for (Map.Entry<String, String> f : res.failures().entrySet()) {
                    PriceTable.Entry e = o.table().get(f.getKey());
                    if (e != null && e.published()) o.report().add(Report.Severity.WARNING, "material", f.getKey(), f.getValue());
                }
                lastSolve = o.solve();
                lastScale = o.scale();
                lastReport = o.report();
                slimGraph = graph.slim();
                materialsById = res.byId();
                idsByMaterial = res.byMaterial();
                writeReport(o.report());
                long ms = System.currentTimeMillis() - t0;
                String summary = String.format("Priced %d/%d items in %d ms: %d critical, %d warnings. See pricing/report.txt.",
                        o.report().itemsPriced, o.report().itemsTotal, ms,
                        o.report().count(Report.Severity.CRITICAL), o.report().count(Report.Severity.WARNING));
                log.info("[Shop] " + summary);
                tell(reply, summary);
                if (o.report().hasCritical() && !forcePublish) {
                    pending = o.table();
                    o.table().write(dir.resolve("prices.pending.json"));
                    String msg = "Not published: critical findings (arbitrage / sell >= buy). Fix seeds/overrides, or /mprice publish --force.";
                    log.warning("[Shop] " + msg);
                    tell(reply, msg);
                    notifyStaff(ChatColor.RED + "[Shop] New prices blocked by the validator: /mprice report");
                    return;
                }
                publish(o.table(), reply);
            } catch (Throwable t) {
                log.severe("[Shop] Recompute failed: " + t);
                t.printStackTrace();
                tell(reply, "Recompute failed: " + t.getMessage());
            } finally {
                busy.set(false);
                boolean again;
                boolean f;
                boolean fp;
                CommandSender r;
                synchronized (this) {
                    again = queued;
                    f = queuedForce;
                    fp = queuedForcePublish;
                    r = queuedReply;
                    queued = false;
                    queuedForce = false;
                    queuedForcePublish = false;
                    queuedReply = null;
                }
                if (again) recompute(f, fp, r);
            }
        });
    }

    private boolean queued;
    private boolean queuedForce;
    private boolean queuedForcePublish;
    private CommandSender queuedReply;

    /** /mprice publish [--force]: publish the pending table (blocked earlier) or republish the current one. */
    public void publishPending(boolean force, CommandSender reply) {
        PriceTable t = pending != null ? pending : published;
        if (t == null) {
            tell(reply, "Nothing computed yet: /mprice recompute");
            return;
        }
        if (pending != null && lastReport != null && lastReport.hasCritical() && !force) {
            tell(reply, "The pending table has critical findings; add --force to publish anyway.");
            return;
        }
        inFlight.incrementAndGet();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                publish(t, reply);
            } catch (Throwable e) {
                tell(reply, "Publish failed: " + e.getMessage());
            } finally {
                inFlight.decrementAndGet();
            }
        });
    }

    /** Async part of publishing: write prices.json and switch the shop over to the new table. */
    private void publish(PriceTable table, CommandSender reply) throws IOException {
        Path prices = dir.resolve("prices.json");
        if (Files.isRegularFile(prices) && published != null && !table.fingerprint.equals(published.fingerprint)) {
            Files.copy(prices, dir.resolve("prices.previous.json"), StandardCopyOption.REPLACE_EXISTING);
        }
        table.write(prices);
        Files.deleteIfExists(dir.resolve("prices.pending.json"));
        published = table;
        pending = null;
        if (materialsById.isEmpty()) refreshMaterials(table.entries.keySet());
        refreshShop(reply, true);
    }

    /** Re-lays the shop's sections for the published table. */
    private void refreshShop(CommandSender reply, boolean announce) {
        if (published == null) return;
        sectionsCacheKey = null;
        int items = 0;
        List<ShopLayout.Section> sections = shopSections();
        for (ShopLayout.Section s : sections) items += s.items().size();
        String msg = String.format("Shop: %d items in %d sections in /shop.", items, sections.size());
        if (announce) {
            log.info("[Shop] " + msg);
            tell(reply, msg);
        }
    }

    private void refreshMaterials(java.util.Collection<String> ids) {
        MaterialResolver.Resolution r = MaterialResolver.resolve(ids);
        materialsById = r.byId();
        idsByMaterial = r.byMaterial();
    }

    /** Exact prices kept from pricing/legacy-prices.yml, if that file exists; everything else is computed. */
    private Map<String, double[]> legacyPrices() {
        return LegacyPrices.read(dir.resolve(LegacyPrices.FILE));
    }

    private void writeReport(Report report) throws IOException {
        Files.writeString(dir.resolve("report.txt"), report.toText(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("report.json"), new com.google.gson.GsonBuilder().setPrettyPrinting().create()
                .toJson(report.toJson()), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ live market + transactions

    public PricingConfig config() {
        return config;
    }

    public PriceTable table() {
        return published;
    }

    public String idFor(Material m) {
        return m == null ? null : idsByMaterial.get(m);
    }

    public Material materialFor(String id) {
        return materialsById.get(id);
    }

    public boolean marketActive() {
        return config.marketEnabled;
    }

    public double marketMultiplier(String id, long now) {
        if (!marketActive()) return 1.0;
        PriceTable.Entry e = published == null ? null : published.get(id);
        return e == null ? 1.0 : market.multiplier(id, e.value(), now, MarketModel.itemBand(config.marketBand, e.buy(), e.sell()));
    }

    private volatile List<ShopLayout.Section> sectionsCache = List.of();
    private volatile PriceTable sectionsCacheKey;

    /** The shop's sections for the published table: per mod, big mods split by creative tab. */
    public List<ShopLayout.Section> shopSections() {
        PriceTable table = published;
        Graph graph = slimGraph;
        if (table == null || graph == null) return List.of();
        if (sectionsCacheKey != table) {
            Map<String, String> names = new HashMap<>();
            materialsById.forEach((id, m) -> names.put(id, m.name()));
            sectionsCache = ShopLayout.sections(table, graph, names, config);
            sectionsCacheKey = table;
        }
        return sectionsCache;
    }

    /** Main thread, after a successful shop transaction. */
    public void onTransaction(Player player, String id, String source, int qty, boolean sell, String type, double total) {
        long now = System.currentTimeMillis();
        txLog.log(new TransactionLog.Tx(now, player == null ? null : player.getUniqueId().toString(),
                player == null ? null : player.getName(), id, source, qty, type, sell ? "SELL" : "BUY", total));
        if (config.marketEnabled) market.record(id, sell ? qty : -qty, now);
        if (!sell) return;
        PriceTable.Entry e = published == null ? null : published.get(id);
        double liquidity = market.liquidity(e == null ? 1 : e.value());
        List<ExploitMonitor.Alert> alerts = monitor.onSale(player == null ? "?" : player.getName(), id, qty, now,
                market.netSold(id, now), liquidity);
        for (ExploitMonitor.Alert a : alerts) {
            String msg = "[Shop] Exploit alert (" + a.kind() + "): " + a.player() + " / " + a.item() + ": " + a.detail();
            log.warning(msg);
            notifyStaff(ChatColor.GOLD + msg);
        }
    }

    private void notifyStaff(String msg) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission("serversideutils.mprice.alerts")) p.sendMessage(msg);
        });
    }

    // ------------------------------------------------------------------ admin queries

    public List<String> why(String id) {
        Solver.Result s = lastSolve;
        if (s == null) return null;
        return PricingEngine.why(s, lastScale, id, 6);
    }

    public Report report() {
        return lastReport;
    }

    public PriceTable pending() {
        return pending;
    }

    public List<ExploitMonitor.Alert> alerts() {
        return monitor.recent();
    }

    public String txBackend() {
        return txLog == null ? "off" : txLog.backend();
    }

    public PriceTable previous() {
        try {
            return PriceTable.read(dir.resolve("prices.previous.json"));
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes or removes an override, then recomputes (revalidate + republish). */
    public void setOverride(String id, Double value, CommandSender reply) {
        File f = dir.resolve("overrides.yml").toFile();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        // Registry ids contain ':' but never '/', so '/' is a safe path separator here.
        y.options().pathSeparator('/');
        y.set("items/" + id, value);
        try {
            y.save(f);
        } catch (IOException e) {
            tell(reply, "Could not write overrides.yml: " + e.getMessage());
            return;
        }
        tell(reply, value == null ? "Override removed for " + id + "." : "Override set: " + id + " = " + value + ".");
        recompute(true, false, reply);
    }

    /** Whether a recompute is running or queued (tests wait on this). */
    boolean working() {
        synchronized (this) {
            return busy.get() || queued || inFlight.get() > 0;
        }
    }

    private final java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();

    public Path dataDir() {
        return dir;
    }

    /** Messages a sender from any thread. */
    void tell(CommandSender to, String msg) {
        if (to == null) return;
        Runnable r = () -> to.sendMessage(ChatColor.AQUA + "[Shop] " + ChatColor.RESET + msg);
        if (Bukkit.isPrimaryThread()) r.run();
        else Bukkit.getScheduler().runTask(plugin, r);
    }

    public Map<String, Material> materials() {
        return Collections.unmodifiableMap(materialsById);
    }
}
