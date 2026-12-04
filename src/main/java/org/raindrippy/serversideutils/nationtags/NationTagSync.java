package org.raindrippy.serversideutils.nationtags;

import java.util.ArrayList;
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
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * Keeps each online player's PowerRanks usertag set to their Territoria nation, so the tab list
 * and chat show {@code [FSOD] STAFF ma_cix42} for everyone, in the hand-made style.
 *
 * <p>Territoria puts nation members in its own scoreboard teams and leaves their tab name alone,
 * unless another plugin has put them in a different team: then it overwrites the tab name with the
 * full nation name. PowerRanks' tab sorting does exactly that, so it must be off
 * ({@code sorting.enabled: false} in {@code plugins/PowerRanks/tablist.yml}); this warns if not.
 *
 * <p>Our usertags are keyed {@code nation_<id>}. A player in a nation gets that one tag (any tag
 * typed by hand is replaced); a player who left their nation loses ours and keeps any others.
 */
public final class NationTagSync implements Listener, CommandExecutor {
    /** Every 5 seconds: joining, leaving or renaming a nation shows up within that. */
    private static final long PERIOD_TICKS = 100L;
    /** After a join, give Territoria's own login sync and PowerRanks' join handling time to run. */
    private static final long JOIN_DELAY_TICKS = 60L;

    /**
     * An online player as the scoreboard shows them.
     *
     * @param nation      their nation, or null if they have none
     * @param foreignTeam the name of a non-Territoria team holding them, or null. Their nation is
     *                    then unknown and they are left alone.
     */
    public record Online(String name, UUID uuid, NationTags.Nation nation, String foreignTeam) {
    }

    private final PowerRanksBridge powerRanks;
    private final NationTagConfig config;
    private final Logger logger;
    private boolean warnedForeignTeam;
    private boolean warnedFailure;
    private JavaPlugin plugin;

    public NationTagSync(PowerRanksBridge powerRanks, NationTagConfig config, Logger logger) {
        this.powerRanks = powerRanks;
        this.config = config;
        this.logger = logger;
    }

    /** Starts the periodic sync and the join hook. */
    public void start(JavaPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::syncNow, 40L, PERIOD_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(plugin, this::syncNow, JOIN_DELAY_TICKS);
    }

    /**
     * {@code /nationtags [sync]}: what nation tags see (every Territoria team, and each online
     * player's team and usertags), or sync now.
     */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("sync")) {
            syncNow();
            sender.sendMessage(ChatColor.GREEN + "Nation tags synced.");
            return true;
        }
        config.refresh();
        boolean pr = powerRanks.available();
        sender.sendMessage(ChatColor.GOLD + "Nation tags: " + (config.isEnabled() ? "on" : "off (nation-tags.yml)")
                + ChatColor.GOLD + ", PowerRanks: " + (pr ? "found" : "missing or unreadable"));
        Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
        for (Team team : main.getTeams()) {
            if (!team.getName().startsWith(NationTags.TEAM_PREFIX)) {
                continue;
            }
            NationTags.Nation nation = NationTags.parseTeam(team.getName(), team.getPrefix());
            String shown = nation == null ? ChatColor.RED + "unreadable prefix"
                    : ChatColor.translateAlternateColorCodes('&', NationTags.usertagValue(
                            config.tagFor(nation), config.colourFor(nation)))
                    + ChatColor.GRAY + " " + nation.name();
            sender.sendMessage(ChatColor.GRAY + team.getName() + " " + shown + ChatColor.GRAY
                    + " prefix=" + team.getPrefix().replace('\u00a7', '&')
                    + " members=" + team.getEntries());
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            Team team = main.getEntryTeam(player.getName());
            sender.sendMessage(ChatColor.GRAY + player.getName() + ": team="
                    + (team == null ? "none" : team.getName())
                    + (pr ? " usertags=" + powerRanks.playerTags(player.getUniqueId()) : ""));
        }
        return true;
    }

    /** Reads the scoreboard and brings PowerRanks in line. Main thread only. */
    public void syncNow() {
        config.refresh();
        if (!config.isEnabled() || !powerRanks.available()) {
            return;
        }
        try {
            sync(readOnlinePlayers());
            warnedFailure = false;
        } catch (RuntimeException e) {
            if (!warnedFailure) {
                warnedFailure = true;
                logger.warning("Nation tags could not be synced: " + e);
            }
        }
    }

    private static List<Online> readOnlinePlayers() {
        Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
        List<Online> out = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Team team = main.getEntryTeam(player.getName());
            NationTags.Nation nation = null;
            String foreign = null;
            if (team != null) {
                if (team.getName().startsWith(NationTags.TEAM_PREFIX)) {
                    nation = NationTags.parseTeam(team.getName(), team.getPrefix());
                } else {
                    foreign = team.getName();
                }
            }
            out.add(new Online(player.getName(), player.getUniqueId(), nation, foreign));
        }
        return out;
    }

    /** Issues the PowerRanks commands that bring these players' usertags in line. */
    void sync(List<Online> players) {
        Map<String, String> defined = lowerKeys(powerRanks.usertags());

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
            if (p.foreignTeam() != null) {
                warnForeignTeam(p);
                continue;
            }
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

    private void warnForeignTeam(Online p) {
        if (warnedForeignTeam) {
            return;
        }
        warnedForeignTeam = true;
        logger.warning(p.name() + " is in scoreboard team '" + p.foreignTeam() + "', so Territoria "
                + "cannot put them in their nation's team and overwrites their tab name. Nation tags "
                + "skip such players. If that team is PowerRanks' tab sorting (named like 0-Owner), "
                + "set sorting.enabled: false in plugins/PowerRanks/tablist.yml, restart, and "
                + "remove the leftover teams with /team remove <name>.");
    }

    private static Map<String, String> lowerKeys(Map<String, String> map) {
        Map<String, String> out = new HashMap<>();
        map.forEach((k, v) -> out.put(k.toLowerCase(Locale.ROOT), v));
        return out;
    }
}
