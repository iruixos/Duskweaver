package com.iruixos.duskweaver;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.util.Transformation;
import org.joml.Vector3f;
import org.joml.Quaternionf;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;

import java.io.IOException;
import java.util.*;

/** Optional Nightmare encounters; all entity and world operations run on the primary server thread. */
final class NightmareManager implements Listener {
    private final DuskweaverPlugin plugin;
    private final NamespacedKey mobKey;
    private final NamespacedKey beamKey;
    private final NamespacedKey ownerKey;
    private final CooldownStore cooldowns;
    private NightmareSettings settings;
    private final Map<UUID, Encounter> encounters = new HashMap<>();
    private final Map<UUID, BukkitTask> pending = new HashMap<>();
    private final Map<UUID, World> pendingWorlds = new HashMap<>();
    private int startDelaySeconds;
    private boolean debug;
    private final Map<UUID, UUID> lastAttackers = new HashMap<>();
    private enum Outcome { VICTORY, DEFEAT, CANCELLED, TIMEOUT, ERROR }
    private void trace(String message) { if (debug) plugin.getLogger().info("[Nightmare debug] " + message); }
    private BukkitTask maintenance;
    private boolean enabled;
    private double chance;
    private long cooldownMillis;
    private int timeoutSeconds;
    private boolean countdownBossbarEnabled;
    private int radius, vertical;
    private int pathAttempts, pathNodeBudget;
    private BukkitTask beamTask;
    private boolean beamEnabled;
    private boolean spawnExplosionEnabled;
    private boolean outcomeBroadcastEnabled;
    private int beamHeight;
    private int beamIntervalTicks;
    private final Map<UUID, UUID> beamDisplays = new HashMap<>();
    private boolean normalBeds, strawBeds;
    private final Random random = new Random();

    private static final class Encounter {
        UUID mob;
        BossBar bar;
        BossBar countdownBar;
        long started;
        int tier;
        World world;
        boolean transitioning;
        Encounter(UUID mob, BossBar bar, long started, int tier, World world) {
            this.mob = mob; this.bar = bar; this.started = started; this.tier = tier; this.world = world;
        }
        UUID mob() { return mob; }
        BossBar bar() { return bar; }
        long started() { return started; }
    }

    boolean hasActiveNightmare(World world) {
        if (!nightmaresAllowed(world)) return false;
        return pendingWorlds.containsValue(world) || encounters.values().stream().anyMatch(e -> e.world.equals(world));
    }

    /** Pending encounters block night skipping but must not reveal the victim. */
    boolean hasStartedNightmare(World world) {
        return encounters.values().stream().anyMatch(e -> e.world.equals(world));
    }

    String affectedPlayer(World world) {
        for (var entry : encounters.entrySet()) {
            if (entry.getValue().world.equals(world)) {
                Player p = Bukkit.getPlayer(entry.getKey());
                return p == null ? "A player" : p.getName();
            }
        }
        for (var entry : pendingWorlds.entrySet()) if (entry.getValue().equals(world)) {
            Player p = Bukkit.getPlayer(entry.getKey());
            return p == null ? "A player" : p.getName();
        }
        return "A player";
    }

    /** Easy and Peaceful disable the entire module, including world sleep locks. */
    private boolean nightmaresAllowed(World world) {
        Difficulty difficulty = world.getDifficulty();
        return enabled && cooldowns.usable() && plugin.isManagedWorld(world)
                && difficulty != Difficulty.EASY && difficulty != Difficulty.PEACEFUL;
    }

    private int rewardMultiplier(World world) {
        return switch (world.getDifficulty()) {
            case HARD -> settings.hardMultiplier();
            case NORMAL -> settings.normalMultiplier();
            default -> 0;
        };
    }

    String status(World world, Player viewer) {
        String state = !enabled ? "Nightmares disabled" : !cooldowns.usable() ? "Nightmares paused (cooldown storage)"
                : !nightmaresAllowed(world) ? "Nightmares unavailable at this difficulty" : "no active Nightmare";
        for (Encounter value : encounters.values())
            if (world.equals(value.world)) state = "Nightmare tier " + value.tier;
        if (viewer != null) {
            long remaining = Math.max(0, cooldowns.until(viewer.getUniqueId()) - System.currentTimeMillis());
            state += " · your cooldown " + (remaining / 60000 + (remaining % 60000 == 0 ? 0 : 1)) + " min";
        }
        return state;
    }

