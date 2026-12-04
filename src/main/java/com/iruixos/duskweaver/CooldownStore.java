package com.iruixos.duskweaver;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

final class CooldownStore {
    private final Path path;
    private final Path journal;
    private final Logger log;
    private final Map<UUID, Long> deadlines = new HashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "Duskweaver-cooldowns"));
    private boolean usable, dirty, scheduled;
    private long revision;

    CooldownStore(Path path, Logger log) {
        this.path = path;
        this.log = log;
        journal = path.resolveSibling("nightmare-progress.journal");
        try {
            if (!Files.notExists(path)) {
                var yaml = new YamlConfiguration();
                yaml.load(path.toFile());
                var players = yaml.getConfigurationSection("players");
                if (!yaml.getKeys(false).isEmpty() && players == null)
                    throw new IOException("Missing players section");
                if (players != null) for (String key : players.getKeys(false)) {
                    if (!players.isConfigurationSection(key)) throw new IOException("Invalid player row " + key);
                    Object value = players.get(key + ".cooldown-until");
                    if (value != null && !(value instanceof Long || value instanceof Integer))
                        throw new IOException("Invalid cooldown timestamp for " + key);
                    UUID id = UUID.fromString(key);
                    if (value != null) deadlines.put(id, ((Number) value).longValue());
                    dirty |= players.contains(key + ".stage") || value == null;
                }
            }
            if (!Files.notExists(journal)) {
                for (String line : Files.readAllLines(journal, StandardCharsets.US_ASCII)) {
                    String[] row = line.split(" ", -1);
                    if (row.length != 2) throw new IOException("Invalid cooldown journal row");
                    deadlines.put(UUID.fromString(row[0]), Long.parseLong(row[1]));
                }
                dirty = true;
            }
            dirty |= deadlines.values().removeIf(until -> until <= System.currentTimeMillis());
            usable = true;
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            log.severe("Nightmares paused. Preserve and repair " + path.getFileName() + " and its journal, then restart: " + ex.getMessage());
        }
    }

    synchronized boolean usable() { return usable; }
    synchronized long until(UUID id) { return deadlines.getOrDefault(id, 0L); }
    synchronized void record(UUID id, long until) throws IOException {
        if (!usable) throw new IOException("Cooldown persistence unavailable");
        try (FileChannel channel = FileChannel.open(journal, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer bytes = StandardCharsets.US_ASCII.encode(id + " " + until + "\n");
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        } catch (IOException ex) {
            usable = false; // A partial append must be preserved for recovery.
            throw ex;
        }
        deadlines.put(id, until);
        deadlines.values().removeIf(deadline -> deadline <= System.currentTimeMillis());
        dirty = true;
        revision++;
        if (!scheduled) {
            scheduled = true;
            writer.execute(this::writeUpdates);
        }
    }

    private void writeUpdates() {
        for (;;) {
            Map<UUID, Long> snapshot;
            long version;
            synchronized (this) {
                if (!dirty || !usable) { scheduled = false; return; }
                snapshot = Map.copyOf(deadlines);
                version = revision;
            }
            try {
                var yaml = new YamlConfiguration();
                snapshot.forEach((id, until) -> yaml.set("players." + id + ".cooldown-until", until));
                AtomicYaml.save(path, yaml);
                synchronized (this) {
                    if (revision == version) {
                        dirty = false;
                        if (usable) Files.deleteIfExists(journal);
                        scheduled = false;
                        return;
                    }
                }
            } catch (IOException | RuntimeException ex) {
                log.severe("Could not compact cooldowns; recovery journal retained: " + ex.getMessage());
                synchronized (this) { scheduled = false; }
                return;
            }
        }
    }

    void close() {
        synchronized (this) {
            if (usable) dirty |= deadlines.values().removeIf(until -> until <= System.currentTimeMillis());
            if (usable && dirty) {
                dirty = true;
                writer.execute(this::writeUpdates);
            }
            writer.shutdown();
        }
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS)) log.warning("Cooldown writer is still draining");
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
    }
}
