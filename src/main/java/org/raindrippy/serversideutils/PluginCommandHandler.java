package org.raindrippy.serversideutils;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public class PluginCommandHandler implements CommandExecutor {
    private final WarningsManager warningsManager;
    private final ScoreboardService scoreboardService;
    private final ConfigManager configManager;
    private final PendingPaymentsManager pendingPaymentsManager;
    private final CredentialsManager credentialsManager;
    private final AuthService authService;
    private final Economy econ;
    /** Whether the economy is on right now (the admin panel's toggle, see {@link EconomyToggle}). */
    private final BooleanSupplier digitalEconomyEnabled;
    private final CombatLogManager combatLogManager;
    private final TickMonitor tickMonitor;

    public PluginCommandHandler(WarningsManager warningsManager,
                                ScoreboardService scoreboardService,
                                ConfigManager configManager,
                                PendingPaymentsManager pendingPaymentsManager,
                                CombatLogManager combatLogManager,
                                CredentialsManager credentialsManager,
                                AuthService authService,
                                Economy econ,
                                BooleanSupplier digitalEconomyEnabled,
                                TickMonitor tickMonitor) {
        this.warningsManager = warningsManager;
        this.scoreboardService = scoreboardService;
        this.configManager = configManager;
        this.pendingPaymentsManager = pendingPaymentsManager;
        this.credentialsManager = credentialsManager;
        this.authService = authService;
        this.econ = econ;
        this.digitalEconomyEnabled = digitalEconomyEnabled;
        this.combatLogManager = combatLogManager;
        this.tickMonitor = tickMonitor;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // /unlink is staff maintenance and takes a target by name, so it works from the console
        // too -- unlike the rest, which act on the sender.
        if ("unlink".equals(command.getName().toLowerCase())) {
            return handleUnlink(sender, args);
        }
        if ("removestrike".equals(command.getName().toLowerCase())) {
            return handleRemoveStrike(sender, args);
        }
        if ("ping".equals(command.getName().toLowerCase())) {
            return handlePing(sender, args);
        }
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "This command can only be run by a player.");
            return true;
        }
        Player player = (Player) sender;
        String name = command.getName().toLowerCase();

        switch (name) {
            case "eventhub":
                return handleTeleport(player, name);
            case "return":
                return handleReturn(player);
            case "togglescoreboard":
                scoreboardService.toggle(player);
                return true;
            case "sendmoney":
                return handleSendMoney(player, args);
            case "warn":
                return handleWarn(sender, args);
            case "getwarnings":
                return handleGetWarnings(sender, args);
            case "removewarning":
                return handleRemoveWarning(sender, args);
            case "clearwarnings":
                return handleClearWarnings(sender, args);
            case "owarn":
                return handleOwarn(sender, args);
            case "oclearwarnings":
                return handleOclearWarnings(sender, args);
            case "oremovewarning":
                return handleOremoveWarning(sender, args);
            case "sync":
                // Handled silently in event listener
                return true;
            case "setcounter":
                return handleSetCounter(sender, args);
            case "lsrev":
                return handleLsRev(sender, args);
            default:
                return true;
        }
    }

    private boolean handleTeleport(Player player, String cmdName) {
        String worldName = cmdName.equals("eventhub") ? "eventhub" : "world";
        String consoleCommand = "mvtp " + player.getName() + " " + worldName;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), consoleCommand);
        player.sendMessage(ChatColor.GREEN + "Teleporting you to " + worldName + "...");
        return true;
    }

    private boolean handleReturn(Player player) {
        Location bedSpawn = player.getRespawnLocation();
        if (bedSpawn != null) {
            player.teleport(bedSpawn);
            player.sendMessage(ChatColor.GREEN + "Teleporting you to your home.");
        } else {
            World mainWorld = Bukkit.getWorld("world");
            if (mainWorld != null) {
                player.teleport(mainWorld.getSpawnLocation());
                player.sendMessage(ChatColor.GREEN + "You don't have a home set. Teleporting you to the world spawn.");
            } else {
                player.sendMessage(ChatColor.RED + "The main world could not be found. Please contact an administrator.");
            }
        }
        return true;
    }

    private boolean handlePing(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.ping")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length > 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /ping [player]");
            return true;
        }

        if (args.length == 1) {
            boolean self = sender instanceof Player && sender.getName().equalsIgnoreCase(args[0]);
            if (!self && !sender.hasPermission("serversideutils.ping.others")) {
                sender.sendMessage(ChatColor.RED + "You don't have permission to check other players' ping.");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + args[0] + " is not online.");
                return true;
            }
            sender.sendMessage(ChatColor.GOLD + (self ? "Your ping: " : target.getName() + "'s ping: ")
                    + formatPing(target.getPing()));
        } else if (sender instanceof Player) {
            sender.sendMessage(ChatColor.GOLD + "Your ping: " + formatPing(((Player) sender).getPing()));
        }

        sender.sendMessage(serverStatusLine());
        return true;
    }

    private String serverStatusLine() {
        StringBuilder line = new StringBuilder(ChatColor.GOLD + "Server: " + ChatColor.GRAY + "TPS ");
        int[] windows = {5, 60, 300};
        for (int i = 0; i < windows.length; i++) {
            if (i > 0) line.append(ChatColor.GRAY).append(", ");
            OptionalDouble tps = tickMonitor.getTps(windows[i]);
            line.append(tps.isPresent()
                    ? tpsColor(tps.getAsDouble()) + String.format("%.1f", tps.getAsDouble())
                    : ChatColor.GRAY + "--");
        }
        line.append(ChatColor.GRAY).append(" (5s, 1m, 5m) | MSPT ");
        OptionalDouble mspt = tickMonitor.getMspt();
        line.append(mspt.isPresent()
                ? msptColor(mspt.getAsDouble()) + String.format("%.1fms", mspt.getAsDouble())
                : ChatColor.GRAY + "n/a");
        return line.toString();
    }

    private static String formatPing(int ping) {
        return pingColor(ping) + "" + ping + "ms";
    }

    static ChatColor pingColor(int ping) {
        if (ping < 100) return ChatColor.GREEN;
        if (ping < 250) return ChatColor.YELLOW;
        return ChatColor.RED;
    }

    static ChatColor tpsColor(double tps) {
        if (tps >= 18.0) return ChatColor.GREEN;
        if (tps >= 15.0) return ChatColor.YELLOW;
        return ChatColor.RED;
    }

    static ChatColor msptColor(double mspt) {
        if (mspt <= 40.0) return ChatColor.GREEN;
        if (mspt <= 50.0) return ChatColor.YELLOW;
        return ChatColor.RED;
    }

    private boolean handleRemoveStrike(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.removestrike")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length < 1 || args.length > 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /removestrike <player> [number|all]");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        String name = target.getName() != null ? target.getName() : args[0];

        int count = combatLogManager.getStrikes(uuid);
        if (count == 0) {
            sender.sendMessage(ChatColor.YELLOW + name + " has no combat-log strikes.");
            return true;
        }

        Map<UUID, List<String>> warningsMap = warningsManager.getWarnings();
        List<String> warnings = warningsMap.getOrDefault(uuid, new ArrayList<>());
        String arg = args.length == 2 ? args[1].toLowerCase() : null;

        int warningsRemoved;
        String summary;
        if ("all".equals(arg)) {
            combatLogManager.clearStrikes(uuid);
            warningsRemoved = CombatLogManager.removeAllStrikeWarnings(warnings);
            summary = "all " + count + " combat-log strike(s)";
        } else {
            int strike;
            if (arg == null) {
                strike = count;
            } else {
                try {
                    strike = Integer.parseInt(arg);
                } catch (NumberFormatException e) {
                    sender.sendMessage(ChatColor.RED + "Strike must be a number or 'all'.");
                    return true;
                }
            }
            if (!combatLogManager.removeStrike(uuid, strike)) {
                sender.sendMessage(ChatColor.RED + "Invalid strike number. " + name
                        + " has strike(s) 1-" + count + ".");
                return true;
            }
            warningsRemoved = CombatLogManager.removeStrikeWarning(warnings, strike);
            summary = "combat-log strike #" + strike;
        }

        if (warnings.isEmpty()) warningsMap.remove(uuid);
        warningsManager.save();

        int remaining = combatLogManager.getStrikes(uuid);
        sender.sendMessage(ChatColor.GREEN + "Removed " + summary + " from " + name
                + " (" + warningsRemoved + " warning(s) removed, " + remaining + " strike(s) left).");
        if (warningsRemoved == 0) {
            // The warning may have been cleared by hand already; the strike count is still fixed.
            sender.sendMessage(ChatColor.GRAY + "No matching warning was found; it may already have been removed.");
        }
        Bukkit.getLogger().info("[ServerSideUtils] " + sender.getName() + " removed " + summary
                + " from " + name + "; " + remaining + " strike(s) remain.");

        Player online = target.getPlayer();
        if (online != null && online.isOnline()) {
            online.sendMessage(ChatColor.GREEN + "A combat-log strike on your record was removed by staff.");
        }
        return true;
    }

    private boolean handleSendMoney(Player player, String[] args) {
        boolean economyOn = digitalEconomyEnabled.getAsBoolean();
        if (args.length != 2) {
            String message = "Usage: /sendmoney <player> <amount>";
            if (!economyOn) {
                message = "Digital economy is disabled, however the correct command usage would be: /sendmoney <player> <amount>";
            }
            player.sendMessage(ChatColor.RED + message);
            return true;
        }
        if (!economyOn) {
            player.sendMessage(ChatColor.RED + "Digital economy is disabled.");
            return true;
        }
        // Fall back to a player who has joined before, so senders don't have to care whether the
        // target is currently online. Offline recipients are credited immediately and told on join.
        Player onlineTarget = Bukkit.getPlayer(args[0]);
        OfflinePlayer targetPlayer = onlineTarget != null ? onlineTarget : findOfflinePlayer(args[0]);
        if (targetPlayer == null) {
            player.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        if (targetPlayer.getUniqueId().equals(player.getUniqueId())) {
            player.sendMessage(ChatColor.RED + "You can't send money to yourself.");
            return true;
        }
        try {
            double amount = Double.parseDouble(args[1]);
            // "NaN" and "Infinity" parse fine but slip past every comparison below.
            if (!Double.isFinite(amount)) {
                player.sendMessage(ChatColor.RED + "Invalid amount. Please enter a valid number.");
                return true;
            }
            if (amount <= 0) {
                player.sendMessage(ChatColor.RED + "Amount must be greater than 0.");
                return true;
            }
            if (econ.getBalance(player) < amount) {
                player.sendMessage(ChatColor.RED + "You don't have enough balance to send this amount.");
                return true;
            }
            EconomyResponse withdrawResponse = econ.withdrawPlayer(player, amount);
            if (!withdrawResponse.transactionSuccess()) {
                player.sendMessage(ChatColor.RED + "Transaction failed: " + withdrawResponse.errorMessage);
                return true;
            }
            EconomyResponse depositResponse = econ.depositPlayer(targetPlayer, amount);
            if (!depositResponse.transactionSuccess()) {
                econ.depositPlayer(player, amount);
                player.sendMessage(ChatColor.RED + "Transaction failed: " + depositResponse.errorMessage);
                return true;
            }
            String targetName = targetPlayer.getName() != null ? targetPlayer.getName() : args[0];
            if (onlineTarget != null) {
                player.sendMessage(ChatColor.GREEN + "You have successfully sent $" + formatAmount(amount)
                        + " to " + targetName + ".");
                onlineTarget.sendMessage(ChatColor.GREEN + "You have received $" + formatAmount(amount)
                        + " from " + player.getName() + ".");
            } else {
                // Balance already moved; only the chat notice waits for them to log back in.
                pendingPaymentsManager.record(targetPlayer.getUniqueId(), player.getName(), amount);
                player.sendMessage(ChatColor.GREEN + "You have successfully sent $" + formatAmount(amount)
                        + " to " + targetName + ". They are offline and will be notified when they next log in.");
            }
        } catch (NumberFormatException e) {
            player.sendMessage(ChatColor.RED + "Invalid amount. Please enter a valid number.");
        }
        return true;
    }

    private boolean handleWarn(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.warn")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /warn <player> <reason>");
            return true;
        }
        Player target = Bukkit.getPlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        String reason = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        Map<UUID, List<String>> warnings = warningsManager.getWarnings();
        warnings.computeIfAbsent(uuid, k -> new ArrayList<>()).add(reason);
        warningsManager.save();
        sender.sendMessage(ChatColor.YELLOW + "Warned " + target.getName() + " for: " + reason);
        target.sendMessage(ChatColor.RED + "You have been warned by an admin for: " + reason);
        return true;
    }

    private boolean handleGetWarnings(CommandSender sender, String[] args) {
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /getwarnings <player>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player " + args[0] + " not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        List<String> warnings = warningsManager.getWarnings().get(uuid);
        if (warnings == null || warnings.isEmpty()) {
            sender.sendMessage(ChatColor.GREEN + target.getName() + " has no warnings.");
        } else {
            sender.sendMessage(ChatColor.GOLD + target.getName() + "'s Warnings:");
            for (int i = 0; i < warnings.size(); i++) {
                sender.sendMessage(ChatColor.GRAY + String.valueOf(i + 1) + ". " + warnings.get(i));
            }
        }
        return true;
    }

    private boolean handleRemoveWarning(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.removewarning")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length != 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /removewarning <player> <index>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        Map<UUID, List<String>> warningsMap = warningsManager.getWarnings();
        List<String> warnings = warningsMap.get(uuid);
        if (warnings == null || warnings.isEmpty()) {
            sender.sendMessage(ChatColor.RED + "This player has no warnings.");
            return true;
        }
        try {
            int index = Integer.parseInt(args[1]) - 1;
            if (index < 0 || index >= warnings.size()) {
                sender.sendMessage(ChatColor.RED + "Invalid warning number.");
                return true;
            }
            String removed = warnings.remove(index);
            if (warnings.isEmpty()) warningsMap.remove(uuid);
            warningsManager.save();
            sender.sendMessage(ChatColor.GREEN + "Removed warning: " + removed);
        } catch (NumberFormatException e) {
            sender.sendMessage(ChatColor.RED + "Invalid number.");
        }
        return true;
    }

    private boolean handleClearWarnings(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.clearwarnings")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /clearwarnings <player>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        if (warningsManager.getWarnings().remove(uuid) != null) {
            warningsManager.save();
            sender.sendMessage(ChatColor.GREEN + "Cleared all warnings for " + target.getName());
        } else {
            sender.sendMessage(ChatColor.YELLOW + "No warnings to clear.");
        }
        return true;
    }

    /**
     * Clears the RainDrippy account a character is bound to, so the next /sync may bind a
     * different one. This is the only way a character legitimately changes hands, and it is
     * therefore also the one action that could be used to take one over -- so it is op-gated and
     * logged with who did it.
     */
    private boolean handleUnlink(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.unlink")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /unlink <player>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player not found.");
            return true;
        }

        UUID uuid = target.getUniqueId();
        Map<UUID, org.json.simple.JSONObject> credentials = credentialsManager.getCredentials();
        org.json.simple.JSONObject creds = credentials.get(uuid);
        if (creds == null) {
            sender.sendMessage(ChatColor.YELLOW + target.getName() + " is not linked to any account.");
            return true;
        }

        String previous = (String) creds.get("username");
        credentials.remove(uuid);
        credentialsManager.save();
        Bukkit.getLogger().warning("[ServerSideUtils] " + sender.getName() + " unlinked "
                + target.getName() + " from RainDrippy account '" + previous + "'.");
        sender.sendMessage(ChatColor.GREEN + "Unlinked " + target.getName() + " from '" + previous
                + "'. The next /sync on that character will bind a new account.");

        // If they are online they are no longer verified, so hold them until they sync again.
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline() && !authService.isFrozen(uuid)) {
            authService.freezePlayer(online,
                    "Your account link was reset by staff. Please sign in again.");
        }
        return true;
    }

    private boolean handleOwarn(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.owarn")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /owarn <player> <reason>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Offline player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        String reason = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        Map<UUID, List<String>> warnings = warningsManager.getWarnings();
        warnings.computeIfAbsent(uuid, k -> new ArrayList<>()).add(reason);
        warningsManager.save();
        sender.sendMessage(ChatColor.GREEN + "Warned offline player " + target.getName() + " for: " + ChatColor.WHITE + reason);
        return true;
    }

    private boolean handleOclearWarnings(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.oclearwarnings")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /oclearwarnings <player>");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Offline player not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        if (warningsManager.getWarnings().remove(uuid) != null) {
            warningsManager.save();
            sender.sendMessage(ChatColor.GREEN + "Cleared all warnings for offline player " + target.getName());
        } else {
            sender.sendMessage(ChatColor.YELLOW + target.getName() + " has no warnings to clear.");
        }
        return true;
    }

    private boolean handleOremoveWarning(CommandSender sender, String[] args) {
        if (!sender.hasPermission("serversideutils.oremovewarning")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        if (args.length != 2) {
            sender.sendMessage(ChatColor.RED + "Usage: /oremovewarning <player> <warning number>");
            return true;
        }
        int warningIndex;
        try {
            warningIndex = Integer.parseInt(args[1]) - 1;
        } catch (NumberFormatException e) {
            sender.sendMessage(ChatColor.RED + "Warning number must be a valid integer.");
            return true;
        }
        OfflinePlayer target = findOfflinePlayer(args[0]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Player " + args[0] + " not found.");
            return true;
        }
        UUID uuid = target.getUniqueId();
        Map<UUID, List<String>> warningsMap = warningsManager.getWarnings();
        List<String> warnings = warningsMap.get(uuid);
        if (warnings == null || warnings.isEmpty()) {
            sender.sendMessage(ChatColor.RED + target.getName() + " has no warnings.");
            return true;
        }
        if (warningIndex < 0 || warningIndex >= warnings.size()) {
            sender.sendMessage(ChatColor.RED + "Invalid warning number.");
            return true;
        }
        String removed = warnings.remove(warningIndex);
        if (warnings.isEmpty()) warningsMap.remove(uuid);
        warningsManager.save();
        sender.sendMessage(ChatColor.GREEN + "Removed warning from offline player: " + removed);
        return true;
    }

    private boolean handleSetCounter(CommandSender sender, String[] args) {
        if (args.length != 1) {
            sender.sendMessage("Usage: /setcounter <true|false>");
            return true;
        }
        if (!sender.hasPermission("serversideutils.setcounter")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        String arg = args[0].toLowerCase();
        if (arg.equals("true")) {
            configManager.saveTracking(true);
            sender.sendMessage(ChatColor.GREEN + "Player count tracking enabled.");
        } else if (arg.equals("false")) {
            configManager.saveTracking(false);
            sender.sendMessage(ChatColor.GREEN + "Player count tracking disabled.");
        } else {
            sender.sendMessage(ChatColor.RED + "Invalid argument. Use true or false.");
        }
        return true;
    }

    private boolean handleLsRev(CommandSender sender, String[] args) {
        if (args.length != 1) {
            sender.sendMessage("Usage: /lsrev <true|false>");
            return true;
        }
        if (!sender.hasPermission("serversideutils.lsrev")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to use this command.");
            return true;
        }
        String arg = args[0].toLowerCase();
        if (arg.equals("true")) {
            configManager.saveLsRev(true);
            sender.sendMessage(ChatColor.GREEN + "LifeSteal revive system enabled.");
        } else if (arg.equals("false")) {
            configManager.saveLsRev(false);
            sender.sendMessage(ChatColor.GREEN + "LifeSteal revive system disabled.");
        } else {
            sender.sendMessage(ChatColor.RED + "Invalid argument. Use true or false.");
        }
        return true;
    }

    /** Renders a currency amount the same way the scoreboard does, e.g. {@code 1,234.50}. */
    static String formatAmount(double amount) {
        return String.format("%,.2f", amount);
    }

    private OfflinePlayer findOfflinePlayer(String name) {
        for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
            if (op.getName() != null && op.getName().equalsIgnoreCase(name)) {
                return op;
            }
        }
        return null;
    }
}
