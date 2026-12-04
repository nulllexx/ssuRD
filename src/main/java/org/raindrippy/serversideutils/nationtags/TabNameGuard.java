package org.raindrippy.serversideutils.nationtags;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Team;

/**
 * Keeps player names ours (PowerRanks'), not Territoria's.
 *
 * <ul>
 *   <li>Territoria puts nation members in scoreboard teams named {@code tr_<id>} whose prefix is
 *       {@code [Full-Nation-Name] }. A team prefix is part of the player's display name, so it
 *       showed in join and death messages and above heads, e.g. {@code [The-Free-State-Of-Danzig]
 *       Joe joined the game}. This clears those prefixes every tick; Territoria sets them again
 *       on logins and nation changes, which run after the join message is built.</li>
 *   <li>Territoria rewrites a player's tab name to {@code [Full-Nation-Name] name} through
 *       NeoForge's {@code TabListNameFormat} event. This undoes whatever mods do in that event: a
 *       listener at HIGHEST priority notes the name, one at LOWEST puts it back.</li>
 *   <li>On Arclight, Bukkit's player list name (where PowerRanks writes) wins over NeoForge's, but
 *       a respawn (death, or leaving the End) makes a new player object without it. PowerRanks
 *       does not notice, so the tab name fell back to NeoForge's. After every respawn this asks
 *       PowerRanks to write it again.</li>
 * </ul>
 */
public final class TabNameGuard implements Listener {
    /** Territoria's team names: {@code tr_} plus the first 8 characters of the nation's UUID. */
    static final String TERRITORIA_TEAM_PREFIX = "tr_";
    private final PowerRanksBridge powerRanks;
    private final Logger logger;
    private JavaPlugin plugin;
    private boolean hooked;
    /** The tab name before mods touched it, for the event in flight. Main thread only. */
    private Object before;

    public TabNameGuard(PowerRanksBridge powerRanks, Logger logger) {
        this.powerRanks = powerRanks;
        this.logger = logger;
    }

    public void start(JavaPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        hookNeoForge();
        Bukkit.getScheduler().runTaskTimer(plugin, TabNameGuard::clearTerritoriaPrefixes, 1L, 1L);
    }

    /** Empties the prefix of every Territoria team. Cheap when nothing changed. */
    static void clearTerritoriaPrefixes() {
        for (Team team : Bukkit.getScoreboardManager().getMainScoreboard().getTeams()) {
            if (team.getName().startsWith(TERRITORIA_TEAM_PREFIX) && !team.getPrefix().isEmpty()) {
                team.setPrefix("");
            }
        }
    }

    public boolean isHooked() {
        return hooked;
    }

    private void hookNeoForge() {
        try {
            Class<?> neoForge = TerritoriaBridge.Live.find("net.neoforged.neoforge.common.NeoForge");
            Object bus = neoForge.getField("EVENT_BUS").get(null);
            Class<?> priority = TerritoriaBridge.Live.find("net.neoforged.bus.api.EventPriority");
            Class<?> event = TerritoriaBridge.Live.find(
                    "net.neoforged.neoforge.event.entity.player.PlayerEvent$TabListNameFormat");
            Method getName = event.getMethod("getDisplayName");
            Method setName = event.getMethod("setDisplayName", getName.getReturnType());
            Method addListener = TerritoriaBridge.Live.find("net.neoforged.bus.api.IEventBus")
                    .getMethod("addListener", priority, boolean.class, Class.class, Consumer.class);

            Consumer<Object> remember = e -> {
                try {
                    before = getName.invoke(e);
                } catch (ReflectiveOperationException ex) {
                    throw new IllegalStateException(ex);
                }
            };
            Consumer<Object> restore = e -> {
                try {
                    setName.invoke(e, before);
                } catch (ReflectiveOperationException ex) {
                    throw new IllegalStateException(ex);
                } finally {
                    before = null;
                }
            };
            addListener.invoke(bus, enumValue(priority, "HIGHEST"), true, event, remember);
            addListener.invoke(bus, enumValue(priority, "LOWEST"), true, event, restore);
            hooked = true;
            logger.info("Tab names: mods (Territoria) can no longer rewrite them; PowerRanks' stay.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            logger.warning("Could not hook NeoForge's tab name event, so Territoria may still rewrite "
                    + "tab names (" + e + ")");
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> type, String name) {
        return Enum.valueOf((Class) type, name);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && powerRanks.available()) {
                powerRanks.refreshTabName(player);
            }
        });
    }
}
