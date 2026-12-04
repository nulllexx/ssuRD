package org.raindrippy.serversideutils;

import io.github.cdimascio.dotenv.Dotenv;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameRule;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.json.simple.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class Main extends JavaPlugin {
    private static final Dotenv dotenv = Dotenv.configure()
            .ignoreIfMissing()
            .load();
    private static final String AES_KEY = dotenv.get("AES_KEY");
    private static final String ADMIN_USER = dotenv.get("ADMIN_USER");
    private static final String ADMIN_PWD = dotenv.get("ADMIN_PWD");

    /**
     * Used only when {@code plugins/ServerSideUtils/season-override.json} is missing or invalid. The
     * admin panel's "End season" writes that file for the next season, so these need not change.
     */
    private static final int DEFAULT_SEASON = 9;
    private static final String DEFAULT_THEME = "S8 reboot";
    /**
     * Commands whose echo is kept out of the console and log files by {@link CommandLogFilter} --
     * /sync carries a password, the rest carry private messages. They still execute normally; this
     * list only controls logging.
     */
    private static final Set<String> LOG_CENSORED_COMMANDS = new HashSet<>(
            Arrays.asList("sync", "tell", "msg", "w", "whisper", "r", "reply"));
    /**
     * World unauthenticated players are parked in. It must exist on the server (create it with
     * Multiverse); the plugin turns reducedDebugInfo on for it so the F3 screen there shows no
     * coordinates. If it is missing, players are still frozen — they are just not moved.
     */
    private static final String AUTH_WORLD = "authhub";

    private Economy econ;

    private CryptoService cryptoService;
    private ApiClient apiClient;
    private ConfigManager configManager;
    private WarningsManager warningsManager;
    private CredentialsManager credentialsManager;
    private AuthService authService;
    private ScoreboardService scoreboardService;
    private CombatManager combatManager;
    private CombatLogManager combatLogManager;
    private PendingPaymentsManager pendingPaymentsManager;
    private AuthLocationsManager authLocationsManager;
    private org.raindrippy.serversideutils.shop.ShopPricingService shopPricing;
    /** The shop, selling, /sendmoney and balances: on or off from the admin panel. */
    private EconomyToggle economy;

    @Override
    public void onEnable() {
        cryptoService = new CryptoService(AES_KEY);
        apiClient = new ApiClient(ADMIN_USER, ADMIN_PWD, getLogger());

        warningsManager = new WarningsManager(this);
        warningsManager.setup();
        warningsManager.load();

        credentialsManager = new CredentialsManager(this);
        credentialsManager.setup();
        credentialsManager.load();

        combatManager = new CombatManager();

        combatLogManager = new CombatLogManager(this);
        combatLogManager.setup();
        combatLogManager.load();

        pendingPaymentsManager = new PendingPaymentsManager(this);
        pendingPaymentsManager.setup();
        pendingPaymentsManager.load();

        authLocationsManager = new AuthLocationsManager(this);
        authLocationsManager.setup();
        authLocationsManager.load();

        configManager = new ConfigManager(this);

        SeasonOverride season = SeasonOverride.load(getDataFolder(), DEFAULT_SEASON, DEFAULT_THEME,
                getLogger());

        // Before anything that can disable the plugin: the panel's "End season" reads this even
        // when, say, Vault is missing.
        SeasonInfoPublisher.publish(getDataFolder(), season.getSeason(), season.getTheme(),
                Bukkit.getBukkitVersion(),
                Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0).getName(), getLogger());

        // Territoria nations as PowerRanks usertags ([FSOD] STAFF name) in the tab list and chat,
        // with Territoria's own tab-name rewrite undone.
        org.raindrippy.serversideutils.nationtags.PowerRanksBridge powerRanks =
                org.raindrippy.serversideutils.nationtags.PowerRanksBridge.live(getLogger());
        new org.raindrippy.serversideutils.nationtags.TabNameGuard(powerRanks, getLogger()).start(this);
        new org.raindrippy.serversideutils.nationtags.NationTagSync(powerRanks,
                org.raindrippy.serversideutils.nationtags.TerritoriaBridge.live(getLogger()),
                new org.raindrippy.serversideutils.nationtags.NationTagConfig(getDataFolder(), getLogger()),
                getLogger()).start(this);

        if (!setupEconomy()) {
            getLogger().severe("Vault economy not found! Disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        economy = new EconomyToggle(getDataFolder(), getLogger());
        economy.refresh();
        getLogger().info("Economy is " + (economy.isEnabled() ? "on" : "off")
                + " (set from the admin panel; " + EconomyToggle.FILE_NAME + ").");

        scoreboardService = new ScoreboardService(econ, economy, season.getSeason(),
                season.getTheme());
        if (scoreboardService.getManager() == null) {
            getLogger().severe("ScoreboardManager is null! Disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        authService = new AuthService(apiClient, credentialsManager, cryptoService, getLogger(),
                authLocationsManager, AUTH_WORLD);
        prepareAuthWorld();

        configManager.loadAll();

        World world = Bukkit.getWorlds().get(0);
        long newseed = world.getSeed();
        long savedSeed = configManager.loadSeed();
        if ((newseed == savedSeed && newseed != 0L) && configManager.isLifestealReviveEnabled()) {
            for (OfflinePlayer offP : Bukkit.getOfflinePlayers()) {
                if (offP.hasPlayedBefore()) {
                    String username = offP.getName();
                    if (username != null) {
                        String cmd = "lifesteal reset " + username;
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                    }
                }
            }
        }
        configManager.saveSeed(newseed);

        PluginEventListener listener = new PluginEventListener(
                this, authService, credentialsManager, cryptoService,
                apiClient, scoreboardService, configManager,
                combatManager, combatLogManager, warningsManager, pendingPaymentsManager);
        Bukkit.getPluginManager().registerEvents(listener, this);

        if (configManager.isTrackingEnabled()) configManager.savePlayerCount();

        TickMonitor tickMonitor = new TickMonitor(System::nanoTime,
                TickMonitor.resolveMsptSource(getServer(), getLogger()));
        tickMonitor.start(this);
        getLogger().info("MSPT source for /ping: " + tickMonitor.getMsptSourceName());

        PluginCommandHandler commandHandler = new PluginCommandHandler(
                warningsManager, scoreboardService, configManager, pendingPaymentsManager,
                combatLogManager, credentialsManager, authService, econ, economy,
                tickMonitor);

        CommandTabCompleter tabCompleter = new CommandTabCompleter();
        for (String cmd : new String[]{
                "eventhub", "return", "togglescoreboard", "sendmoney",
                "warn", "getwarnings", "removewarning", "clearwarnings",
                "owarn", "oclearwarnings", "oremovewarning",    
                "setcounter", "lsrev", "sync", "unlink", "removestrike", "ping"}) {
            this.getCommand(cmd).setExecutor(commandHandler);
            this.getCommand(cmd).setTabCompleter(tabCompleter);
        }

        warnIfPingShadowed();
        installCommandLogFilter();

        // The server shop: every vanilla and modded item, auto-priced from the PriceCore mod's graph.
        // Self-contained: without PriceCore it only logs and waits.
        shopPricing = new org.raindrippy.serversideutils.shop.ShopPricingService(this);
        shopPricing.start();
        org.raindrippy.serversideutils.shop.ModShop modShop =
                new org.raindrippy.serversideutils.shop.ModShop(this, shopPricing, econ, economy);
        Bukkit.getPluginManager().registerEvents(modShop, this);
        org.raindrippy.serversideutils.shop.PriceCommand priceCommand =
                new org.raindrippy.serversideutils.shop.PriceCommand(shopPricing, modShop);
        this.getCommand("mprice").setExecutor(priceCommand);
        this.getCommand("mprice").setTabCompleter(priceCommand);
        // In single-shop mode ModShop also answers these labels when EconomyShopGUI registered them first.
        for (String cmd : new String[]{"shop", "sellall", "sellhand", "sellgui"}) {
            this.getCommand(cmd).setExecutor((sender, command, label, args) -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Only players can use the shop.");
                    return true;
                }
                switch (command.getName()) {
                    case "sellall" -> modShop.sellAll(player);
                    case "sellhand" -> modShop.sellHand(player);
                    case "sellgui" -> modShop.openSellBox(player);
                    default -> modShop.open(player, args.length > 0 ? String.join(" ", args) : null);
                }
                return true;
            });
        }

        // The admin panel switches the economy by rewriting economy.json; picked up within 2 seconds.
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!economy.refresh()) return;
                boolean on = economy.isEnabled();
                getLogger().info("Economy turned " + (on ? "on" : "off") + " from the admin panel.");
                if (!on) modShop.closeAll();
                Bukkit.broadcastMessage(on
                        ? ChatColor.GREEN + "The economy is open: /shop, selling and /sendmoney are available."
                        : ChatColor.RED + "The economy has been turned off: the shop, selling and /sendmoney are closed.");
            }
        }.runTaskTimer(this, 40L, 40L);

        new BukkitRunnable() {
            @Override
            public void run() {
                for (UUID uuid : new HashSet<>(scoreboardService.getScoreboardPlayers())) {
                    Player player = Bukkit.getPlayer(uuid);
                    if (player != null && player.isOnline()) {
                        player.setScoreboard(scoreboardService.build(player));
                    }
                }
            }
        }.runTaskTimer(this, 20L, 20L);

        new BukkitRunnable() {
            @Override
            public void run() {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    UUID playerUUID = player.getUniqueId();

                    if (!authService.isFrozen(playerUUID)
                            && credentialsManager.getCredentials().containsKey(playerUUID)) {
                        JSONObject creds = credentialsManager.getCredentials().get(playerUUID);
                        String savedUsername = (String) creds.get("username");

                        Bukkit.getScheduler().runTaskAsynchronously(Main.this, () -> {
                            if (!apiClient.queryStatus(savedUsername, player)) {
                                Bukkit.getScheduler().runTask(Main.this, () -> {
                                    // Invalidate the stored password but KEEP the username binding.
                                    // Removing the entry would unbind the character, so a banned
                                    // player could simply sync a fresh RainDrippy account onto it
                                    // and walk straight back in.
                                    creds.remove("password");
                                    credentialsManager.save();
                                });
                            }
                        });
                    }
                }
            }
        }.runTaskTimer(this, 6000L, 6000L);
    }

    @Override
    public void onDisable() {
        if (shopPricing != null) shopPricing.stop();
        if (configManager != null) configManager.savePlayerCount();
        if (credentialsManager != null) credentialsManager.save();
        if (combatLogManager != null) combatLogManager.save();
        if (pendingPaymentsManager != null) pendingPaymentsManager.save();
        if (authLocationsManager != null) authLocationsManager.save();
    }

    /**
     * Essentials ships a joke /ping ("Pong!"). If it still owns the bare label, ours is only
     * reachable as /serversideutils:ping -- say so, since the fix is in Essentials' config.
     */
    private void warnIfPingShadowed() {
        org.bukkit.command.PluginCommand owner = Bukkit.getPluginCommand("ping");
        if (owner == null || owner.getPlugin() != this) {
            getLogger().warning("/ping is owned by "
                    + (owner == null ? "another plugin" : owner.getPlugin().getName())
                    + ", not ServerSideUtils. Add 'ping' to disabled-commands in "
                    + "plugins/Essentials/config.yml so players get the real ping command.");
        }
    }

    /**
     * Installs {@link CommandLogFilter} on the Log4j2 root logger so lines echoing sensitive
     * commands (e.g. {@code /sync <user> <pass>}) never reach the console or log files. This is
     * the layer Paper/Spigot actually log command echoes on; a java.util.logging filter does not
     * see them. Fails loud rather than silently leaking if the backend is not Log4j2.
     */
    private void installCommandLogFilter() {
        try {
            org.apache.logging.log4j.core.Logger rootLogger =
                    (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager
                            .getRootLogger();
            rootLogger.addFilter(new CommandLogFilter(LOG_CENSORED_COMMANDS));
        } catch (Throwable t) {
            getLogger().severe("Failed to install command log filter; sensitive commands (e.g. "
                    + "/sync credentials) may leak into server logs: " + t);
        }
    }

    /**
     * Turns on {@code reducedDebugInfo} for the auth world so the F3 screen shows no coordinates
     * while a player is waiting to authenticate. Done here rather than left to a server admin: the
     * protection is invisible when it is missing, so the plugin that relies on it sets it itself.
     */
    private void prepareAuthWorld() {
        World authWorld = Bukkit.getWorld(AUTH_WORLD);
        if (authWorld == null) {
            getLogger().severe("Auth world '" + AUTH_WORLD + "' not found. Unauthenticated players "
                    + "will still be frozen, but they stay at their real position and can read their "
                    + "coordinates. Create the world (e.g. /mv create " + AUTH_WORLD + " normal) and restart.");
            return;
        }
        if (Boolean.TRUE.equals(authWorld.getGameRuleValue(GameRule.REDUCED_DEBUG_INFO))) {
            return;
        }
        if (authWorld.setGameRule(GameRule.REDUCED_DEBUG_INFO, true)) {
            getLogger().info("Enabled reducedDebugInfo on '" + AUTH_WORLD + "'.");
        } else {
            getLogger().severe("Could not enable reducedDebugInfo on '" + AUTH_WORLD
                    + "'; coordinates will still be visible on F3 while players wait to authenticate.");
        }
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            return false;
        }
        RegisteredServiceProvider<Economy> rsp =
                getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            return false;
        }
        econ = rsp.getProvider();
        return econ != null;
    }
}
