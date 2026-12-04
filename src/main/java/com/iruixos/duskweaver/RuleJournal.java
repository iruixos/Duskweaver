package com.iruixos.duskweaver;

import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class RuleJournal {
    record Baseline(boolean daylight, int sleeping) {}
    private final Path path;
    private final Map<UUID, Baseline> entries = new HashMap<>();

    RuleJournal(Path path) throws IOException, InvalidConfigurationException {
        this.path = path;
        if (Files.notExists(path)) return;
        var doc = new YamlConfiguration();
        doc.load(path.toFile());
        for (String key : doc.getKeys(false)) {
            if (!doc.isBoolean(key + ".daylight") || !doc.isInt(key + ".sleeping")
                    || !doc.isBoolean(key + ".applied-daylight") || doc.getBoolean(key + ".applied-daylight")
                    || doc.getInt(key + ".applied-sleeping", -1) != 101)
                throw new InvalidConfigurationException("Invalid world rule recovery row " + key);
            try { entries.put(UUID.fromString(key), new Baseline(doc.getBoolean(key + ".daylight"), doc.getInt(key + ".sleeping"))); }
            catch (IllegalArgumentException ex) { throw new InvalidConfigurationException(ex); }
        }
    }

    Baseline acquire(World world) throws IOException {
        UUID id = world.getUID();
        boolean daylight = Objects.requireNonNull(world.getGameRuleValue(GameRules.ADVANCE_TIME));
        int sleeping = Objects.requireNonNull(world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE));
        Baseline baseline = remember(id, daylight, sleeping);
        if (!world.setGameRule(GameRules.ADVANCE_TIME, false)
                || !world.setGameRule(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 101)) {
            restore(world, false);
            throw new IOException("Server declined the requested gamerule");
        }
        return baseline;
    }

    Baseline remember(UUID id, boolean daylight, int sleeping) throws IOException {
        Baseline previous = entries.get(id);
        Baseline baseline = new Baseline(previous != null && !daylight ? previous.daylight : daylight,
                previous != null && sleeping == 101 ? previous.sleeping : sleeping);
        if (!baseline.equals(previous)) {
            Map<UUID, Baseline> next = new HashMap<>(entries);
            next.put(id, baseline);
            write(next);
        }
        return baseline;
    }

    void restore(World world, boolean freshlyLoaded) throws IOException {
        UUID id = world.getUID();
        Baseline original = entries.get(id);
        if (original == null) return;
        boolean day = Boolean.TRUE.equals(world.getGameRuleValue(GameRules.ADVANCE_TIME));
        Integer sleep = world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE);
        boolean needsDay = !day && original.daylight;
        boolean needsSleep = Objects.equals(sleep, 101) && original.sleeping != 101;
        boolean restoredDay = !needsDay || world.setGameRule(GameRules.ADVANCE_TIME, original.daylight);
        boolean restoredSleep = !needsSleep || world.setGameRule(GameRules.PLAYERS_SLEEPING_PERCENTAGE, original.sleeping);
        if (!restoredDay || !restoredSleep)
            throw new IOException("World declined original gamerules");
        // Defer deletion until a subsequent load sees the restored values from disk.
        // This also preserves an administrator's independent changes to either rule.
        if (freshlyLoaded && !needsDay && !needsSleep) {
            Map<UUID, Baseline> next = new HashMap<>(entries);
            next.remove(id);
            write(next);
        }
    }

    private void write(Map<UUID, Baseline> next) throws IOException {
        var doc = new YamlConfiguration();
        next.forEach((id, rules) -> {
            doc.set(id + ".daylight", rules.daylight);
            doc.set(id + ".sleeping", rules.sleeping);
            doc.set(id + ".applied-daylight", false);
            doc.set(id + ".applied-sleeping", 101);
        });
        AtomicYaml.save(path, doc);
        entries.clear();
        entries.putAll(next);
    }
}
