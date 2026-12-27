package com.iruixos.duskweaver;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Random;

/**
 * Bounded, server-thread ground search. Scratch space is reused between attempts and holds
 * only relative indices, never chunks, players or worlds. Eligibility and placement differ
 * because a monster can approach a lit room from a dark corridor.
 */
final class NightmareSearch {
    private static final byte BLOCKED = 1, WALKABLE = 2, QUEUED = 3;
    private static final int[] DX = {1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 1, -1};
    private static final int[] STEPS = {0, 1, -1};
    private static final int[] FLOORS = {0, -1, 1};

    private final NightmareSettings.Search limits;
    private final Random random;
    private final int width, layer;
    private final byte[] state;
    private final int[] queue, candidates;
    private final int[][] rings = new int[5][];
    private int tail;

    NightmareSearch(NightmareSettings.Search limits, Random random) {
        this.limits = limits;
        this.random = random;
        width = 2 * limits.radius() + 1;
        layer = width * width;
        state = new byte[layer * (2 * limits.vertical() + 1)];
        queue = new int[Math.min(state.length, limits.nodes())];
        candidates = new int[queue.length];
        for (int distance = 2; distance <= 6; distance++) {
            int[] ring = new int[8 * distance];
            int i = 0;
            for (int dx = -distance; dx <= distance; dx++) {
                for (int dz = -distance; dz <= distance; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == distance)
                        ring[i++] = (dx + 6) * 13 + dz + 6;
                }
            }
            rings[distance - 2] = ring;
        }
    }

    Location firstDark(Block bed) {
        return search(bed, null);
    }

    /** Stop at the first proof of eligibility. Only a failed close placement needs a random fallback. */
    private Location search(Block bed, EntityType fallbackType) {
        World world = bed.getWorld();
        int bx = bed.getX(), by = bed.getY(), bz = bed.getZ();
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        Arrays.fill(state, (byte) 0);
        tail = 0;
        int count = 0;
        for (int d = 0; d < 4; d++) {
            int dx = DX[d], dz = DZ[d];
            int index = index(dx, 0, dz);
            if (walkable(world, bx + dx, by, bz + dz, index)) enqueue(index);
        }
        for (int head = 0; head < tail; head++) {
            int index = queue[head];
            int dx = index % width - limits.radius();
            int dz = index % layer / width - limits.radius();
            int dy = index / layer - limits.vertical();
            Block feet = world.getBlockAt(bx + dx, by + dy, bz + dz);
            if (dx * dx + dz * dz >= 9 && feet.getLightFromBlocks() == 0
                    && feet.isPassable() && feet.getRelative(0, 1, 0).isPassable()) {
                if (fallbackType == null) return center(feet);
                candidates[count++] = index;
            }
            if (tail == queue.length) continue;
            for (int d = 0; d < 4 && tail < queue.length; d++) {
                int nx = dx + DX[d], nz = dz + DZ[d];
                if (nx * nx + nz * nz > limits.radius() * limits.radius()) continue;
                for (int step : STEPS) {
                    int ny = dy + step;
                    if (Math.abs(ny) > limits.vertical()) continue;
                    int next = index(nx, ny, nz);
                    if (state[next] == QUEUED) break;
                    if (!walkable(world, bx + nx, by + ny, bz + nz, next)) continue;
                    // The lower column also needs space for the head during a step.
                    if (step > 0 && !clear(feet.getRelative(0, 2, 0))) continue;
                    if (step < 0 && !clear(world.getBlockAt(bx + nx, by + dy + 1, bz + nz))) continue;
                    enqueue(next);
                    break;
                }
            }
        }
        for (int i = 0; i < count; i++) {
            if (i < limits.attempts()) shuffleNext(candidates, i, count);
            int key = candidates[i];
            var feet = world.getBlockAt(bx + key % width - limits.radius(), by + key / layer - limits.vertical(),
                    bz + key % layer / width - limits.radius());
            if (fits(feet, fallbackType)) return center(feet);
        }
        return null;
    }

    private int index(int dx, int dy, int dz) {
        return (dy + limits.vertical()) * layer + (dz + limits.radius()) * width + dx + limits.radius();
    }

    private void enqueue(int key) {
        state[key] = QUEUED;
        queue[tail++] = key;
    }

    private boolean walkable(World world, int x, int y, int z, int index) {
        if (state[index] == 0) {
            Block feet = loaded(world, x, y, z);
            boolean valid = feet != null && clear(feet) && solid(feet.getRelative(0, -1, 0))
                    && clear(feet.getRelative(0, 1, 0));
            state[index] = valid ? WALKABLE : BLOCKED;
        }
        return state[index] == WALKABLE;
    }

    private static Block loaded(World world, int x, int y, int z) {
        if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()
                || !world.isChunkLoaded(x >> 4, z >> 4)) return null;
        return world.getBlockAt(x, y, z);
    }

    private static boolean clear(Block block) {
        if (block.getType().isAir()) return true;
        if (block.isLiquid()) return false;
        return block.getBlockData() instanceof Openable door ? door.isOpen() : block.isPassable();
    }

    private static boolean solid(Block block) {
        return block.getType().isSolid() && !block.isPassable();
    }

    private static Location center(Block block) {
        return block.getLocation().add(0.5, 0, 0.5);
    }

    Location placement(Player player, EntityType type, Location fallback, boolean firstWave) {
        World world = player.getWorld();
        Location anchor = player.getLocation();
        for (int[] ring : rings) {
            for (int i = 0; i < ring.length; i++) {
                shuffleNext(ring, i, ring.length);
                int x = anchor.getBlockX() + ring[i] / 13 - 6;
                int z = anchor.getBlockZ() + ring[i] % 13 - 6;
                for (int dy : FLOORS) {
                    int y = anchor.getBlockY() + dy;
                    if (Math.abs(y - anchor.getY()) > 1.5) continue;
                    Block feet = loaded(world, x, y, z);
                    if (feet != null && fits(feet, type)) return center(feet);
                }
            }
        }
        if (fallback == null || fallback.getWorld() != world) return null;
        Block old = loaded(world, fallback.getBlockX(), fallback.getBlockY(), fallback.getBlockZ());
        if (old == null) return null;
        if (firstWave) return search(old, type);
        return fits(old, type) ? center(old) : null;
    }

    private void shuffleNext(int[] pool, int i, int size) {
        int pick = random.nextInt(i, size);
        int tmp = pool[i];
        pool[i] = pool[pick];
        pool[pick] = tmp;
    }

    private static boolean fits(Block feet, EntityType type) {
        int radius = type == EntityType.SPIDER ? 1 : 0;
        int height = type == EntityType.WITHER_SKELETON ? 3 : 2;
        World world = feet.getWorld();
        if (feet.getY() + height > world.getMaxHeight()) return false;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                Block column = radius == 0 ? feet : loaded(world, feet.getX() + dx, feet.getY(), feet.getZ() + dz);
                if (column == null || !solid(column.getRelative(0, -1, 0))) return false;
                for (int h = 0; h < height; h++) {
                    Block space = h == 0 ? column : column.getRelative(0, h, 0);
                    if (space.isLiquid() || !space.isPassable()) return false;
                }
            }
        }
        return true;
    }
}