    NightmareManager(DuskweaverPlugin plugin) {
        this.plugin = plugin;
        mobKey = new NamespacedKey(plugin, "nightmare_mob");
        beamKey = new NamespacedKey(plugin, "nightmare_beam");
        ownerKey = new NamespacedKey(plugin, "nightmare_owner");
        cooldowns = new CooldownStore(plugin.getDataFolder().toPath().resolve("nightmare-progress.yml"), plugin.getLogger());
        configure();
        recoverOrphans();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        maintenance = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    /** Remove Nightmare entities that survived an unclean server termination.
     * Loaded chunks are scanned immediately; later chunks are cleaned when loaded.
     */
    private void recoverOrphans() {
        for (World world : Bukkit.getWorlds())
            for (Chunk chunk : world.getLoadedChunks())
                if (chunk.isEntitiesLoaded()) for (Entity entity : chunk.getEntities()) checkOrphan(entity);
    }

    private void checkOrphan(Entity entity) {
        var tags = entity.getPersistentDataContainer();
        if (!tags.has(mobKey, PersistentDataType.INTEGER) && !tags.has(beamKey, PersistentDataType.BYTE)) return;
        UUID id = entity.getUniqueId();
        if (encounters.values().stream().noneMatch(e -> id.equals(e.mob)) && !beamDisplays.containsValue(id)) entity.remove();
    }

    @EventHandler public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) checkOrphan(entity);
    }

    void configure() {
        var cfg = plugin.settings();
        enabled = cfg.getBoolean("nightmares.enabled", true);
        debug = cfg.getBoolean("nightmares.debug", false);
        settings = plugin.nightmareSettings();
        chance = Math.max(0, Math.min(100, cfg.getDouble("nightmares.spawn-chance-percent", 5)));
        cooldownMillis = Math.max(0L, cfg.getLong("nightmares.cooldown-minutes", 120)) * 60000L;
        timeoutSeconds = Math.max(10, cfg.getInt("nightmares.encounter-timeout-seconds", 300));
        countdownBossbarEnabled = cfg.getBoolean("nightmares.countdown-bossbar.enabled", true);
        for (var entry : encounters.entrySet()) {
            Encounter active = entry.getValue();
            if (!countdownBossbarEnabled && active.countdownBar != null) {
                active.countdownBar.removeAll();
                active.countdownBar = null;
            } else if (countdownBossbarEnabled && active.countdownBar == null) {
                Player viewer = Bukkit.getPlayer(entry.getKey());
                if (viewer != null) active.countdownBar = createCountdownBar(viewer);
            }
        }
        startDelaySeconds = Math.max(0, Math.min(30, cfg.getInt("nightmares.start-delay-seconds", 5)));
        radius = Math.max(2, Math.min(24, cfg.getInt("nightmares.search-radius", 12)));
        vertical = Math.max(1, Math.min(16, cfg.getInt("nightmares.vertical-search-range", 16)));
        pathAttempts = Math.max(1, Math.min(100, cfg.getInt("nightmares.pathfinding.random-attempts", 20)));
        pathNodeBudget = Math.max(128, Math.min(12000, cfg.getInt("nightmares.pathfinding.max-visited-nodes", 3000)));
        normalBeds = cfg.getBoolean("nightmares.regular-beds", true);
        strawBeds = cfg.getBoolean("nightmares.straw-beds", true);
        beamEnabled = cfg.getBoolean("nightmares.visuals.beam.enabled", true);
        spawnExplosionEnabled = cfg.getBoolean("nightmares.visuals.spawn-explosion.enabled", true);
        outcomeBroadcastEnabled = cfg.getBoolean("nightmares.broadcasts.outcomes.enabled", true);
        beamHeight = Math.max(2, Math.min(32, cfg.getInt("nightmares.visuals.beam.height-blocks", 12)));
        beamIntervalTicks = Math.max(1, Math.min(40, cfg.getInt("nightmares.visuals.beam.interval-ticks", 5)));
        if (beamTask != null) beamTask.cancel();
        if (!beamEnabled) clearBeams();
        if (beamEnabled) beamTask = Bukkit.getScheduler().runTaskTimer(plugin, this::renderBeams,
                beamIntervalTicks, beamIntervalTicks);
        if (!enabled) {
            for (UUID id : new ArrayList<>(pending.keySet())) cancelPending(id);
            for (UUID id : new ArrayList<>(encounters.keySet())) finish(id, true, Outcome.CANCELLED);
        }
    }

    private boolean isBed(Block block) {
        String type = block.getType().name();
        if (type.contains("STRAW") && type.contains("BED")) return strawBeds;
        return normalBeds && type.endsWith("_BED");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBed(PlayerBedEnterEvent event) {
        // Do not override vanilla bed spawn handling: it respects final cancellation,
        // dimension rules and the bed's obstruction state.
        if (!nightmaresAllowed(event.getPlayer().getWorld()) || !plugin.isManagedWorld(event.getPlayer().getWorld()) || !isBed(event.getBed())) return;
        if (hasActiveNightmare(event.getPlayer().getWorld())) {
            Player sleeper = event.getPlayer();
            if (hasStartedNightmare(sleeper.getWorld()))
                sleeper.sendMessage(prefix().append(Component.text(
                        affectedPlayer(sleeper.getWorld()) + " has been swallowed by the Nightmare! " +
                        "You must dispel the shadows tormenting them before the night can pass.", NamedTextColor.LIGHT_PURPLE)));
            event.setCancelled(true);
            return;
        }
        if (event.isCancelled()) return;
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        if (hasActiveNightmare(player.getWorld()) || encounters.containsKey(id)) return;
        if (System.currentTimeMillis() < cooldowns.until(id)) {
            trace("Sleep ignored: cooldown active for " + player.getName());
            return;
        }
        if (chance <= 0) return;
        boolean selected = chance >= 100 || random.nextDouble() * 100 < chance;
        if (!selected && !debug) return;
        Block bed = event.getBed();
        Location spawn = findUnsafeSpawn(bed);
        if (spawn == null) {
            trace("Sleep safe: no reachable dark spawn for " + player.getName());
            return;
        }
        if (!selected) {
            trace("Sleep unsafe, but Nightmare probability roll failed for " + player.getName());
            return;
        }
        if (pending.containsKey(id)) return;
        pendingWorlds.put(id, player.getWorld());
        trace("Pending Nightmare for " + player.getName() + " at " + bed.getLocation());
        Bukkit.broadcast(prefix().append(Component.text(
                "Something doesn't seem quite right this evening...", NamedTextColor.RED)));
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pending.remove(id);
            World originalWorld = pendingWorlds.remove(id);
            if (originalWorld == null || !player.isOnline() || player.isDead()
                    || !nightmaresAllowed(player.getWorld())
                    || !player.getWorld().equals(originalWorld) || encounters.containsKey(id)
                    || hasActiveNightmare(originalWorld)
                    || System.currentTimeMillis() < cooldowns.until(id)
                    || !isBed(bed) || !player.isSleeping()
                    || player.getLocation().distanceSquared(bed.getLocation()) > 16) {
                trace("Pending Nightmare cancelled for " + player.getName());
                return;
            }
            Location safeSpawn = validateSpawn(spawn) ? spawn : findUnsafeSpawn(bed);
            if (safeSpawn == null) {
                trace("Pending Nightmare has no safe spawn for " + player.getName());
                return;
            }
            begin(player, safeSpawn);
        }, startDelaySeconds * 20L + 1L);
        pending.put(id, task);
    }

    /** Beta-inspired reachability: bounded flood fill from the bedside, then sample
     * dark, spawnable cells reachable through corridors and OPEN doors. No NMS,
     * chunk loading, entity spawning, or pathfinding tasks are performed here.
     */
    private Location findUnsafeSpawn(Block bed) {
        World world = bed.getWorld();
        if (!nightmaresAllowed(world)) return null;
        final int bx = bed.getX(), by = bed.getY(), bz = bed.getZ();
        final int[][] directions = {{1,0},{-1,0},{0,1},{0,-1}};
        ArrayDeque<Block> queue = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        // The bed occupies the target space; a monster needs to reach an adjacent tile.
        for (int[] dir : directions) {
            Block neighbor = loadedBlock(world, bx + dir[0], by, bz + dir[1]);
            if (walkable(neighbor) && visited.add(positionKey(neighbor))) queue.add(neighbor);
        }
        if (queue.isEmpty()) {
            trace("Bed has no accessible adjacent standing position");
            return null;
        }
        List<Location> candidates = new ArrayList<>();
        int examined = 0;
        while (!queue.isEmpty() && examined < pathNodeBudget) {
            Block current = queue.removeFirst();
            examined++;
            int dx = current.getX() - bx, dz = current.getZ() - bz;
            if (dx * dx + dz * dz >= 9 && spawnableDark(current))
                candidates.add(current.getLocation().add(0.5, 0, 0.5));
            for (int[] dir : directions) {
                int nx = current.getX() + dir[0], nz = current.getZ() + dir[1];
                int rx = nx - bx, rz = nz - bz;
                if (rx * rx + rz * rz > radius * radius) continue;
                // A one-block rise or drop is traversable; larger jumps are not.
                for (int dy : new int[]{0, 1, -1}) {
                    int ny = current.getY() + dy;
                    if (Math.abs(ny - by) > vertical) continue;
                    Block next = loadedBlock(world, nx, ny, nz);
                    if (!walkable(next)) continue;
                    if (dy > 0 && !headClear(current.getRelative(0, 2, 0))) continue;
                    if (dy < 0 && !headClear(next.getRelative(0, 2, 0))) continue;
                    if (visited.add(positionKey(next))) queue.addLast(next);
                    break;
                }
            }
        }
        if (candidates.isEmpty()) {
            trace("No dark spawn reachable from bed; visited " + examined + " path nodes");
            return null;
        }
        // Beta-like random selection, with a bounded fallback so a valid doorway
        // isn't missed solely because twenty random samples chose other locations.
        for (int attempt = 0; attempt < pathAttempts; attempt++) {
            Location choice = candidates.get(random.nextInt(candidates.size()));
            if (validateSpawn(choice)) {
                trace("Unsafe bed: reachable dark spawn found; visited " + examined + " nodes");
                return choice;
            }
        }
        for (Location choice : candidates) if (validateSpawn(choice)) return choice;
        trace("Reachable positions found but no valid Nightmare spawn");
        return null;
    }

    private Block loadedBlock(World world, int x, int y, int z) {
        if (y <= world.getMinHeight() || y + 2 >= world.getMaxHeight()
                || !world.isChunkLoaded(x >> 4, z >> 4)) return null;
        return world.getBlockAt(x, y, z);
    }

    private long positionKey(Block block) {
        return ((long) (block.getX() & 0x3ffffff) << 38)
                | ((long) (block.getZ() & 0x3ffffff) << 12)
                | (block.getY() & 0xfff);
    }

    private boolean headClear(Block block) {
        if (block == null || block.isLiquid()) return false;
        if (block.getBlockData() instanceof Openable openable) return openable.isOpen();
        return block.isPassable();
    }

    private boolean walkable(Block feet) {
        if (feet == null || !headClear(feet) || !headClear(feet.getRelative(0, 1, 0))) return false;
        Block ground = feet.getRelative(0, -1, 0);
        return ground.getType().isSolid() && !ground.isPassable();
    }

    private boolean spawnableDark(Block feet) {
        // Block light zero matches the most conservative modern hostile spawning
        // condition; skylight is deliberately not used as a proxy for block light.
        return walkable(feet) && feet.getLightFromBlocks() == 0;
    }

    private boolean validateSpawn(Location loc) {
        if (loc == null || loc.getWorld() == null) return false;
        Block feet = loc.getBlock();
        return loc.getWorld().isChunkLoaded(feet.getX() >> 4, feet.getZ() >> 4)
                && feet.isPassable() && feet.getRelative(0, 1, 0).isPassable()
                && feet.getRelative(0, -1, 0).getType().isSolid()
                && feet.getType() != Material.LAVA && feet.getType() != Material.WATER;
    }

    /** Encounter placement is independent of the dark, naturally spawnable eligibility cell.
     * Prioritize close, collision-free locations even in illuminated rooms. Search only
     * loaded chunks; never generate terrain. Two blocks of headroom suffice for zombies.
     */
    private Location findEncounterSpawn(Player player, EntityType type) {
        Location anchor = player.getLocation();
        World world = anchor.getWorld();
        if (world == null) return null;
        Block base = anchor.getBlock();
        // Keep monsters out of the player's own block; favor a nearby standing tile.
        // Larger monsters (spiders, ravagers, etc.) require a wider footprint.
        for (int distance = 2; distance <= 6; distance++) {
            List<int[]> offsets = new ArrayList<>();
            for (int dx = -distance; dx <= distance; dx++) {
                for (int dz = -distance; dz <= distance; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == distance)
                        offsets.add(new int[]{dx, dz});
                }
            }
            Collections.shuffle(offsets, random);
            for (int[] offset : offsets) {
                for (int dy : new int[]{0, -1, 1}) {
                    Block feet = loadedBlock(world, base.getX() + offset[0], base.getY() + dy, base.getZ() + offset[1]);
                    if (!canPlaceEncounterMob(feet, type)) continue;
                    Location result = feet.getLocation().add(0.5, 0, 0.5);
                    // Do not spawn on top of a roof: prefer the player's floor level.
                    if (Math.abs(result.getY() - anchor.getY()) > 1.5) continue;
                    return result;
                }
            }
        }
        return null;
    }

    private boolean canPlaceEncounterMob(Block feet, EntityType type) {
        double width = type == EntityType.SPIDER ? 1.4 : type == EntityType.CAVE_SPIDER ? 0.7 : 0.65;
        double height = type == EntityType.WITHER_SKELETON ? 2.4 : 1.95;
        if (feet == null) return false;
        World world = feet.getWorld();
        double half = width / 2.0;
        double cx = feet.getX() + 0.5, cz = feet.getZ() + 0.5;
        int minX = (int) Math.floor(cx - half), maxX = (int) Math.floor(cx + half);
        int minZ = (int) Math.floor(cz - half), maxZ = (int) Math.floor(cz + half);
        int headBlocks = (int) Math.ceil(height);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                Block column = loadedBlock(world, x, feet.getY(), z);
                if (column == null) return false;
                Block floor = column.getRelative(0, -1, 0);
                if (!floor.getType().isSolid() || floor.isPassable()) return false;
                for (int y = 0; y < headBlocks; y++) {
                    Block space = loadedBlock(world, x, feet.getY() + y, z);
                    if (space == null || !headClear(space)) return false;
                }
            }
        }
        return true;
    }

    private void begin(Player player, Location spawn) {
        spawnWave(player, spawn, 1);
    }

    private void spawnWave(Player player, Location fallback, int tier) {
        UUID id = player.getUniqueId();
        NightmareSettings.Tier definition = settings.tier(tier);
        List<EntityType> choices = new ArrayList<>(definition.monsters());
        Collections.shuffle(choices, random);
        EntityType type = null;
        Location spawn = null;
        for (EntityType choice : choices) {
            spawn = findEncounterSpawn(player, choice);
            if (spawn == null && fallback != null && canPlaceEncounterMob(fallback.getBlock(), choice)) spawn = fallback;
            if (spawn != null) { type = choice; break; }
        }
        if (spawn == null) {
            trace("No collision-free spawn for tier " + tier + " owner " + id);
            failSpawn(player);
            return;
        }
        LivingEntity mob;
        try {
            mob = (LivingEntity) spawn.getWorld().spawnEntity(spawn, type);
        } catch (Exception ex) {
            plugin.getLogger().warning("Nightmare stage " + tier + " spawn failed for " + player.getName()
                    + ": " + ex.getMessage());
            failSpawn(player);
            return;
        }
        if (!mob.isValid()) {
            plugin.getLogger().warning("Nightmare stage " + tier + " spawn produced an invalid entity for " + player.getName());
            failSpawn(player);
            return;
        }
        BossBar bar = null;
        BossBar initialCountdownBar = null;
        try {
            // Visual and audio only: no TNT, explosions, entity damage, knockback or block changes.
            if (spawnExplosionEnabled) {
                Location effectAt = mob.getLocation().clone().add(0, mob.getHeight() * 0.5, 0);
                effectAt.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, effectAt, 1);
                effectAt.getWorld().playSound(effectAt, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.0f);
            }
            mob.getPersistentDataContainer().set(mobKey, PersistentDataType.INTEGER, tier);
            mob.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, id.toString());
            double hp = definition.health();
            var attribute = mob.getAttribute(Attribute.MAX_HEALTH);
            if (attribute != null) {
                attribute.setBaseValue(hp);
                mob.setHealth(Math.min(hp, attribute.getValue()));
            }
            if (mob instanceof Mob m) {
                EntityEquipment eq = m.getEquipment();
                if (eq != null) {
                    List<Material> armor = definition.armor();
                    if (!armor.isEmpty()) {
                        eq.setHelmet(armorPiece(armor.get(0), definition.protection(), definition.thorns()));
                        eq.setChestplate(armorPiece(armor.get(1), definition.protection(), definition.thorns()));
                        eq.setLeggings(armorPiece(armor.get(2), definition.protection(), definition.thorns()));
                        eq.setBoots(armorPiece(armor.get(3), definition.protection(), definition.thorns()));
                        eq.setHelmetDropChance(0); eq.setChestplateDropChance(0);
                        eq.setLeggingsDropChance(0); eq.setBootsDropChance(0);
                    }
                    if (tier == 3 && type == EntityType.HUSK) {
                        eq.setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
                        eq.setItemInMainHandDropChance(0.0f);
                    }
                }
            }
            if (mob instanceof Mob m) m.setTarget(player);
            if (tier <= 2) {
                String name = definition.displayName();
                mob.customName(Component.text(name == null || name.isBlank() ? "Nightmare Shadow" : name, NamedTextColor.DARK_PURPLE));
                mob.setCustomNameVisible(true);
            }
            if (tier == 3) {
                // Administrators can replace either pool independently. Empty lists fall back
                // to a safe generic entry, avoiding nextInt(0) and preserving boss-bar creation.
                List<String> names = definition.names();
                List<String> titles = definition.titles();
                String name = names.get(random.nextInt(names.size())) + ", "
                        + titles.get(random.nextInt(titles.size()));
                mob.customName(Component.text(name, NamedTextColor.DARK_PURPLE));
                mob.setCustomNameVisible(true);
                if (definition.bossBar()) {
                    bar = Bukkit.createBossBar(name, BarColor.PURPLE, BarStyle.SOLID);
                    bar.addPlayer(player);
                }
            }
            removeBeam(id);
            Encounter encounter = encounters.get(id);
            if (encounter != null) lastAttackers.remove(encounter.mob);
            if (encounter == null) {
                Encounter created = new Encounter(mob.getUniqueId(), bar, System.currentTimeMillis(), tier, player.getWorld());
                if (countdownBossbarEnabled) {
                    initialCountdownBar = createCountdownBar(player);
                    created.countdownBar = initialCountdownBar;
                    updateCountdownBar(created, System.currentTimeMillis());
                }
                cooldowns.record(id, Math.addExact(created.started(), cooldownMillis));
                encounters.put(id, created);
            } else {
                if (encounter.bar != null) encounter.bar.removeAll();
                encounter.mob = mob.getUniqueId();
                encounter.bar = bar;
                encounter.tier = tier;
                // Timeout is measured across the entire encounter, not per wave.
                encounter.transitioning = false;
            }
        } catch (IOException | RuntimeException ex) {
            mob.remove();
            if (bar != null) bar.removeAll();
            if (initialCountdownBar != null) initialCountdownBar.removeAll();
            plugin.getLogger().warning("Nightmare setup failed: " + ex.getMessage());
            failSpawn(player);
            return;
        }
        // Wake the player after the sleep transition, before the countdown can complete.
        if (player.isSleeping()) player.wakeup(false);
        if (tier == 1) {
            Bukkit.broadcast(prefix().append(Component.text(
                    player.getName() + " has been swallowed by the Nightmare! " +
                    "You must dispel the shadows tormenting them before the night can pass.",
                    NamedTextColor.LIGHT_PURPLE)));
            player.sendMessage(prefix().append(Component.text("The Nightmare has begun...", NamedTextColor.DARK_PURPLE)));
        }
        else player.sendMessage(prefix().append(Component.text("The Nightmare deepens...", NamedTextColor.DARK_PURPLE)));
        String omen = switch (tier) {
            case 1 -> "A sinister presence stirs beyond your dreams.";
            case 2 -> "The shadows gather, and your restless slumber grows darker.";
            default -> "The veil between nightmare and reality begins to shatter.";
        };
        player.sendMessage(Component.text(omen + " (Stage " + tier + " of 3)", NamedTextColor.LIGHT_PURPLE));
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_STARE, 0.8f, 0.6f);
    }

    private void failSpawn(Player player) {
        if (encounters.containsKey(player.getUniqueId())) finish(player.getUniqueId(), true, Outcome.ERROR);
        player.sendMessage(prefix().append(Component.text(
                "The Nightmare fades unexpectedly. You may rest again.", NamedTextColor.GRAY)));
    }

    private ItemStack armorPiece(Material material, int protection, int thorns) {
        ItemStack item = new ItemStack(material);
        if (protection > 0) item.addUnsafeEnchantment(Enchantment.PROTECTION, protection);
        if (thorns > 0) item.addUnsafeEnchantment(Enchantment.THORNS, thorns);
        return item;
    }

    /** A conversion replaces the entity UUID that owns the current wave. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTransform(org.bukkit.event.entity.EntityTransformEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(mobKey, PersistentDataType.INTEGER))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void suppressDrops(EntityDeathEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(mobKey, PersistentDataType.INTEGER)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (event.isCancelled()) return;
        LivingEntity mob = event.getEntity();
        Integer tier = mob.getPersistentDataContainer().get(mobKey, PersistentDataType.INTEGER);
        String owner = mob.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (tier == null || owner == null) return;
        UUID id;
        try { id = UUID.fromString(owner); } catch (IllegalArgumentException ex) { return; }
        Encounter encounter = encounters.get(id);
        if (encounter == null || encounter.transitioning || !encounter.mob.equals(mob.getUniqueId())) return;
        encounter.transitioning = true;
        Player killer = mob.getKiller();
        UUID last = lastAttackers.get(mob.getUniqueId());
        boolean success = (killer != null && killer.getUniqueId().equals(id)) || id.equals(last);
        Location at = mob.getLocation().clone();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (encounters.get(id) != encounter || !encounter.mob.equals(mob.getUniqueId())) return;
            if (event.isCancelled() || mob.isValid() && !mob.isDead()) {
                encounter.transitioning = false;
                return;
            }
            try { resolveDeath(id, tier, at, success); }
            catch (RuntimeException ex) {
                plugin.getLogger().severe("Nightmare settlement failed: " + ex.getMessage());
                finish(id, true, Outcome.ERROR);
            }
        });
    }

    private void resolveDeath(UUID id, int tier, Location at, boolean success) {
        Player recipient = Bukkit.getPlayer(id);
        if (success) {
            if (recipient != null) award(recipient, tier, at);
            if (tier == 3) {
                if (recipient != null) recipient.sendMessage(prefix().append(Component.text(
                        "You've awakened from the Nightmare!", NamedTextColor.LIGHT_PURPLE)));
                if (recipient != null) recipient.showTitle(net.kyori.adventure.title.Title.title(
                        Component.text("You've escaped the Nightmare", NamedTextColor.GOLD),
                        Component.text("...this time.", NamedTextColor.LIGHT_PURPLE),
                        net.kyori.adventure.title.Title.Times.times(
                                java.time.Duration.ofMillis(500),
                                java.time.Duration.ofSeconds(4),
                                java.time.Duration.ofSeconds(1))));
                if (recipient != null) recipient.playSound(recipient.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            }
            if (tier < 3) {
                if (recipient == null || !recipient.isValid() || recipient.isDead()) {
                    finish(id, false, Outcome.CANCELLED);
                } else {
                    spawnWave(recipient, at, tier + 1);
                }
                return;
            }
        }
        finish(id, false, success && tier == 3 ? Outcome.VICTORY : Outcome.DEFEAT);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNightmareDamage(EntityDamageByEntityEvent event) {
        if (event.isCancelled() || event.getFinalDamage() <= 0 || !(event.getEntity() instanceof LivingEntity mob)
                || !mob.getPersistentDataContainer().has(mobKey, PersistentDataType.INTEGER)) return;
        Entity attacker = event.getDamager();
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter)
            attacker = shooter;
        if (attacker instanceof Tameable tame && tame.getOwner() instanceof Player owner)
            attacker = owner;
        if (attacker instanceof Player player)
            lastAttackers.put(mob.getUniqueId(), player.getUniqueId());
    }

    private void award(Player player, int tier, Location at) {
        if (!settings.rewardsEnabled()) return;
        int multiplier = rewardMultiplier(at.getWorld());
        if (multiplier <= 0) return;
        NightmareSettings.Tier definition = settings.tier(tier);
        List<NightmareSettings.Reward> available = new ArrayList<>(definition.rewards());
        int count = Math.min(available.size(), definition.rolls());
        for (int n = 0; n < count; n++) {
            long total = available.stream().mapToLong(NightmareSettings.Reward::weight).sum();
            long roll = random.nextLong(total);
            int selected = 0;
            while (roll >= available.get(selected).weight()) {
                roll -= available.get(selected).weight();
                selected++;
            }
            var reward = available.remove(selected);
            Material material = reward.material();
            int amount = (int) Math.min(100000L, (long) (reward.min() + random.nextInt(reward.max() - reward.min() + 1)) * multiplier);
            int awarded = amount;
            while (amount > 0) {
                int stack = Math.min(amount, material.getMaxStackSize());
                // Deliver to inventory first; drop only portions that do not fit.
                Map<Integer, ItemStack> overflow = player.getInventory().addItem(new ItemStack(material, stack));
                for (ItemStack leftover : overflow.values()) {
                    if (leftover != null && leftover.getAmount() > 0)
                        player.getWorld().dropItemNaturally(player.getLocation(), leftover);
                }
                amount -= stack;
            }
            player.sendMessage(prefix().append(Component.text(
                    "Nightmare reward: " + material + " x" + awarded, NamedTextColor.GOLD)));
        }
    }

    /** A narrow luminous glass BlockDisplay approximates a continuous beacon shaft.
     * No real blocks are placed or modified. The display teleports with its mob. */
    private void renderBeams() {
        Set<UUID> active = new HashSet<>();
        for (var entry : encounters.entrySet()) {
            UUID owner = entry.getKey();
            Encounter encounter = entry.getValue();
            if (encounter.transitioning) { removeBeam(owner); continue; }
            Entity entity = Bukkit.getEntity(encounter.mob);
            if (!(entity instanceof LivingEntity mob) || !mob.isValid() || mob.isDead()) {
                removeBeam(owner); continue;
            }
            active.add(owner);
            Location loc = mob.getLocation().add(0, mob.getHeight() + 0.15, 0);
            UUID displayId = beamDisplays.get(owner);
            Entity existing = displayId == null ? null : Bukkit.getEntity(displayId);
            BlockDisplay display;
            if (existing instanceof BlockDisplay blockDisplay && existing.isValid()) {
                display = blockDisplay;
            } else {
                removeBeam(owner);
                display = loc.getWorld().spawn(loc, BlockDisplay.class, d -> {
                    d.getPersistentDataContainer().set(beamKey, PersistentDataType.BYTE, (byte) 1);
                    d.setBlock(Bukkit.createBlockData(Material.LIGHT_BLUE_STAINED_GLASS));
                    d.setTransformation(new Transformation(
                            new Vector3f(-0.16f, 0f, -0.16f), new Quaternionf(),
                            new Vector3f(0.32f, beamHeight, 0.32f), new Quaternionf()));
                    d.setBrightness(new Display.Brightness(15, 15));
                    d.setViewRange(1.5f);
                    d.setPersistent(false);
                    d.setInterpolationDuration(Math.max(1, beamIntervalTicks));
                    d.setTeleportDuration(Math.min(beamIntervalTicks, 59));
                });
                beamDisplays.put(owner, display.getUniqueId());
            }
            display.teleport(loc);
        }
        for (UUID owner : new HashSet<>(beamDisplays.keySet())) {
            if (!active.contains(owner)) removeBeam(owner);
        }
    }

    private void removeBeam(UUID owner) {
        UUID id = beamDisplays.remove(owner);
        if (id != null) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) entity.remove();
        }
    }

    private void clearBeams() {
        for (UUID owner : new HashSet<>(beamDisplays.keySet())) removeBeam(owner);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (event.isCancelled()) return;
        UUID id = event.getEntity().getUniqueId();
        Encounter encounter = encounters.get(id);
        BukkitTask waiting = pending.get(id);
        if (encounter == null && waiting == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (event.isCancelled()) return;
            if (waiting != null && pending.get(id) == waiting) cancelPending(id);
            if (encounter != null && encounters.get(id) == encounter) finish(id, true, Outcome.DEFEAT);
        });
    }

    @EventHandler
    public void onBedLeave(PlayerBedLeaveEvent event) {
        cancelPending(event.getPlayer().getUniqueId());
    }

    private void cancelPending(UUID id) {
        BukkitTask task = pending.remove(id);
        pendingWorlds.remove(id);
        if (task != null) task.cancel();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelPending(event.getPlayer().getUniqueId());
        if (encounters.containsKey(event.getPlayer().getUniqueId()))
            finish(event.getPlayer().getUniqueId(), true, Outcome.CANCELLED);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.isCancelled() || event.getTo() == null) return;
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        BukkitTask waiting = pending.get(id);
        if (waiting == null) return;
        Location before = event.getFrom().clone();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (event.isCancelled() || pending.get(id) != waiting) return;
            Location after = player.getLocation();
            if (after.getWorld() != before.getWorld() || before.distanceSquared(after) > 16) cancelPending(id);
        });
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        cancelPending(event.getPlayer().getUniqueId());
        if (encounters.containsKey(event.getPlayer().getUniqueId()))
            finish(event.getPlayer().getUniqueId(), true, Outcome.CANCELLED);
    }

    @EventHandler
    public void onTarget(EntityTargetEvent event) {
        String owner = event.getEntity().getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (owner == null || event.getTarget() == null) return;
        if (!(event.getTarget() instanceof Player p) || !p.getUniqueId().toString().equals(owner)) event.setCancelled(true);
    }

    /** Separate from the Tier 3 health bar; Minecraft boss bars have preset colours. */
    private BossBar createCountdownBar(Player player) {
        BossBar bar = Bukkit.createBossBar("", BarColor.PINK, BarStyle.SOLID);
        bar.addPlayer(player);
        return bar;
    }

    private void updateCountdownBar(Encounter encounter, long now) {
        BossBar bar = encounter.countdownBar;
        if (bar == null) return;
        long durationMillis = timeoutSeconds * 1000L;
        long remainingMillis = Math.max(0L, durationMillis - Math.max(0L, now - encounter.started()));
        long remainingSeconds = (remainingMillis + 999L) / 1000L;
        bar.setTitle(org.bukkit.ChatColor.GOLD + "Nightmare" + org.bukkit.ChatColor.LIGHT_PURPLE
                + " — " + String.format(java.util.Locale.ROOT, "%02d:%02d", remainingSeconds / 60, remainingSeconds % 60)
                + " Remaining");
        bar.setProgress(Math.max(0.0, Math.min(1.0, (double) remainingMillis / durationMillis)));
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(pending.keySet())) {
            World world = pendingWorlds.get(id);
            if (world == null || !nightmaresAllowed(world)) cancelPending(id);
        }
        for (UUID id : new ArrayList<>(encounters.keySet())) {
            Encounter encounter = encounters.get(id);
            if (encounter == null) continue;
            if (!nightmaresAllowed(encounter.world)) {
                finish(id, true, Outcome.CANCELLED);
                continue;
            }
            Entity entity = Bukkit.getEntity(encounter.mob());
            if (now - encounter.started() >= timeoutSeconds * 1000L) {
                finish(id, true, Outcome.TIMEOUT); continue;
            }
            updateCountdownBar(encounter, now);
            // The one-tick transition between stages must remain active and keep sleep locked.
            if (encounter.transitioning) continue;
            if (!(entity instanceof LivingEntity mob) || !mob.isValid() || mob.isDead()) {
                // Do not leave the world indefinitely locked if an entity was removed
                // by another plugin or an unexpected event.
                finish(id, false, Outcome.ERROR);
                continue;
            }
            if (encounter.bar() != null) {
                double max = mob.getAttribute(Attribute.MAX_HEALTH) == null ? 1 : mob.getAttribute(Attribute.MAX_HEALTH).getValue();
                encounter.bar().setProgress(Math.max(0, Math.min(1, mob.getHealth() / max)));
            }
        }
    }

    private void finish(UUID id, boolean removeMob) {
        finish(id, removeMob, Outcome.CANCELLED);
    }

    private void finish(UUID id, boolean removeMob, Outcome outcome) {
        Encounter encounter = encounters.remove(id);
        if (encounter == null) return;
        trace("Finished Nightmare for " + id + ": " + outcome);
        if (outcomeBroadcastEnabled && (outcome == Outcome.VICTORY || outcome == Outcome.DEFEAT)) {
            Player player = Bukkit.getPlayer(id);
            String name = player != null ? player.getName() : Bukkit.getOfflinePlayer(id).getName();
            if (name == null) name = "A player";
            String message = outcome == Outcome.VICTORY
                    ? name + " has conquered the Nightmare and escaped the shadows!"
                    : name + " has succumbed to the Nightmare. The shadows claim another victim...";
            Bukkit.broadcast(prefix().append(Component.text(message,
                    outcome == Outcome.VICTORY ? NamedTextColor.GREEN : NamedTextColor.RED)));
        }
        if (encounter.bar() != null) encounter.bar().removeAll();
        if (encounter.countdownBar != null) encounter.countdownBar.removeAll();
        removeBeam(id);
        lastAttackers.remove(encounter.mob());
        if (removeMob) {
            Entity entity = Bukkit.getEntity(encounter.mob());
            if (entity != null) entity.remove();
        }
    }

    private Component prefix() {
        return Component.text("[", NamedTextColor.DARK_PURPLE)
                .append(Component.text("Duskweaver", NamedTextColor.GOLD))
                .append(Component.text("] ", NamedTextColor.DARK_PURPLE));
    }

    void shutdown() {
        outcomeBroadcastEnabled = false;
        for (UUID id : new ArrayList<>(pending.keySet())) cancelPending(id);
        if (maintenance != null) maintenance.cancel();
        if (beamTask != null) beamTask.cancel();
        clearBeams();
        for (UUID id : new ArrayList<>(encounters.keySet())) finish(id, true);
        cooldowns.close();
    }
}
