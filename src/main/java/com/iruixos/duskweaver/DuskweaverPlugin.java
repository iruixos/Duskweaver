package com.iruixos.duskweaver;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.InvalidConfigurationException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DuskweaverPlugin extends JavaPlugin implements Listener {
    private final Map<String, WorldClock> clocks = new HashMap<>();
    private final Map<UUID, Long> lastActivity = new HashMap<>();
    private NightmareManager nightmares;
    private RuleJournal journal;
    private Set<String> wantedWorlds = Set.of();
    private YamlConfiguration activeConfig;
    private NightmareSettings nightmareSettings;
    private final AfkProvider afkProvider = new AfkProvider();
    private boolean useSuiteAfk;
    YamlConfiguration settings() { return activeConfig; }
    NightmareSettings nightmareSettings() { return nightmareSettings; }
    private BukkitTask clockTask;
    private BukkitTask sleepTask;
    private double dayStep;
    private double nightStep;
    private boolean sleepEnabled;
    private boolean onePlayerSleep;
    private boolean majorityVote;
    private boolean broadcast;
    private int countdownSeconds;
    private long idleTimeoutMillis;
    private boolean clearWeatherOnSkip;
    private int clearWeatherDurationTicks;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            journal = new RuleJournal(getDataFolder().toPath().resolve("world-rule-recovery.yml"));
        } catch (IOException | InvalidConfigurationException ex) {
            getLogger().severe("Cannot safely recover world gamerules: " + ex.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        if (!configure()) {
            getLogger().severe("Invalid configuration. Disabling Duskweaver.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) lastActivity.put(player.getUniqueId(), now);
        Bukkit.getPluginManager().registerEvents(this, this);
        clockTask = Bukkit.getScheduler().runTaskTimer(this, this::tickClocks, 1L, 1L);
        sleepTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSleep, 20L, 20L);
        nightmares = new NightmareManager(this);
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
        if (nightmares != null) nightmares.shutdown();
        releaseAll();
        lastActivity.clear();
    }

    private boolean configure() {
        YamlConfiguration cfg = new YamlConfiguration();
        NightmareSettings nextNightmares;
        try (var stream = Objects.requireNonNull(getResource("config.yml"));
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            YamlConfiguration defaults = new YamlConfiguration();
            defaults.load(reader);
            cfg.load(getDataFolder().toPath().resolve("config.yml").toFile());
            // Preserve administrator-defined reward pools exactly, including removals.
            Set<String> customTables = new HashSet<>();
            for (int n = 1; n <= 3; n++) {
                String table = "nightmares.rewards.tiers." + n;
                if (cfg.isConfigurationSection(table)) customTables.add(table + ".");
            }
            for (String key : defaults.getKeys(true)) {
                if (customTables.stream().anyMatch(key::startsWith)) continue;
                Object expected = defaults.get(key);
                Object actual = cfg.get(key);
                if (defaults.isConfigurationSection(key)) {
                    if (actual != null && !cfg.isConfigurationSection(key))
                        throw new IllegalArgumentException(key + " must be a section");
                } else if (actual == null) {
                    cfg.set(key, expected);
                } else if (expected instanceof Boolean && !(actual instanceof Boolean)
                        || expected instanceof Number && !(actual instanceof Number)
                        || expected instanceof String && !(actual instanceof String)
                        || expected instanceof java.util.List<?> && (!(actual instanceof java.util.List<?> items)
                            || items.stream().anyMatch(v -> !(v instanceof String)))) {
                    throw new IllegalArgumentException("Invalid value type at " + key);
                }
            }
            nextNightmares = NightmareSettings.read(cfg, defaults);
            double chance = cfg.getDouble("nightmares.spawn-chance-percent", Double.NaN);
            if (!Double.isFinite(chance) || chance < 0 || chance > 100)
                throw new IllegalArgumentException("Invalid Nightmare probability");
            long cooldown = cfg.getLong("nightmares.cooldown-minutes", -1);
            if (cooldown < 0 || cooldown > (Long.MAX_VALUE - System.currentTimeMillis()) / 60000L)
                throw new IllegalArgumentException("Invalid Nightmare cooldown");
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            getLogger().severe("Configuration rejected: " + ex.getMessage());
            return false;
        }
        double day = cfg.getDouble("day-length-minutes", -1);
        double night = cfg.getDouble("night-length-minutes", -1);
        boolean enabled = cfg.getBoolean("sleep.enabled", true);
        boolean single = cfg.getBoolean("sleep.one-player-sleep", false);
        boolean majority = cfg.getBoolean("sleep.majority-vote", true);
        int countdown = cfg.getInt("sleep.countdown-seconds", -1);
        double idleMinutes = cfg.getDouble("sleep.inactivity-timeout-minutes", -1);
        double clearMinutes = cfg.getDouble("sleep.clear-weather-duration-minutes", -1);
        if (!Double.isFinite(clearMinutes) || clearMinutes < 0 || clearMinutes > Integer.MAX_VALUE / 1200.0
                || !Double.isFinite(day) || !Double.isFinite(night) || day <= 0 || night <= 0
                || !Double.isFinite(idleMinutes) || idleMinutes < 0 || idleMinutes > 100000
                || countdown < 0 || countdown > 86400 || (enabled && single && majority)) {
            getLogger().severe("Invalid day/night durations or sleep configuration.");
            return false;
        }
        double nextDayStep = 12000.0 / (day * 1200.0);
        double nextNightStep = 12000.0 / (night * 1200.0);
        if (!Double.isFinite(nextDayStep) || !Double.isFinite(nextNightStep)
                || nextDayStep <= 0 || nextNightStep <= 0 || nextDayStep > 12000 || nextNightStep > 12000) return false;
        wantedWorlds = Set.copyOf(cfg.getStringList("worlds"));
        boolean firstLoad = activeConfig == null;
        activeConfig = cfg;
        nightmareSettings = nextNightmares;
        useSuiteAfk = cfg.getBoolean("sleep.use-vanillaplussuite-afk", false);
        dayStep = nextDayStep;
        nightStep = nextNightStep;
        sleepEnabled = enabled;
        onePlayerSleep = single;
        majorityVote = majority;
        countdownSeconds = countdown;
        idleTimeoutMillis = (long) (idleMinutes * 60000.0);
        broadcast = cfg.getBoolean("sleep.broadcast-messages", true);
        clearWeatherOnSkip = cfg.getBoolean("sleep.clear-weather-on-skip", true);
        clearWeatherDurationTicks = (int) Math.round(clearMinutes * 1200.0);
        for (World world : Bukkit.getWorlds()) {
            if (!wantedWorlds.contains(world.getName())) release(world, firstLoad);
            else if (!clocks.containsKey(world.getName())) acquire(world);
            else clocks.get(world.getName()).countdownStart = -1;
        }
        if (nightmares != null) nightmares.configure();
        getLogger().info("Managing " + clocks.size() + " worlds; day=" + day + "m, night=" + night
                + "m, sleeping=" + (enabled ? (single ? "one-player" : majority ? "majority" : "vanilla threshold") : "disabled") + ".");
        return true;
    }

    boolean isManagedWorld(World world) { return clocks.containsKey(world.getName()); }

    static long initialClockTime(World world) {
        if (world.isFixedTime()) throw new IllegalArgumentException("fixed-time dimension");
        var clock = world.getDefaultClock();
        if (clock == null) throw new IllegalArgumentException("dimension has no default clock");
        return world.getFullTime(clock);
    }

    private void acquire(World world) {
        try {
            long initialTime = initialClockTime(world);
            RuleJournal.Baseline baseline = journal.acquire(world);
            clocks.put(world.getName(), new WorldClock(baseline.sleeping(), initialTime));
        } catch (IOException | RuntimeException ex) {
            getLogger().warning("Skipping world " + world.getName() + ": " + ex.getMessage());
            release(world, false);
        }
    }

    @EventHandler public void onWorldLoad(WorldLoadEvent event) {
        World world = event.getWorld();
        if (wantedWorlds.contains(world.getName())) acquire(world);
        else release(world, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) { release(event.getWorld(), false); }

    private void release(World world, boolean freshlyLoaded) {
        clocks.remove(world.getName());
        try { journal.restore(world, freshlyLoaded); }
        catch (IOException | RuntimeException ex) {
            getLogger().severe("Cannot restore gamerules for " + world.getName() + ": " + ex.getMessage());
        }
    }

    private void tickClocks() {
        var worlds = clocks.entrySet().iterator();
        while (worlds.hasNext()) {
            var entry = worlds.next();
            World world = Bukkit.getWorld(entry.getKey());
            if (world == null) continue;
            try { tickClock(world, entry.getValue()); }
            catch (RuntimeException ex) {
                worlds.remove();
                try { journal.restore(world, false); }
                catch (IOException | RuntimeException restore) { ex.addSuppressed(restore); }
                getLogger().warning("Stopped clock for " + world.getName() + ": " + ex.getMessage());
            }
        }
    }

    private void tickClock(World world, WorldClock clock) {
        long current = world.getFullTime();
        if (current != clock.lastFullTime) {
            clock.fraction = 0;
            clock.lastFullTime = current;
        }
        long time = Math.floorMod(current, 24000L);
        // An active or pending Nightmare may run past the normal night length.
        // Freeze immediately before dawn; resume on the first tick after resolution.
        if (nightmares != null && nightmares.hasActiveNightmare(world)
                && time >= 23999L) {
            clock.fraction = 0;
            return;
        }
        clock.fraction += time < 12000 ? dayStep : nightStep;
        long advance = (long) Math.floor(clock.fraction);
        if (advance > 0) {
            if (nightmares != null && nightmares.hasActiveNightmare(world)
                    && time >= 12000L)
                advance = Math.min(advance, 23999L - time);
            if (advance == 0) {
                clock.fraction = 0;
                return;
            }
            clock.fraction -= advance;
            world.setFullTime(current + advance);
            clock.lastFullTime = current + advance;
        }
    }

    private void tickSleep() {
        long now = System.currentTimeMillis();
        for (var entry : clocks.entrySet()) {
            World world = Bukkit.getWorld(entry.getKey());
            if (world == null) continue;
            WorldClock clock = entry.getValue();
            if (nightmares != null && nightmares.hasActiveNightmare(world)) {
                cancelCountdown(world, clock);
                long nowMessage = System.currentTimeMillis();
                if (nightmares.hasStartedNightmare(world)
                        && world.getPlayers().stream().anyMatch(Player::isSleeping)
                        && nowMessage - clock.lastNightmareWarning >= 10000L) {
                    clock.lastNightmareWarning = nowMessage;
                    Component warning = prefix().append(Component.text(
                            nightmares.affectedPlayer(world) + " has been swallowed by the Nightmare! " +
                            "You must dispel the shadows tormenting them before the night can pass.", NamedTextColor.LIGHT_PURPLE));
                    for (Player player : world.getPlayers()) if (player.isSleeping()) player.sendMessage(warning);
                }
                continue;
            }
            long time = Math.floorMod(world.getFullTime(), 24000L);
            // During a daytime thunderstorm, vanilla allows players to sleep.
            // Treat this as a weather skip, not a night skip: preserve the clock.
            boolean daytimeThunderstorm = time < 12000 && clearWeatherOnSkip && world.isThundering();
            boolean nighttime = time >= 12000;
            if (!sleepEnabled || (!nighttime && !daytimeThunderstorm)) {
                cancelCountdown(world, clock);
                continue;
            }
            Vote vote = votes(world, clock, now);
            int eligible = vote.eligible(), sleeping = vote.sleeping(), required = vote.required();
            if (eligible == 0 || sleeping == 0 || sleeping < required) {
                cancelCountdown(world, clock);
                continue;
            }
            if (clock.countdownStart < 0) {
                clock.countdownStart = now;
                if (broadcast) {
                    Component message = prefix()
                            .append(Component.text(sleeping + "/" + required, NamedTextColor.LIGHT_PURPLE))
                            .append(Component.text(" sleeping. ", NamedTextColor.GRAY))
                            .append(Component.text(daytimeThunderstorm ? "Clearing thunderstorm" : "Skipping night", NamedTextColor.DARK_PURPLE))
                            .append(Component.text(" in ", NamedTextColor.GRAY))
                            .append(Component.text(countdownSeconds, NamedTextColor.YELLOW))
                            .append(Component.text(" seconds...", NamedTextColor.GRAY));
                    for (Player player : world.getPlayers()) player.sendMessage(message);
                }
            }
            if (now - clock.countdownStart >= countdownSeconds * 1000L) {
                if (nightmares != null && nightmares.hasActiveNightmare(world)) {
                    cancelCountdown(world, clock);
                    continue;
                }
                // Re-evaluate at completion: a storm can end during the countdown,
                // or a world clock can cross from day into night.
                long fullTime = world.getFullTime();
                long currentTime = Math.floorMod(fullTime, 24000L);
                boolean stormSkip = currentTime < 12000 && clearWeatherOnSkip && world.isThundering();
                if (currentTime < 12000 && !stormSkip) {
                    cancelCountdown(world, clock);
                    continue;
                }
                if (!stormSkip) {
                    long remaining = 24000L - currentTime;
                    world.setFullTime(fullTime + remaining);
                    clock.lastFullTime = world.getFullTime();
                    clock.fraction = 0;
                }
                clock.countdownStart = -1;
                if (!stormSkip && Math.floorMod(world.getFullTime(), 24000L) != 0L) continue;
                clearWeatherAfterSleep(world);
                if (stormSkip && (world.hasStorm() || world.isThundering())) continue;
                if (broadcast) {
                    Component success = prefix().append(Component.text(
                            stormSkip ? "Thunderstorm cleared!" : "Good morning!", NamedTextColor.GOLD));
                    for (Player player : world.getPlayers()) player.sendMessage(success);
                }
            }
        }
    }

    /** Clears active rain/snow and thunder after a successful sleep skip only. */
    private void clearWeatherAfterSleep(World world) {
        if (!clearWeatherOnSkip || (!world.hasStorm() && !world.isThundering())) return;
        world.setStorm(false);
        world.setThundering(false);
        world.setWeatherDuration(0);
        world.setThunderDuration(0);
        // Minecraft weather durations use game ticks (20 ticks/second at 20 TPS).
        // A zero duration permits the normal weather cycle to resume immediately.
        if (clearWeatherDurationTicks > 0) {
            world.setClearWeatherDuration(clearWeatherDurationTicks);
        }
    }

    private Component prefix() {
        return Component.text("[", NamedTextColor.DARK_PURPLE)
                .append(Component.text("Duskweaver", NamedTextColor.GOLD))
                .append(Component.text("] ", NamedTextColor.DARK_PURPLE));
    }

    private void cancelCountdown(World world, WorldClock clock) {
        if (clock.countdownStart < 0) return;
        clock.countdownStart = -1;
        if (broadcast) {
            Component message = prefix().append(Component.text("Sleep countdown cancelled.", NamedTextColor.GRAY));
            for (Player player : world.getPlayers()) player.sendMessage(message);
        }
    }

    private void releaseAll() {
        if (journal == null) return;
        for (World world : Bukkit.getWorlds()) if (clocks.containsKey(world.getName())) release(world, false);
        clocks.clear();
    }

    private record Vote(int eligible, int sleeping, int required) {}
    private Vote votes(World world, WorldClock clock, long now) {
        int eligible = 0, sleeping = 0;
        for (Player player : world.getPlayers()) {
            if (player.getGameMode() == GameMode.SPECTATOR) continue;
            if (player.isSleeping()) { sleeping++; eligible++; continue; }
            Boolean afk = useSuiteAfk ? afkProvider.isAfk(player.getUniqueId()) : null;
            if (afk != null ? !afk : idleTimeoutMillis == 0
                    || now - lastActivity.getOrDefault(player.getUniqueId(), now) <= idleTimeoutMillis) eligible++;
        }
        int required = onePlayerSleep ? 1 : majorityVote ? eligible / 2 + 1
                : Math.max(1, (int) Math.ceil(eligible * (double) clock.originalSleepingPercentage / 100.0));
        return new Vote(eligible, sleeping, required);
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) { lastActivity.remove(event.getPlayer().getUniqueId()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Bukkit.getScheduler().runTask(this, () -> {
            if (Bukkit.getPlayer(id) != null) lastActivity.put(id, System.currentTimeMillis());
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        lastActivity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) return;
        var from = event.getFrom();
        var to = event.getTo();
        var input = event.getPlayer().getCurrentInput();
        boolean intentional = input.isForward() || input.isBackward() || input.isLeft() || input.isRight() || input.isJump();
        if (from.getYaw() != to.getYaw() || from.getPitch() != to.getPitch()
                || intentional && (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ())) {
            lastActivity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        lastActivity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("status")) {
            Player viewer = sender instanceof Player p ? p : null;
            if (viewer != null && !isManagedWorld(viewer.getWorld())) sender.sendMessage("This world is unmanaged.");
            if (clocks.isEmpty() && viewer == null) sender.sendMessage("No worlds are currently managed.");
            for (World world : Bukkit.getWorlds()) {
                WorldClock clock = clocks.get(world.getName());
                if (clock == null || viewer != null && !viewer.getWorld().equals(world)) continue;
                Vote vote = votes(world, clock, System.currentTimeMillis());
                sender.sendMessage(world.getName() + " · " + (world.getTime() < 12000 ? "day" : "night")
                        + " · " + vote.sleeping() + "/" + vote.required() + " sleeping (" + vote.eligible()
                        + " eligible) · " + nightmares.status(world, viewer));
            }
            return true;
        }
        if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) {
            sender.sendMessage("Usage: /" + label + " <reload|status>");
            return true;
        }
        if (!sender.hasPermission("duskweaver.reload")) {
            sender.sendMessage("You do not have permission to use this command.");
            return true;
        }
        if (configure()) sender.sendMessage("Duskweaver configuration reloaded.");
        else sender.sendMessage("Invalid configuration; existing settings remain active. Check console.");
        return true;
    }

    private static final class WorldClock {
        final int originalSleepingPercentage;
        long lastFullTime;
        double fraction;
        long countdownStart = -1;
        long lastNightmareWarning = 0L;

        WorldClock(int sleepingPercentage, long fullTime) {
            originalSleepingPercentage = sleepingPercentage;
            lastFullTime = fullTime;
        }
    }
}
