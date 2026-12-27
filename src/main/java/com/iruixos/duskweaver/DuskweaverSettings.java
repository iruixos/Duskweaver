package com.iruixos.duskweaver;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.Set;

/** Build one complete, immutable candidate before changing any running world or encounter. */
record DuskweaverSettings(Set<String> worlds, long dayTicks, long nightTicks, Sleep sleep,
                          NightmareSettings nightmares) {
    private static final Set<String> LOOT_TABLES = Set.of("nightmares.rewards.tiers.1",
            "nightmares.rewards.tiers.2", "nightmares.rewards.tiers.3");

    enum Voting {
        SINGLE, MAJORITY, WORLD;

        int required(int eligible, int percentage) {
            return switch (this) {
                case SINGLE -> 1;
                case MAJORITY -> eligible / 2 + 1;
                case WORLD -> Math.max(1, (int) Math.ceil(eligible * (double) percentage / 100));
            };
        }
    }

    record Sleep(boolean enabled, Voting voting, boolean broadcast, int countdownSeconds,
                 long idleMillis, boolean suiteAfk, boolean clearWeather, int clearTicks) {}

    static DuskweaverSettings read(ConfigurationSection cfg, ConfigurationSection defaults) {
        fillMissing(cfg, defaults);
        var worlds = cfg.getStringList("worlds");
        if (worlds.stream().anyMatch(String::isBlank)) throw new IllegalArgumentException("Blank world name");
        return new DuskweaverSettings(Set.copyOf(worlds), phaseTicks(cfg, "day-length-minutes"),
                phaseTicks(cfg, "night-length-minutes"), readSleep(cfg), NightmareSettings.read(cfg));
    }

    static void fillMissing(ConfigurationSection cfg, ConfigurationSection defaults) {
        for (String key : defaults.getKeys(false)) {
            String path = cfg.getCurrentPath() == null || cfg.getCurrentPath().isEmpty()
                    ? key : cfg.getCurrentPath() + "." + key;
            Object expected = defaults.get(key);
            Object actual = cfg.get(key);
            if (expected instanceof ConfigurationSection section) {
                if (actual != null && !(actual instanceof ConfigurationSection))
                    throw new IllegalArgumentException(path + " must be a section");
                // A configured reward table replaces that tier's defaults, including an empty table.
                if (actual != null && LOOT_TABLES.contains(path)) continue;
                fillMissing(actual == null ? cfg.createSection(key) : (ConfigurationSection) actual, section);
            } else if (actual == null) {
                cfg.set(key, expected);
            } else if (expected instanceof Boolean && !(actual instanceof Boolean)
                    || expected instanceof Number && !(actual instanceof Number)
                    || expected instanceof String && !(actual instanceof String)
                    || expected instanceof List<?> && (!(actual instanceof List<?> items)
                        || items.stream().anyMatch(v -> !(v instanceof String)))) {
                throw new IllegalArgumentException("Invalid value type at " + path);
            }
        }
    }

    private static Sleep readSleep(ConfigurationSection cfg) {
        boolean enabled = cfg.getBoolean("sleep.enabled");
        boolean single = cfg.getBoolean("sleep.one-player-sleep");
        boolean majority = cfg.getBoolean("sleep.majority-vote");
        if (enabled && single && majority)
            throw new IllegalArgumentException("Choose one-player-sleep or majority-vote, or turn both off");
        var voting = single ? Voting.SINGLE : majority ? Voting.MAJORITY : Voting.WORLD;
        int countdown = integer(cfg, "sleep.countdown-seconds", 10, 0, 86400);
        double idle = decimal(cfg, "sleep.inactivity-timeout-minutes", 0, 100000);
        double clear = decimal(cfg, "sleep.clear-weather-duration-minutes", 0, Integer.MAX_VALUE / 1200.0);
        return new Sleep(enabled, voting, cfg.getBoolean("sleep.broadcast-messages"), countdown,
                (long) (idle * 60000), cfg.getBoolean("sleep.use-vanillaplussuite-afk"),
                cfg.getBoolean("sleep.clear-weather-on-skip"), (int) Math.round(clear * 1200));
    }

    static long phaseTicks(ConfigurationSection cfg, String path) {
        // The clock advances in server ticks. Use an integer remainder to avoid accumulating rounding error.
        double minutes = decimal(cfg, path, 1.0 / 1200, (Long.MAX_VALUE - 24000L) / 1200.0);
        return Math.round(minutes * 1200);
    }

    static double decimal(ConfigurationSection cfg, String path, double min, double max) {
        double value = cfg.getDouble(path, Double.NaN);
        if (!Double.isFinite(value) || value < min || value > max)
            throw new IllegalArgumentException(path + " must be from " + min + " to " + max);
        return value;
    }

    static int integer(ConfigurationSection cfg, String path, int fallback, int min, int max) {
        if (cfg.contains(path) && !cfg.isInt(path)) throw new IllegalArgumentException(path + " must be an integer");
        int value = cfg.getInt(path, fallback);
        if (value < min || value > max) throw new IllegalArgumentException(path + " must be from " + min + " to " + max);
        return value;
    }
}
