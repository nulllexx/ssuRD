package org.raindrippy.serversideutils.nationtags;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * What nation tags need from the Territoria mod. Territoria is a NeoForge mod with no API for
 * Bukkit plugins, so this reaches its classes by reflection (Arclight lets plugins see mod
 * classes). Main thread only.
 */
public interface TerritoriaBridge {
    /** Whether Territoria is loaded and readable. */
    boolean available();

    /** The nation a player is active in, or null. */
    NationTags.Nation nationOf(UUID player);

    /** Every nation. */
    List<NationTags.Nation> nations();

    /** Whether a player may change their nation's settings (Territoria's SETTINGS permission). */
    boolean canManage(UUID player);

    static TerritoriaBridge live(Logger logger) {
        return new Live(logger);
    }

    final class Live implements TerritoriaBridge {
        private final Logger logger;
        private boolean bound;
        private boolean failed;
        private Method currentServer;
        private Method dataGet;
        private Method ofPlayer;
        private Method all;
        private Method id;
        private Method name;
        private Method color;
        private Method can;
        private Object settingsPermission;

        Live(Logger logger) {
            this.logger = logger;
        }

        @Override
        public boolean available() {
            if (bound) {
                return true;
            }
            if (failed) {
                return false;
            }
            try {
                bind();
                bound = true;
                logger.info("Nation tags: reading nations from the Territoria mod.");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                failed = true;
                logger.warning("Nation tags are off: the Territoria mod could not be read (" + e + ")");
            }
            return bound;
        }

        /** A NeoForge or mod class: tried through the plugin's loader, then the game's. */
        static Class<?> find(String name) throws ClassNotFoundException {
            try {
                return Class.forName(name, true, TerritoriaBridge.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                // Mod classes live in the game layer; the server thread's context loader sees it.
                return Class.forName(name, true, Thread.currentThread().getContextClassLoader());
            }
        }

        private void bind() throws ReflectiveOperationException {
            currentServer = find("net.neoforged.neoforge.server.ServerLifecycleHooks")
                    .getMethod("getCurrentServer");
            Class<?> data = find("com.territoria.country.CountryData");
            dataGet = data.getMethod("get", currentServer.getReturnType());
            ofPlayer = data.getMethod("ofPlayer", UUID.class);
            all = data.getMethod("all");
            Class<?> country = find("com.territoria.country.Country");
            id = country.getMethod("id");
            name = country.getMethod("name");
            color = country.getMethod("color");
            Class<?> permission = find("com.territoria.country.Permission");
            can = country.getMethod("can", UUID.class, permission);
            settingsPermission = permission.getMethod("valueOf", String.class).invoke(null, "SETTINGS");
        }

        private Object data() throws ReflectiveOperationException {
            Object server = currentServer.invoke(null);
            if (server == null) {
                throw new IllegalStateException("the server is not running");
            }
            return dataGet.invoke(null, server);
        }

        private NationTags.Nation toNation(Object country) throws ReflectiveOperationException {
            if (country == null) {
                return null;
            }
            return new NationTags.Nation((UUID) id.invoke(country), (String) name.invoke(country),
                    (Integer) color.invoke(country));
        }

        @Override
        public NationTags.Nation nationOf(UUID player) {
            try {
                return toNation(ofPlayer.invoke(data(), player));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("could not read a player's Territoria nation", e);
            }
        }

        @Override
        public List<NationTags.Nation> nations() {
            try {
                List<NationTags.Nation> out = new ArrayList<>();
                for (Object country : (Collection<?>) all.invoke(data())) {
                    out.add(toNation(country));
                }
                return out;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("could not read Territoria's nations", e);
            }
        }

        @Override
        public boolean canManage(UUID player) {
            try {
                Object country = ofPlayer.invoke(data(), player);
                return country != null && (Boolean) can.invoke(country, player, settingsPermission);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("could not read a player's Territoria role", e);
            }
        }
    }
}
