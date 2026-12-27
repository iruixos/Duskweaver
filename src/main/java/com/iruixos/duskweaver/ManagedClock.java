package com.iruixos.duskweaver;

import org.bukkit.World;

/** Per-world timing and vote state. Only accessed on the server thread. */
final class ManagedClock {
    static final int DUSK = 12000;
    static final int CYCLE = 24000;

    final World world;
    final int originalSleepingPercentage;
    long countdownStart = -1;
    boolean stormVote;
    long lastNightmareWarning;
    private long expectedTime;
    private long remainder;

    ManagedClock(World world, int percentage, long initialTime) {
        this.world = world;
        originalSleepingPercentage = percentage;
        expectedTime = initialTime;
    }

    void reset() {
        countdownStart = -1;
        remainder = 0;
    }

    void advance(long dayTicks, long nightTicks, NightmareManager nightmares) {
        long now = world.getFullTime();
        if (now != expectedTime) {
            remainder = 0; // An administrator, another plugin or a veto changed the clock.
            expectedTime = now;
        }
        int time = Math.floorMod(now, CYCLE);
        long ticks = time < DUSK ? dayTicks : nightTicks;
        remainder += DUSK;
        if (remainder < ticks) return;
        long step = remainder / ticks;
        remainder %= ticks;
        int end = time < DUSK ? DUSK : CYCLE;
        if (time + step >= end) {
            // Never run into a differently paced phase or accumulate catch-up time during a fight.
            remainder = 0;
            if (end == CYCLE && nightmares != null && nightmares.hasActiveNightmare(world)) end--;
            step = end - time;
        }
        if (step == 0 || now > Long.MAX_VALUE - step) return;
        expectedTime = now + step;
        world.setFullTime(expectedTime);
    }

    boolean skipToDawn() {
        long now = world.getFullTime();
        int time = Math.floorMod(now, CYCLE);
        int distance = CYCLE - time;
        if (time < DUSK || now > Long.MAX_VALUE - distance) return false;
        expectedTime = now + distance;
        remainder = 0;
        world.setFullTime(expectedTime);
        return world.getFullTime() == expectedTime;
    }

    boolean clearWeather(int clearTicks) {
        boolean rain = world.hasStorm(), thunder = world.isThundering();
        if (!rain && !thunder) return true;
        // Paper resets weather timers even when a change event is cancelled.
        int oldClear = world.getClearWeatherDuration();
        if (rain) {
            int duration = world.getWeatherDuration();
            world.setStorm(false);
            if (world.hasStorm()) {
                world.setWeatherDuration(duration);
                world.setClearWeatherDuration(oldClear);
                return false;
            }
        }
        if (thunder) {
            int duration = world.getThunderDuration();
            world.setThundering(false);
            if (world.isThundering()) {
                world.setThunderDuration(duration);
                world.setClearWeatherDuration(oldClear);
                return false;
            }
        }
        if (world.hasStorm() || world.isThundering()) return false;
        world.setClearWeatherDuration(clearTicks);
        return true;
    }
}
