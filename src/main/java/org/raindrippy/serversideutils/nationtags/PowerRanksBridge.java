package org.raindrippy.serversideutils.nationtags;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * What nation tags need from PowerRanks. Reading goes through PowerRanks' own classes (it ships
 * no Maven artifact, hence reflection); writing goes through its console commands, which also
 * refresh the player's tab name.
 */
public interface PowerRanksBridge {
    /** Whether PowerRanks is there and readable. */
    boolean available();

    /** The usertags PowerRanks knows: key to text. */
    Map<String, String> usertags();

    /** The usertag keys a player has, or null if PowerRanks does not know the player. */
    Set<String> playerTags(UUID player);

    /** Runs {@code /powerranks <args>} as the console. */
    void command(String args);

    /** Has PowerRanks write the player's tab name again. */
    void refreshTabName(Player player);

    /** The bridge to the PowerRanks running on this server. */
    static PowerRanksBridge live(Logger logger) {
        return new Live(logger);
    }

    final class Live implements PowerRanksBridge {
        private final Logger logger;
        private ClassLoader loader;
        private MethodHandle getUsertagManager;
        private MethodHandle getInstance;
        private MethodHandle updateTablistName;
        private Method getMap;
        private Object playersApi;
        private Method getPlayer;
        private Method getUsertags;
        private boolean warned;

        Live(Logger logger) {
            this.logger = logger;
        }

        @Override
        public boolean available() {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("PowerRanks");
            if (plugin == null || !plugin.isEnabled()) {
                return false;
            }
            // A /reload or plugman reload gives PowerRanks a new class loader.
            if (plugin.getClass().getClassLoader() != loader) {
                try {
                    bind(plugin.getClass().getClassLoader());
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    loader = null;
                    if (!warned) {
                        warned = true;
                        logger.warning("Nation tags are off: this PowerRanks version does not have "
                                + "the classes they read (" + e + ")");
                    }
                    return false;
                }
            }
            return true;
        }

        private void bind(ClassLoader cl) throws ReflectiveOperationException {
            Class<?> main = Class.forName("nl.svenar.powerranks.bukkit.PowerRanks", false, cl);
            Class<?> configManager =
                    Class.forName("nl.svenar.powerranks.common.storage.PowerConfigManager", true, cl);
            // Not main.getMethod(): listing PowerRanks' methods loads every type they mention,
            // PlaceholderAPI's included, which fails when PlaceholderAPI is not installed.
            MethodHandle usertagManager = MethodHandles.publicLookup()
                    .findStatic(main, "getUsertagManager", MethodType.methodType(configManager));
            Method map = configManager.getMethod("getMap", String.class, Map.class);
            MethodHandle instance = MethodHandles.publicLookup()
                    .findStatic(main, "getInstance", MethodType.methodType(main));
            MethodHandle updateTab = MethodHandles.publicLookup()
                    .findVirtual(main, "updateTablistName", MethodType.methodType(void.class, Player.class));
            Class<?> api = Class.forName("nl.svenar.powerranks.api.PowerRanksAPI", true, cl);
            Object players = api.getMethod("getPlayersAPI").invoke(api.getConstructor().newInstance());
            Method player = players.getClass().getMethod("get", UUID.class);
            Method tags = Class.forName("nl.svenar.powerranks.common.structure.PRPlayer", true, cl)
                    .getMethod("getUsertags");
            getUsertagManager = usertagManager;
            getInstance = instance;
            updateTablistName = updateTab;
            getMap = map;
            playersApi = players;
            getPlayer = player;
            getUsertags = tags;
            loader = cl;
        }

        @Override
        public Map<String, String> usertags() {
            Map<String, String> out = new HashMap<>();
            try {
                Object manager = getUsertagManager.invoke();
                Object map = getMap.invoke(manager, "usertags", new HashMap<>());
                if (map instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
                }
            } catch (Throwable e) {
                throw new IllegalStateException("could not read PowerRanks usertags", e);
            }
            return out;
        }

        @Override
        public Set<String> playerTags(UUID player) {
            try {
                Object prPlayer = getPlayer.invoke(playersApi, player);
                if (prPlayer == null) {
                    return null;
                }
                Object tags = getUsertags.invoke(prPlayer);
                if (!(tags instanceof Set<?> set)) {
                    return null;
                }
                Set<String> out = new HashSet<>();
                set.forEach(t -> out.add(String.valueOf(t)));
                return out;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("could not read a player's PowerRanks usertags", e);
            }
        }

        @Override
        public void refreshTabName(Player player) {
            try {
                updateTablistName.invoke(getInstance.invoke(), player);
            } catch (Throwable e) {
                throw new IllegalStateException("could not refresh a PowerRanks tab name", e);
            }
        }

        @Override
        public void command(String args) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "powerranks " + args);
        }
    }
}
