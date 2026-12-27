package com.iruixos.duskweaver;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class DuskweaverPlugin extends JavaPlugin implements Listener {
    static final Component PREFIX = Component.text("[", NamedTextColor.DARK_PURPLE)
            .append(Component.text("Duskweaver", NamedTextColor.GOLD))
            .append(Component.text("] ", NamedTextColor.DARK_PURPLE));

    private final Map<UUID, ManagedClock> clocks = new HashMap<>();
    private final Set<UUID> restorePending = new HashSet<>();
    private final SleepVotes votes = new SleepVotes(this);
    // A time or weather event can synchronously unload a world or reload the configuration.
    private ManagedClock[] ticking = new ManagedClock[0];
    private NightmareManager nightmares;
    private RuleJournal journal;
    private DuskweaverSettings settings;
    private BukkitTask clockTask, sleepTask;
    private boolean configuring;

    NightmareSettings nightmareSettings() { return settings.nightmares(); }

    @Override
    public void onEnable() {
        try {
            journal = new RuleJournal(getDataFolder().toPath().resolve("world-rule-recovery.yml"));
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            getLogger().severe("Cannot safely recover world gamerules: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        if (!configure()) {
            // The previous process may have crashed while the world's clock was paused.
            for (World world : Bukkit.getWorlds()) release(world, true);
            getLogger().severe("Invalid configuration. Disabling Duskweaver.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        votes.start();
        nightmares = new NightmareManager(this);
        clockTask = Bukkit.getScheduler().runTaskTimer(this, this::tickClocks, 1L, 1L);
        sleepTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSleep, 20L, 20L);
        printStartupBanner();
    }

    private void printStartupBanner() {
        ServerBuildInfo server = ServerBuildInfo.buildInfo();
        var buildNumber = server.buildNumber();
        String build = buildNumber.isPresent() ? " #" + buildNumber.getAsInt() : "";
        List<String> lines = List.of(
                "[DW] Duskweaver v" + getPluginMeta().getVersion(),
                "     by iruixos",
                "     " + server.brandName() + " " + server.minecraftVersionId() + build
                        + " / MC " + getServer().getMinecraftVersion());
        int width = Math.max(30, lines.stream().mapToInt(String::length).max().orElseThrow());
        String border = "+" + "-".repeat(width + 2) + "+";
        getLogger().info("");
        getLogger().info(border);
        for (String line : lines) {
            getLogger().info("| " + line + " ".repeat(width - line.length()) + " |");
        }
        getLogger().info(border);
        getLogger().info("");
    }

    @Override
    public void onDisable() {
        if (clockTask != null) clockTask.cancel();
        if (sleepTask != null) sleepTask.cancel();
        try {
            if (nightmares != null) nightmares.shutdown();
        } finally {
            nightmares = null;
            for (World world : Bukkit.getWorlds()) {
                if (isManagedWorld(world) || restorePending.contains(world.getUID())) release(world, false);
            }
            clocks.clear();
            ticking = new ManagedClock[0];
        }
    }

    private DuskweaverSettings readSettings() throws IOException, InvalidConfigurationException {
        if (settings == null) saveDefaultConfig();
        try (var stream = Objects.requireNonNull(getResource("config.yml"));
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var defaults = new YamlConfiguration();
            defaults.load(reader);
            var cfg = new YamlConfiguration();
            cfg.load(getDataFolder().toPath().resolve("config.yml").toFile());
            return DuskweaverSettings.read(cfg, defaults);
        }
    }

    private boolean configure() {
        if (configuring) return false;
        configuring = true;
        try {
            boolean startup = settings == null;
            try {
                settings = readSettings();
            } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
                getLogger().severe("Configuration rejected: " + ex.getMessage());
                return false;
            }
            for (World world : Bukkit.getWorlds()) {
                UUID id = world.getUID();
                if (settings.worlds().contains(world.getName())) {
                    ManagedClock existing = clocks.get(id);
                    if (existing == null) acquire(world, startup || restorePending.contains(id));
                    else existing.reset();
                } else if (startup || clocks.containsKey(id) || restorePending.contains(id)) {
                    release(world, startup);
                }
            }
            if (nightmares != null) nightmares.configure();
            var sleep = settings.sleep();
            getLogger().info("Managing " + clocks.size() + " worlds, day=" + settings.dayTicks() / 1200.0
                    + "m, night=" + settings.nightTicks() / 1200.0 + "m, sleeping="
                    + (sleep.enabled() ? sleep.voting() : "disabled") + ".");
            return true;
        } finally {
            configuring = false;
        }
    }

    boolean isManagedWorld(World world) { return clocks.containsKey(world.getUID()); }

    static long initialClockTime(World world) {
        if (world.isFixedTime()) throw new IllegalArgumentException("fixed-time dimension");
        var clock = world.getDefaultClock();
        if (clock == null) throw new IllegalArgumentException("dimension has no default clock");
        return world.getFullTime(clock);
    }

    private void acquire(World world, boolean recover) {
        try {
            long initialTime = initialClockTime(world);
            RuleJournal.Baseline baseline = journal.acquire(world, recover);
            clocks.put(world.getUID(), new ManagedClock(world, baseline.sleeping(), initialTime));
            restorePending.remove(world.getUID());
            ticking = clocks.values().toArray(ManagedClock[]::new);
        } catch (IOException | RuntimeException ex) {
            getLogger().warning("Skipping world " + world.getName() + ": " + ex.getMessage());
            release(world, false);
        }
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        if (settings.worlds().contains(world.getName())) acquire(world, true);
        else release(world, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event.getWorld();
        if (isManagedWorld(world) || restorePending.contains(world.getUID())) release(world, false);
    }

    private void release(World world, boolean freshlyLoaded) {
        UUID id = world.getUID();
        if (clocks.remove(id) != null) {
            ticking = clocks.values().toArray(ManagedClock[]::new);
            if (nightmares != null) {
                try {
                    nightmares.release(world);
                } catch (RuntimeException ex) {
                    getLogger().warning("Nightmare cleanup failed in " + world.getName() + ": " + ex.getMessage());
                }
            }
        }
        try {
            journal.restore(world, freshlyLoaded);
            restorePending.remove(id);
        } catch (IOException | RuntimeException ex) {
            restorePending.add(id);
            getLogger().severe("Cannot restore gamerules for " + world.getName() + ": " + ex.getMessage());
        }
    }

    private void tickClocks() {
        ManagedClock[] current = ticking;
        for (ManagedClock clock : current) {
            if (current != ticking && clocks.get(clock.world.getUID()) != clock) continue;
            try {
                clock.advance(settings.dayTicks(), settings.nightTicks(), nightmares);
            } catch (RuntimeException ex) {
                release(clock.world, false);
                getLogger().warning("Stopped clock for " + clock.world.getName() + ": " + ex.getMessage());
            }
        }
    }

    private void tickSleep() {
        long now = System.currentTimeMillis();
        for (ManagedClock clock : ticking) {
            if (clocks.get(clock.world.getUID()) != clock) continue;
            if (clock.world.getPlayerCount() == 0) {
                clock.countdownStart = -1;
                continue;
            }
            tickSleep(clock, now);
        }
    }

    private void tickSleep(ManagedClock clock, long now) {
        World world = clock.world;
        var sleep = settings.sleep();
        if (!sleep.enabled()) return;
        boolean blocked = nightmares.hasActiveNightmare(world);
        boolean day = Math.floorMod(world.getFullTime(), ManagedClock.CYCLE) < ManagedClock.DUSK;
        if (!blocked && day && !(sleep.clearWeather() && world.hasStorm() && world.isThundering())) {
            if (clock.countdownStart >= 0) cancelCountdown(clock, world.getPlayers());
            return;
        }
        var players = world.getPlayers();
        if (blocked) {
            cancelCountdown(clock, players);
            if (now - clock.lastNightmareWarning >= 10000L && nightmares.hasStartedNightmare(world)) {
                Component message = null;
                for (Player player : players) {
                    if (!player.isSleeping()) continue;
                    if (message == null) message = nightmares.warning(world);
                    player.sendMessage(message);
                    clock.lastNightmareWarning = now;
                }
            }
            return;
        }
        var vote = votes.count(players, clock.originalSleepingPercentage, sleep, now, false);
        if (clock.countdownStart >= 0 && clock.stormVote != day) cancelCountdown(clock, players);
        if (!vote.passed()) {
            cancelCountdown(clock, players);
            return;
        }
        if (clock.countdownStart < 0) {
            clock.countdownStart = now;
            clock.stormVote = day;
            if (sleep.broadcast() && sleep.countdownSeconds() > 0) {
                Component message = PREFIX
                        .append(Component.text(vote.sleeping() + "/" + vote.required(), NamedTextColor.LIGHT_PURPLE))
                        .append(Component.text(" sleeping. ", NamedTextColor.GRAY))
                        .append(Component.text(day ? "Clearing thunderstorm" : "Skipping night", NamedTextColor.DARK_PURPLE))
                        .append(Component.text(" in ", NamedTextColor.GRAY))
                        .append(Component.text(sleep.countdownSeconds(), NamedTextColor.YELLOW))
                        .append(Component.text(" seconds...", NamedTextColor.GRAY));
                for (Player player : players) player.sendMessage(message);
            }
        }
        if (now - clock.countdownStart < sleep.countdownSeconds() * 1000L) return;
        clock.countdownStart = -1;
        if (nightmares.hasActiveNightmare(world)) return;
        if (!day && !clock.skipToDawn()) return;
        if (clocks.get(world.getUID()) != clock || settings.sleep() != sleep) return;
        if (sleep.clearWeather() && !clock.clearWeather(sleep.clearTicks()) && day) return;
        if (sleep.broadcast()) {
            Component success = PREFIX.append(Component.text(
                    day ? "Thunderstorm cleared!" : "Good morning!", NamedTextColor.GOLD));
            for (Player player : players) player.sendMessage(success);
        }
    }

    private void cancelCountdown(ManagedClock clock, List<Player> players) {
        if (clock.countdownStart < 0) return;
        clock.countdownStart = -1;
        if (settings.sleep().broadcast()) {
            Component message = PREFIX.append(Component.text("Sleep countdown cancelled.", NamedTextColor.GRAY));
            for (Player player : players) player.sendMessage(message);
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("status")) {
            Player viewer = sender instanceof Player p ? p : null;
            if (viewer != null && !isManagedWorld(viewer.getWorld())) sender.sendMessage(Component.text("This world is unmanaged."));
            if (clocks.isEmpty() && viewer == null) sender.sendMessage(Component.text("No worlds are currently managed."));
            for (ManagedClock clock : ticking) {
                World world = clock.world;
                if (viewer != null && !viewer.getWorld().equals(world)) continue;
                var vote = votes.count(world.getPlayers(), clock.originalSleepingPercentage, settings.sleep(),
                        System.currentTimeMillis(), true);
                sender.sendMessage(Component.text(world.getName() + " · " + (world.getTime() < ManagedClock.DUSK ? "day" : "night")
                        + " · " + vote.sleeping() + "/" + vote.required() + " sleeping (" + vote.eligible()
                        + " eligible) · " + nightmares.status(world, viewer)));
            }
            return true;
        }
        if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
            sender.sendMessage(Component.text("Usage: /" + label + " <reload|status>"));
            return true;
        }
        if (!sender.hasPermission("duskweaver.reload")) {
            sender.sendMessage(Component.text("You do not have permission to use this command."));
            return true;
        }
        if (configure()) sender.sendMessage(Component.text("Duskweaver configuration reloaded."));
        else sender.sendMessage(Component.text("Configuration rejected. Existing settings remain active. Check console."));
        return true;
    }
}
