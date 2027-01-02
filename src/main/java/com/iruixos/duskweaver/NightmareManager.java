package com.iruixos.duskweaver;

import io.papermc.paper.event.world.WorldDifficultyChangeEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static com.iruixos.duskweaver.DuskweaverPlugin.PREFIX;

/** At most one pending or active Nightmare per world and per owner, all on the server thread. */
final class NightmareManager implements Listener {
    private enum Outcome { VICTORY, DEFEAT, CANCELLED, TIMEOUT, ERROR }

    private final DuskweaverPlugin plugin;
    private final NamespacedKey mobKey, beamKey;
    private final CooldownStore cooldowns;
    private final Random random = new Random();
    private final NightmareWave wave;
    private final Map<UUID, NightmareEncounter> byWorld = new HashMap<>();
    private final Map<UUID, NightmareEncounter> byOwner = new HashMap<>();
    private final Map<UUID, Long> lastOmen = new HashMap<>();
    private NightmareEncounter[] fights = new NightmareEncounter[0];
    private NightmareSettings settings;
    private NightmareSearch search;
    private final BukkitTask maintenance;
    private BukkitTask beamTask;

    NightmareManager(DuskweaverPlugin plugin) {
        this.plugin = plugin;
        mobKey = new NamespacedKey(plugin, "nightmare_mob");
        beamKey = new NamespacedKey(plugin, "nightmare_beam");
        wave = new NightmareWave(mobKey, new NamespacedKey(plugin, "nightmare_owner"), random);
        cooldowns = new CooldownStore(plugin.getDataFolder().toPath().resolve("nightmare-progress.yml"), plugin.getLogger());
        configure();
        for (World world : Bukkit.getWorlds()) {
            // Only inspect loaded entities of the two types we tag. Later batches arrive via EntitiesLoadEvent.
            for (Entity entity : world.getEntitiesByClasses(Monster.class, BlockDisplay.class)) checkOrphan(entity);
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        maintenance = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    private void trace(String message) {
        if (settings.debug()) plugin.getLogger().info("[Nightmare debug] " + message);
    }

    void configure() {
        NightmareSettings next = plugin.nightmareSettings();
        if (settings == null || !next.search().equals(settings.search()))
            search = new NightmareSearch(next.search(), random);
        boolean resetBeam = settings == null || !next.visuals().equals(settings.visuals());
        settings = next;
        if (resetBeam) stopBeams();
        for (var fight : fights) {
            if (!allowed(fight.world)) finish(fight, Outcome.CANCELLED);
            else if (fight.started()) {
                if (resetBeam) fight.removeBeam();
                if (ongoing(fight)) fight.updateBars(settings, System.currentTimeMillis());
            } else if (!eligibleBed(fight.bed)) finish(fight, Outcome.CANCELLED);
        }
        if (resetBeam && !byOwner.isEmpty()) startBeams();
    }

    private boolean current(NightmareEncounter fight) {
        return byOwner.get(fight.id) == fight;
    }

    private static boolean challenging(Difficulty difficulty) {
        return difficulty == Difficulty.NORMAL || difficulty == Difficulty.HARD;
    }

    private boolean allowed(World world) {
        return settings.enabled() && challenging(world.getDifficulty()) && plugin.isManagedWorld(world);
    }

    boolean hasActiveNightmare(World world) {
        return byWorld.containsKey(world.getUID()) && allowed(world);
    }

    boolean hasStartedNightmare(World world) {
        var fight = byWorld.get(world.getUID());
        return fight != null && fight.started();
    }

    Component warning(World world, Player viewer) {
        var fight = byWorld.get(world.getUID());
        return NightmareWave.warning(fight != null && fight.started() && viewer.canSee(fight.player)
                ? fight.player.getName() : "A player");
    }

    String status(World world, Player viewer) {
        var fight = byWorld.get(world.getUID());
        String state;
        if (!settings.enabled()) state = "Nightmares disabled";
        else if (!allowed(world)) state = "Nightmares unavailable at this difficulty";
        else if (fight != null && fight.started()) state = "Nightmare tier " + fight.tier;
        else if (!cooldowns.usable()) state = "Nightmares paused (cooldown storage)";
        else state = "no active Nightmare";
        if (viewer != null) {
            long remaining = Math.max(0, cooldowns.until(viewer.getUniqueId()) - System.currentTimeMillis());
            state += " · your cooldown " + Math.ceilDiv(remaining, 60000L) + " min";
        }
        return state;
    }

    private boolean eligibleBed(Block bed) {
        if (!bed.getWorld().isChunkLoaded(bed.getX() >> 4, bed.getZ() >> 4)) return false;
        Material type = bed.getType();
        return type == Material.STRAW_BED ? settings.strawBeds() : settings.regularBeds() && Tag.BEDS.isTagged(type);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void blockCompetingSleep(PlayerBedEnterEvent event) {
        World world = event.getPlayer().getWorld();
        if (!hasActiveNightmare(world)) return;
        if (hasStartedNightmare(world)) event.getPlayer().sendMessage(warning(world, event.getPlayer()));
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBed(PlayerBedEnterEvent event) {
        if (event.isCancelled() || settings.chance() <= 0) return;
        Player player = event.getPlayer();
        World world = player.getWorld();
        UUID id = player.getUniqueId();
        if (!allowed(world) || !cooldowns.usable() || byWorld.containsKey(world.getUID()) || byOwner.containsKey(id)
                || player.getGameMode() == GameMode.SPECTATOR || !eligibleBed(event.getBed())
                || cooldowns.until(id) != 0) return;
        boolean selected = settings.chance() >= 100 || random.nextDouble() * 100 < settings.chance();
        if (!selected && !settings.debug()) return;
        if (findUnsafeSpawn(event.getBed()) == null) {
            trace("No reachable dark spawn for " + player.getName());
            return;
        }
        if (!selected) {
            trace("Unsafe bed, probability roll failed for " + player.getName());
            return;
        }
        var fight = new NightmareEncounter(player, event.getBed());
        byWorld.put(world.getUID(), fight);
        byOwner.put(id, fight);
        fights = byOwner.values().toArray(NightmareEncounter[]::new);
        // Lock immediately, but wait for the actual sleep transition before announcing anything.
        fight.waiting = Bukkit.getScheduler().runTask(plugin, () -> confirmSleep(fight, event));
    }

    private Location findUnsafeSpawn(Block bed) { return search.firstDark(bed); }

    private boolean sleepingHere(NightmareEncounter fight) {
        Player player = fight.player;
        if (!current(fight) || !available(fight) || !cooldowns.usable() || cooldowns.until(fight.id) != 0
                || !eligibleBed(fight.bed) || !player.isSleeping()) return false;
        // In 26.4.1 getBedLocation() reads respawn data. A straw bed need not set a respawn point.
        Location at = player.getLocation();
        return at.getBlockX() == fight.bed.getX() && at.getBlockY() == fight.bed.getY()
                && at.getBlockZ() == fight.bed.getZ();
    }

    private void confirmSleep(NightmareEncounter fight, PlayerBedEnterEvent event) {
        if (event.isCancelled() || !sleepingHere(fight)) {
            finish(fight, Outcome.CANCELLED);
            return;
        }
        trace("Pending Nightmare for " + fight.player.getName());
        // Leaving bed before the first wave spends no cooldown. Coalesce repeated
        // server-wide omens without changing the chance, sleep lock or rewards.
        if (announceOmen(lastOmen, fight.world.getUID(), System.nanoTime())) {
            Bukkit.broadcast(PREFIX.append(Component.text("Something doesn't seem quite right this evening...", NamedTextColor.RED)));
        }
        if (!current(fight)) return;
        if (settings.delaySeconds() == 0) begin(fight);
        else fight.waiting = Bukkit.getScheduler().runTaskLater(plugin, () -> begin(fight), settings.delaySeconds() * 20L);
    }

    static boolean announceOmen(Map<UUID, Long> lastOmen, UUID world, long now) {
        Long previous = lastOmen.get(world);
        if (previous != null && now - previous < java.util.concurrent.TimeUnit.SECONDS.toNanos(10)) return false;
        lastOmen.put(world, now);
        return true;
    }

    private void begin(NightmareEncounter fight) {
        // Doors, lighting or the player can change while the omen is pending.
        if (!sleepingHere(fight) || findUnsafeSpawn(fight.bed) == null) {
            finish(fight, Outcome.CANCELLED);
            return;
        }
        fight.waiting = null;
        spawnWave(fight, fight.bed.getLocation());
    }

    private boolean available(NightmareEncounter fight) {
        Player owner = fight.player;
        return allowed(fight.world) && owner.isOnline() && owner.isValid() && !owner.isDead()
                && owner.getGameMode() != GameMode.SPECTATOR && owner.getWorld() == fight.world;
    }

    private boolean ongoing(NightmareEncounter fight) {
        if (!current(fight)) return false;
        if (!available(fight)) finish(fight, fight.player.isDead() ? Outcome.DEFEAT : Outcome.CANCELLED);
        else if (fight.expired(settings.timeoutSeconds(), System.currentTimeMillis())) finish(fight, Outcome.TIMEOUT);
        else return true;
        return false;
    }

    private void spawnWave(NightmareEncounter fight, Location fallback) {
        if (!ongoing(fight)) return;
        int number = fight.tier + 1;
        try {
            Monster mob = wave.spawn(fight, search, fallback, number, settings.tier(number));
            if (mob == null || !mob.isValid()) {
                failSpawn(fight, "no available position or spawn declined");
                return;
            }
            // A spawn listener may have unloaded the world or cancelled this encounter.
            if (!ongoing(fight)) {
                mob.remove();
                return;
            }
            fight.mob = mob;
            mob.setTarget(fight.player);
            if (number == 1) {
                if (!sleepingHere(fight)) {
                    finish(fight, Outcome.CANCELLED);
                    return;
                }
                fight.player.wakeup(false);
            }
            if (!ongoing(fight)) return;
            if (fight.player.isSleeping() || !mob.isValid() || mob.isDead() || mob.getWorld() != fight.world) {
                failSpawn(fight, "could not wake owner or retain mob");
                return;
            }
            long now = System.currentTimeMillis();
            if (number == 1) {
                cooldowns.record(fight.id, Math.addExact(now, settings.cooldownMillis()));
                fight.started = now;
            }
            fight.tier = number;
            fight.transitioning = false;
            fight.updateBars(settings, now);
            startBeams();
            NightmareWave.announce(fight, settings.visuals().explosion());
        } catch (IOException | RuntimeException ex) {
            plugin.getLogger().warning("Nightmare tier " + number + " setup failed for "
                    + fight.player.getName() + ": " + ex.getMessage());
            failSpawn(fight, "setup failed");
        }
    }

    private void failSpawn(NightmareEncounter fight, String reason) {
        if (!current(fight)) return;
        trace("Nightmare spawn cancelled for " + fight.id + ": " + reason);
        finish(fight, Outcome.ERROR);
        fight.player.sendMessage(PREFIX.append(Component.text(
                "The Nightmare fades unexpectedly. You may rest again.", NamedTextColor.GRAY)));
    }

    private NightmareEncounter encounterOf(Entity entity) {
        if (byWorld.isEmpty() || !(entity instanceof Monster)) return null;
        var fight = byWorld.get(entity.getWorld().getUID());
        return fight != null && entity.equals(fight.mob) ? fight : null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent event) {
        if (encounterOf(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void suppressDrops(EntityDeathEvent event) {
        if (encounterOf(event.getEntity()) != null) {
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (event.isCancelled()) return;
        var fight = encounterOf(event.getEntity());
        if (fight == null || !fight.started() || fight.transitioning) return;
        fight.transitioning = true;
        Monster mob = fight.mob;
        Location at = mob.getLocation();
        boolean success = creditedTo(fight, event);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!current(fight) || fight.mob != mob) return;
            if (event.isCancelled() || mob.isValid() && !mob.isDead()) {
                fight.transitioning = false;
                return;
            }
            try {
                resolveDeath(fight, at, success);
            } catch (RuntimeException ex) {
                plugin.getLogger().severe("Nightmare settlement failed: " + ex.getMessage());
                finish(fight, Outcome.ERROR);
            }
        });
    }

    private boolean creditedTo(NightmareEncounter fight, EntityDeathEvent event) {
        // Prefer the final attacker over stale player credit. Paper resolves most projectile shooters.
        Entity source = event.getDamageSource().getCausingEntity();
        if (source == null) source = event.getDamageSource().getDirectEntity();
        if (source instanceof Projectile shot && shot.getShooter() instanceof Entity shooter) source = shooter;
        if (source instanceof Player killer) return fight.id.equals(killer.getUniqueId());
        if (source instanceof Tameable pet && pet.getOwnerUniqueId() != null)
            return fight.id.equals(pet.getOwnerUniqueId());
        return fight.player.equals(fight.mob.getKiller());
    }

    private void resolveDeath(NightmareEncounter fight, Location at, boolean success) {
        if (!ongoing(fight)) return;
        if (!success) {
            finish(fight, Outcome.DEFEAT);
            return;
        }
        Player player = fight.player;
        fight.removeBeam();
        NightmareRewards.award(player, settings, fight.tier, random);
        if (!ongoing(fight)) return;
        if (fight.tier < 3) {
            spawnWave(fight, at);
            return;
        }
        player.sendMessage(PREFIX.append(Component.text("You've awakened from the Nightmare!", NamedTextColor.LIGHT_PURPLE)));
        player.showTitle(Title.title(Component.text("You've escaped the Nightmare", NamedTextColor.GOLD),
                Component.text("...this time.", NamedTextColor.LIGHT_PURPLE),
                Title.Times.times(Duration.ofMillis(500), Duration.ofSeconds(4), Duration.ofSeconds(1))));
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        finish(fight, Outcome.VICTORY);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (event.isCancelled()) return;
        var fight = byOwner.get(event.getEntity().getUniqueId());
        if (fight == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!event.isCancelled()) finish(fight, fight.started() ? Outcome.DEFEAT : Outcome.CANCELLED);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBedLeave(PlayerBedLeaveEvent event) {
        if (event.isCancelled()) return;
        var fight = byOwner.get(event.getPlayer().getUniqueId());
        if (fight != null && fight.waiting != null) finish(fight, Outcome.CANCELLED);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { cancelOwner(event.getPlayer()); }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) { cancelOwner(event.getPlayer()); }

    private void cancelOwner(Player player) {
        var fight = byOwner.get(player.getUniqueId());
        if (fight != null) finish(fight, Outcome.CANCELLED);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.isCancelled() || event.getTo() == null) return;
        Player player = event.getPlayer();
        var fight = byOwner.get(player.getUniqueId());
        if (fight == null || fight.waiting == null) return;
        Location before = event.getFrom().clone();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (event.isCancelled() || !current(fight) || fight.waiting == null) return;
            Location after = player.getLocation();
            if (after.getWorld() != before.getWorld() || before.distanceSquared(after) > 16)
                finish(fight, Outcome.CANCELLED);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDifficulty(WorldDifficultyChangeEvent event) {
        if (!challenging(event.getDifficulty()) && !event.getWorld().isHardcore()) release(event.getWorld());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        if (event.getTarget() == null) return;
        var fight = encounterOf(event.getEntity());
        if (fight != null && !event.getTarget().equals(fight.player)) event.setCancelled(true);
    }

    private void checkOrphan(Entity entity) {
        if (entity instanceof Monster mob) {
            if (mob.getPersistentDataContainer().has(mobKey, PersistentDataType.INTEGER) && encounterOf(mob) == null)
                mob.remove();
        } else if (entity instanceof BlockDisplay display
                && display.getPersistentDataContainer().has(beamKey, PersistentDataType.BYTE)) {
            var fight = byWorld.get(display.getWorld().getUID());
            if (fight == null || !fight.owns(display)) display.remove();
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) checkOrphan(entity);
    }

    private void startBeams() {
        var visuals = settings.visuals();
        if (!visuals.beam() || beamTask != null) return;
        beamTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (var fight : fights) {
                if (!current(fight) || !fight.started()) continue;
                fight.renderBeam(beamKey, visuals);
                // A listener can cancel the encounter during display creation.
                if (!current(fight) || !settings.visuals().beam()) fight.removeBeam();
            }
        }, visuals.interval(), visuals.interval());
    }

    private void stopBeams() {
        if (beamTask != null) beamTask.cancel();
        beamTask = null;
    }

    private void tick() {
        for (var fight : fights) {
            if (!ongoing(fight) || !fight.started()) continue;
            // A cancelled death can still revive the old entity during the one-tick handoff.
            if (!fight.transitioning && (!fight.mob.isValid() || fight.mob.isDead() || fight.mob.getWorld() != fight.world)) {
                finish(fight, Outcome.ERROR);
                continue;
            }
            fight.updateBars(settings, System.currentTimeMillis());
        }
    }

    void release(World world) {
        lastOmen.remove(world.getUID());
        var fight = byWorld.get(world.getUID());
        if (fight != null) finish(fight, Outcome.CANCELLED);
    }

    private void finish(NightmareEncounter fight, Outcome outcome) {
        if (!byOwner.remove(fight.id, fight)) return;
        byWorld.remove(fight.world.getUID(), fight);
        fights = byOwner.values().toArray(NightmareEncounter[]::new);
        if (fights.length == 0) stopBeams();
        fight.cleanup();
        trace("Finished Nightmare for " + fight.id + ": " + outcome);
        if (settings.visuals().outcomes() && (outcome == Outcome.VICTORY || outcome == Outcome.DEFEAT)) {
            String name = NightmareWave.publicName(fight.player);
            String message = outcome == Outcome.VICTORY
                    ? name + " has conquered the Nightmare and escaped the shadows!"
                    : name + " has succumbed to the Nightmare. The shadows claim another victim...";
            Bukkit.broadcast(PREFIX.append(Component.text(message,
                    outcome == Outcome.VICTORY ? NamedTextColor.GREEN : NamedTextColor.RED)));
        }
    }

    void shutdown() {
        maintenance.cancel();
        stopBeams();
        try {
            for (var fight : fights) finish(fight, Outcome.CANCELLED);
        } finally {
            cooldowns.close();
        }
    }
}
