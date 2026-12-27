package com.iruixos.duskweaver;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** One forced append per encounter. YAML compaction never touches a live Bukkit object. */
final class CooldownStore implements AutoCloseable {
    private final Path path;
    private final Path journal;
    private final Logger log;
    private final Map<UUID, Long> deadlines = new HashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            r -> new Thread(r, "Duskweaver-cooldowns"));
    private boolean usable, dirty, scheduled, closed;
    private long revision;

    CooldownStore(Path path, Logger log) {
        this.path = path;
        this.log = log;
        journal = path.resolveSibling("nightmare-progress.journal");
        try {
            if (!Files.notExists(path)) loadSnapshot();
            if (!Files.notExists(journal)) replayJournal();
            prune();
            usable = true;
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            log.severe("Nightmares paused. Preserve and repair " + path.getFileName()
                    + " and its journal, then restart: " + ex.getMessage());
        }
    }

    private void loadSnapshot() throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.load(path.toFile());
        if (yaml.getKeys(false).isEmpty()) return;
        var players = yaml.getConfigurationSection("players");
        if (players == null) throw new IOException("Missing players section");
        for (String key : players.getKeys(false)) {
            UUID id = AtomicYaml.parseId(key);
            var row = players.getConfigurationSection(key);
            if (row == null) throw new IOException("Invalid player row " + key);
            Object value = row.get("cooldown-until");
            if (row.contains("stage")) {
                if (!row.isInt("stage") || row.getInt("stage") < 0 || row.getInt("stage") > 3)
                    throw new IOException("Invalid legacy stage for " + key);
                dirty = true;
                if (value == null) continue; // Legacy stage-only row.
            }
            if (!(value instanceof Long || value instanceof Integer) || ((Number) value).longValue() < 0)
                throw new IOException("Invalid cooldown timestamp for " + key);
            if (deadlines.put(id, ((Number) value).longValue()) != null)
                throw new IOException("Duplicate player " + key);
        }
    }

    private void replayJournal() throws IOException {
        // The newline is the commit marker. A torn timestamp can otherwise look like an expired deadline.
        String contents = Files.readString(journal, StandardCharsets.US_ASCII);
        if (!contents.isEmpty() && !contents.endsWith("\n")) throw new IOException("Incomplete cooldown journal row");
        var rows = contents.lines().iterator();
        while (rows.hasNext()) {
            String line = rows.next();
            int split = line.indexOf(' ');
            if (split != 36 || line.length() <= split + 1 || !Character.isDigit(line.charAt(split + 1)))
                throw new IOException("Invalid cooldown journal row");
            UUID id = AtomicYaml.parseId(line.substring(0, split));
            deadlines.put(id, Long.parseLong(line, split + 1, line.length(), 10));
        }
        dirty = true;
    }

    private void prune() {
        long now = System.currentTimeMillis();
        dirty |= deadlines.values().removeIf(deadline -> deadline <= now);
    }

    synchronized boolean usable() { return usable && !closed; }

    synchronized long until(UUID id) {
        long deadline = deadlines.getOrDefault(id, 0L);
        return deadline > System.currentTimeMillis() ? deadline : 0L;
    }

    synchronized void record(UUID id, long until) throws IOException {
        if (!usable()) throw new IOException("Cooldown persistence unavailable");
        Objects.requireNonNull(id);
        if (until < 0) throw new IllegalArgumentException("Negative cooldown deadline");
        try (FileChannel channel = FileChannel.open(journal, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ByteBuffer bytes = StandardCharsets.US_ASCII.encode(id + " " + until + "\n");
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        } catch (IOException ex) {
            usable = false; // Preserve a partial append for recovery.
            throw ex;
        }
        deadlines.put(id, until);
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
                if (!dirty || !usable) {
                    scheduled = false;
                    return;
                }
                prune();
                snapshot = new HashMap<>(deadlines);
                version = revision;
            }
            try {
                var yaml = new YamlConfiguration();
                snapshot.forEach((id, until) -> yaml.set("players." + id + ".cooldown-until", until));
                AtomicYaml.save(path, yaml);
                synchronized (this) {
                    if (revision == version) {
                        if (usable) Files.deleteIfExists(journal);
                        dirty = false;
                        scheduled = false;
                        return;
                    }
                }
            } catch (IOException | RuntimeException ex) {
                log.severe("Could not compact cooldowns. Recovery journal retained: " + ex.getMessage());
                synchronized (this) { scheduled = false; }
                return;
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            if (usable) prune();
            if (usable && dirty) writer.execute(this::writeUpdates);
            writer.shutdown();
        }
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS)) log.warning("Cooldown writer is still draining");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
