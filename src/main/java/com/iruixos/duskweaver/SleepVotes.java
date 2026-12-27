package com.iruixos.duskweaver;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SleepVotes implements Listener {
    record Vote(int eligible, int sleeping, int required) {
        boolean passed() { return sleeping >= required; }
    }

    private final Plugin plugin;
    private final AfkProvider provider = new AfkProvider();
    private final Map<UUID, Long> activity = new HashMap<>();

    SleepVotes(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) activity.put(player.getUniqueId(), now);
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    Vote count(List<Player> players, int percentage, DuskweaverSettings.Sleep settings, long now, boolean status) {
        int sleeping = 0;
        for (Player player : players) {
            if (player.isSleeping() && player.getGameMode() != GameMode.SPECTATOR) sleeping++;
        }
        // The status command always needs a full count. The scheduler often needs no AFK lookups.
        if (!status && (sleeping == 0 || settings.voting() == DuskweaverSettings.Voting.SINGLE))
            return new Vote(sleeping, sleeping, 1);
        boolean suite = settings.suiteAfk() && provider.active();
        int eligible = sleeping;
        for (Player player : players) {
            if (player.isSleeping() || player.getGameMode() == GameMode.SPECTATOR) continue;
            UUID id = player.getUniqueId();
            Boolean afk = suite ? provider.isAfk(id) : null;
            if (afk != null ? !afk : settings.idleMillis() == 0
                    || now - activity.getOrDefault(id, now) <= settings.idleMillis()) eligible++;
        }
        return new Vote(eligible, sleeping, settings.voting().required(eligible, percentage));
    }

    private void active(Player player) {
        activity.put(player.getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { activity.remove(event.getPlayer().getUniqueId()); }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) { active(event.getPlayer()); }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) { active(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) active(player);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var from = event.getFrom();
        var to = event.getTo();
        if (to == null) return;
        if (from.getYaw() != to.getYaw() || from.getPitch() != to.getPitch()) {
            active(event.getPlayer());
        } else if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
            var input = event.getPlayer().getCurrentInput();
            if (input.isForward() || input.isBackward() || input.isLeft() || input.isRight() || input.isJump())
                active(event.getPlayer());
        }
    }
}
