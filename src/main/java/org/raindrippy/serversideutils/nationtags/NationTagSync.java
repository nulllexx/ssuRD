package org.raindrippy.serversideutils.nationtags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Keeps each online player's PowerRanks usertag set to their Territoria nation, so the tab list
 * and chat show {@code [FSOD] STAFF ma_cix42} for everyone, in the hand-made style.
 *
 * <p>Our usertags are keyed {@code nation_<first 8 of the nation's UUID>}. A player in a nation
 * gets that one tag (any tag typed by hand is replaced); a player who left their nation loses ours
 * and keeps any others.
 *
 * <p>Commands: {@code /nationtags [sync]} for staff, and {@code /nationcolor <colour>} for anyone
 * whose Territoria role may change their nation's settings.
 */
public final class NationTagSync implements Listener {
    /** Every 5 seconds: joining, leaving or renaming a nation shows up within that. */
    private static final long PERIOD_TICKS = 100L;
    /** After a join, let PowerRanks' own join handling run first. */
    private static final long JOIN_DELAY_TICKS = 60L;
    /** Staff: /nationtags, and /nationcolor for any nation. */
    static final String STAFF_PERMISSION = "serversideutils.nationtags";

    /** An online player and their nation (null if none). */
    public record Online(String name, UUID uuid, NationTags.Nation nation) {
    }

    private final PowerRanksBridge powerRanks;
    private final TerritoriaBridge territoria;
    private final NationTagConfig config;
    private final Logger logger;
    private boolean warnedFailure;
    private JavaPlugin plugin;

    public NationTagSync(PowerRanksBridge powerRanks, TerritoriaBridge territoria,
                         NationTagConfig config, Logger logger) {
        this.powerRanks = powerRanks;
        this.territoria = territoria;
        this.config = config;
        this.logger = logger;
    }

    /** Starts the periodic sync, the join hook and the two commands. */
    public void start(JavaPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::syncNow, 40L, PERIOD_TICKS);
        plugin.getCommand("nationtags").setExecutor(new StatusCommand());
        ColourCommand colour = new ColourCommand();
        plugin.getCommand("nationcolor").setExecutor(colour);
        plugin.getCommand("nationcolor").setTabCompleter(colour);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(plugin, this::syncNow, JOIN_DELAY_TICKS);
    }

    private boolean ready() {
        return config.isEnabled() && powerRanks.available() && territoria.available();
    }

    /** Reads Territoria and brings PowerRanks in line. Main thread only. */
    public void syncNow() {
        config.refresh();
        if (!ready()) {
            return;
        }
        try {
            List<Online> players = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                players.add(new Online(player.getName(), player.getUniqueId(),
                        territoria.nationOf(player.getUniqueId())));
            }
            sync(players);
            warnedFailure = false;
        } catch (RuntimeException e) {
            if (!warnedFailure) {
                warnedFailure = true;
                logger.warning("Nation tags could not be synced: " + e);
            }
        }
    }

    /** Issues the PowerRanks commands that bring these players' usertags in line. */
    void sync(List<Online> players) {
        Map<String, String> defined = new HashMap<>();
        powerRanks.usertags().forEach((k, v) -> defined.put(k.toLowerCase(Locale.ROOT), v));

        // The usertags themselves: create new nations', update renamed or recoloured ones.
        Map<String, NationTags.Nation> nations = new LinkedHashMap<>();
        for (Online p : players) {
            if (p.nation() != null) {
                nations.putIfAbsent(p.nation().key(), p.nation());
            }
        }
        Set<String> retagged = new HashSet<>();
        for (NationTags.Nation nation : nations.values()) {
            String value = NationTags.usertagValue(config.tagFor(nation), config.colourFor(nation));
            String current = defined.get(nation.key().toLowerCase(Locale.ROOT));
            if (current == null) {
                powerRanks.command("createusertag " + nation.key() + " " + value);
            } else if (!current.equals(value)) {
                powerRanks.command("editusertag " + nation.key() + " " + value);
                // PowerRanks does not redraw tab names on an edit; setting the tag again does.
                retagged.add(nation.key());
            }
        }

        for (Online p : players) {
            Set<String> tags = powerRanks.playerTags(p.uuid());
            if (p.nation() != null) {
                String key = p.nation().key();
                boolean onlyOurs = tags != null && tags.size() == 1
                        && tags.iterator().next().equalsIgnoreCase(key);
                if (!onlyOurs || retagged.contains(key)) {
                    powerRanks.command("setusertag " + p.name() + " " + key);
                }
            } else if (tags != null) {
                for (String tag : tags) {
                    if (tag.toLowerCase(Locale.ROOT).startsWith(NationTags.KEY_PREFIX)) {
                        powerRanks.command("delusertag " + p.name() + " " + tag);
                    }
                }
            }
        }
    }

    private String preview(NationTags.Nation nation) {
        return ChatColor.translateAlternateColorCodes('&',
                NationTags.usertagValue(config.tagFor(nation), config.colourFor(nation)));
    }

    /** {@code /nationtags [sync]}: what nation tags see, or sync now. */
    private final class StatusCommand implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (args.length > 0 && args[0].equalsIgnoreCase("sync")) {
                syncNow();
                sender.sendMessage(ChatColor.GREEN + "Nation tags synced.");
                return true;
            }
            config.refresh();
            boolean pr = powerRanks.available();
            boolean tr = territoria.available();
            sender.sendMessage(ChatColor.GOLD + "Nation tags: "
                    + (config.isEnabled() ? "on" : "off (nation-tags.yml)")
                    + ", PowerRanks: " + (pr ? "found" : "missing")
                    + ", Territoria: " + (tr ? "found" : "missing"));
            if (!tr) {
                return true;
            }
            for (NationTags.Nation nation : territoria.nations()) {
                sender.sendMessage(preview(nation) + ChatColor.GRAY + " " + nation.name()
                        + " (" + nation.key() + ", colour "
                        + (config.hasPickedColour(nation.id()) ? "picked" : "from Territoria") + ")");
            }
            for (Player player : Bukkit.getOnlinePlayers()) {
                NationTags.Nation nation = territoria.nationOf(player.getUniqueId());
                sender.sendMessage(ChatColor.GRAY + player.getName() + ": "
                        + (nation == null ? "no nation" : nation.name())
                        + (pr ? ", usertags " + powerRanks.playerTags(player.getUniqueId()) : ""));
            }
            return true;
        }
    }

    /**
     * {@code /nationcolor <colour|reset>}: sets the colour of your nation's tag. Needs your
     * Territoria role to allow changing the nation's settings (leaders always can). Staff can add
     * a nation name to set any nation's.
     */
    private final class ColourCommand implements TabExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!ready()) {
                sender.sendMessage(ChatColor.RED + "Nation tags are not available right now.");
                return true;
            }
            if (args.length == 0) {
                sender.sendMessage(ChatColor.YELLOW + "Usage: /" + label + " <colour|reset>"
                        + (sender.hasPermission(STAFF_PERMISSION) ? " [nation]" : ""));
                sender.sendMessage(ChatColor.GRAY + "Colours: " + colourList());
                return true;
            }

            NationTags.Nation nation;
            if (args.length > 1) {
                if (!sender.hasPermission(STAFF_PERMISSION)) {
                    sender.sendMessage(ChatColor.RED + "You can only change your own nation's colour.");
                    return true;
                }
                String wanted = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
                nation = territoria.nations().stream()
                        .filter(n -> n.name().equalsIgnoreCase(wanted)).findFirst().orElse(null);
                if (nation == null) {
                    sender.sendMessage(ChatColor.RED + "No nation is called " + wanted + ".");
                    return true;
                }
            } else {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("From the console, add the nation: /" + label + " <colour> <nation>");
                    return true;
                }
                nation = territoria.nationOf(player.getUniqueId());
                if (nation == null) {
                    sender.sendMessage(ChatColor.RED + "You are not in a nation.");
                    return true;
                }
                if (!territoria.canManage(player.getUniqueId()) && !sender.hasPermission(STAFF_PERMISSION)) {
                    sender.sendMessage(ChatColor.RED + "Only your nation's leader, or a role allowed "
                            + "to change its settings, can pick the tag colour.");
                    return true;
                }
            }

            char code;
            if (args[0].equalsIgnoreCase("reset")) {
                code = 0;
            } else {
                code = NationTags.parseColour(args[0]);
                if (code == 0) {
                    sender.sendMessage(ChatColor.RED + "Unknown colour '" + args[0] + "'. Colours: "
                            + colourList());
                    return true;
                }
            }
            config.setColour(nation.id(), code);
            syncNow();
            sender.sendMessage(ChatColor.GREEN + nation.name() + "'s tag is now " + preview(nation)
                    + ChatColor.GREEN + (code == 0 ? " (back to the nation's own colour)." : "."));
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            List<String> out = new ArrayList<>();
            if (args.length == 1) {
                List<String> options = new ArrayList<>(NationTags.colourNames());
                options.add("reset");
                for (String option : options) {
                    if (option.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                        out.add(option);
                    }
                }
            } else if (args.length == 2 && sender.hasPermission(STAFF_PERMISSION) && territoria.available()) {
                for (NationTags.Nation n : territoria.nations()) {
                    if (n.name().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) {
                        out.add(n.name());
                    }
                }
            }
            return out;
        }

        private String colourList() {
            StringBuilder out = new StringBuilder();
            for (String name : NationTags.colourNames()) {
                if (out.length() > 0) {
                    out.append(ChatColor.GRAY).append(", ");
                }
                out.append(ChatColor.getByChar(NationTags.parseColour(name))).append(name);
            }
            return out.toString();
        }
    }
}
