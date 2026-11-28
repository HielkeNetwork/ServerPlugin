package io.github.hielkemaps.serverplugin.trainingmode;

import io.github.hielkemaps.serverplugin.Main;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Takes players out of training mode once they no longer have access (rank or training-mode subscription expired).
 * <p>
 * Access is only checked by the Proxy when the command is used, while training mode itself is just the
 * {@code training_mode} scoreboard tag, which persists. So a player whose access expires stays in training mode
 * forever. This checks every player with the tag on join and every {@code check-interval-seconds}, and runs the
 * datapack's leave function for those who lack all {@code access-permissions}. Players with access are untouched.
 * <p>
 * With {@code enabled: false} training mode is off on this server: the {@code blocked-commands} that turn it on are
 * refused before they run, and anyone who still has the tag (OPs too) is taken out, checked every second.
 */
public final class TrainingModeGuard implements Listener {
    private static final String TAG = "training_mode";

    /** Players whose leave function ran but still had the tag (e.g. the map has no such function); warned once. */
    private final Set<UUID> warned = new HashSet<>();
    private int taskId = -1;

    public void start() {
        stop();
        FileConfiguration config = Main.getInstance().getConfig();
        long interval;
        if (!config.getBoolean("training-mode.enabled", true)) {
            interval = 20L; // disabled on this server: catch anyone entering it within a second
        } else if (config.getBoolean("training-mode.kick-expired-players", true)) {
            interval = Math.max(5, config.getLong("training-mode.check-interval-seconds", 30)) * 20L;
        } else {
            return;
        }
        taskId = Bukkit.getScheduler().scheduleSyncRepeatingTask(Main.getInstance(),
                () -> Bukkit.getOnlinePlayers().forEach(this::check), interval, interval);
    }

    public void stop() {
        if (taskId != -1) Bukkit.getScheduler().cancelTask(taskId);
        taskId = -1;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player player = e.getPlayer();
        if (taskId == -1) return; // nothing to check on this server
        // Short delay so the map's own join logic and the player's tags/permissions are settled.
        long delay = Math.max(1, Main.getInstance().getConfig().getLong("training-mode.join-delay-ticks", 40));
        Bukkit.getScheduler().runTaskLater(Main.getInstance(), () -> {
            if (player.isOnline()) check(player);
        }, delay);
    }

    /** With training mode disabled, refuse the commands that turn it on, so its in-game commands never run. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        FileConfiguration config = Main.getInstance().getConfig();
        if (config.getBoolean("training-mode.enabled", true)) return;

        String cmd = e.getMessage().trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (cmd.startsWith("/")) cmd = cmd.substring(1);
        int space = cmd.indexOf(' ');
        String label = space == -1 ? cmd : cmd.substring(0, space);
        int colon = label.indexOf(':');
        if (colon != -1) cmd = cmd.substring(colon + 1); // minecraft:trigger -> trigger

        for (String blocked : config.getStringList("training-mode.blocked-commands")) {
            String b = blocked.trim().toLowerCase(Locale.ROOT);
            if (b.startsWith("/")) b = b.substring(1);
            if (b.isEmpty()) continue;
            if (cmd.equals(b) || cmd.startsWith(b + " ")) {
                e.setCancelled(true);
                String msg = config.getString("training-mode.disabled-message", "");
                if (!msg.isEmpty()) e.getPlayer().sendMessage(MiniMessage.miniMessage().deserialize(msg));
                return;
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        warned.remove(e.getPlayer().getUniqueId());
    }

    private void check(Player player) {
        if (!player.getScoreboardTags().contains(TAG)) return;
        FileConfiguration config = Main.getInstance().getConfig();
        boolean disabled = !config.getBoolean("training-mode.enabled", true);
        if (!disabled && (!config.getBoolean("training-mode.kick-expired-players", true) || hasAccess(player))) return;

        String function = config.getString("training-mode.leave-function", "trainingmode:leave");
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "execute as " + player.getUniqueId() + " at @s run function " + function);

        if (player.getScoreboardTags().contains(TAG)) {
            if (warned.add(player.getUniqueId())) {
                Main.getInstance().getLogger().warning(player.getName() + " lost training mode access, but still has the "
                        + TAG + " tag after running function " + function + ". Does this map have that function?");
            }
            return;
        }

        Main.getInstance().getLogger().info("Took " + player.getName() + " out of training mode ("
                + (disabled ? "disabled on this server" : "no access anymore") + ")");
        String msg = config.getString(disabled ? "training-mode.disabled-message" : "training-mode.expired-message", "");
        if (!msg.isEmpty()) player.sendMessage(MiniMessage.miniMessage().deserialize(msg));
    }

    private static boolean hasAccess(Player player) {
        if (player.isOp()) return true;
        List<String> perms = Main.getInstance().getConfig().getStringList("training-mode.access-permissions");
        if (perms.isEmpty()) return true; // nothing configured: never kick anyone
        for (String perm : perms) {
            if (player.hasPermission(perm)) return true;
        }
        return false;
    }
}
