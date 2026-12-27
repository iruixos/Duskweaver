package com.iruixos.duskweaver;

import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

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
                    || !doc.isInt(key + ".applied-sleeping") || doc.getInt(key + ".applied-sleeping") != 101)
                throw new InvalidConfigurationException("Invalid world rule recovery row " + key);
            try {
                var record = new Baseline(doc.getBoolean(key + ".daylight"), doc.getInt(key + ".sleeping"));
                if (entries.put(AtomicYaml.parseId(key), record) != null)
                    throw new InvalidConfigurationException("Duplicate world " + key);
            } catch (IllegalArgumentException | IOException ex) {
                throw new InvalidConfigurationException(ex);
            }
        }
    }

    Baseline acquire(World world, boolean recover) throws IOException {
        UUID id = world.getUID();
        boolean daylight = Objects.requireNonNull(world.getGameRuleValue(GameRules.ADVANCE_TIME));
        int sleeping = Objects.requireNonNull(world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE));
        // A live opt-in after a successful release must respect even false/101 chosen by an admin.
        Baseline baseline = recover ? remember(id, daylight, sleeping) : save(id, new Baseline(daylight, sleeping));
        // A game rule change listener can replace the value and still allow the event.
        if ((daylight && !world.setGameRule(GameRules.ADVANCE_TIME, false))
                || (sleeping != 101 && !world.setGameRule(GameRules.PLAYERS_SLEEPING_PERCENTAGE, 101))
                || !Boolean.FALSE.equals(world.getGameRuleValue(GameRules.ADVANCE_TIME))
                || !Objects.equals(world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE), 101)) {
            throw new IOException("Server declined the requested gamerule");
        }
        return baseline;
    }

    Baseline remember(UUID id, boolean daylight, int sleeping) throws IOException {
        Baseline previous = entries.get(id);
        Baseline baseline = new Baseline(previous != null && !daylight ? previous.daylight : daylight,
                previous != null && sleeping == 101 ? previous.sleeping : sleeping);
        return save(id, baseline);
    }

    private Baseline save(UUID id, Baseline baseline) throws IOException {
        if (!baseline.equals(entries.get(id))) {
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
        boolean day = Objects.requireNonNull(world.getGameRuleValue(GameRules.ADVANCE_TIME));
        int sleep = Objects.requireNonNull(world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE));
        boolean needsDay = !day && original.daylight;
        boolean needsSleep = sleep == 101 && original.sleeping != 101;
        boolean restoredDay = !needsDay || world.setGameRule(GameRules.ADVANCE_TIME, original.daylight);
        boolean restoredSleep = !needsSleep || world.setGameRule(GameRules.PLAYERS_SLEEPING_PERCENTAGE, original.sleeping);
        if (!restoredDay || !restoredSleep
                || needsDay && !Objects.equals(world.getGameRuleValue(GameRules.ADVANCE_TIME), original.daylight)
                || needsSleep && !Objects.equals(world.getGameRuleValue(GameRules.PLAYERS_SLEEPING_PERCENTAGE), original.sleeping))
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
