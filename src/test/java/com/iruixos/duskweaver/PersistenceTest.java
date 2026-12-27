package com.iruixos.duskweaver;

import org.bukkit.configuration.InvalidConfigurationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class PersistenceTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final Logger log = Logger.getAnonymousLogger();
    private Path path(String name) { return folder.getRoot().toPath().resolve(name); }

    @Test public void rejectedProgressRetainsExactBytesAndPausesWrites() throws Exception {
        Path file = path("nightmare-progress.yml");
        byte[] input = ("players:\n  " + UUID.randomUUID() + ":\n    cooldown-until: 3000000000000\ninvalid: [\n").getBytes();
        Files.write(file, input);
        CooldownStore store = new CooldownStore(file, log);
        assertFalse(store.usable());
        assertThrows(java.io.IOException.class, () -> store.record(UUID.randomUUID(), Long.MAX_VALUE));
        store.close();
        assertArrayEquals(input, Files.readAllBytes(file));
        assertFalse(Files.exists(path("nightmare-progress.journal")));
    }

    @Test public void recoveredJournalWinsAndLegacyRecordsExpire() throws Exception {
        Path file = path("nightmare-progress.yml");
        UUID current = UUID.randomUUID(), expired = UUID.randomUUID(), legacy = UUID.randomUUID();
        long deadline = System.currentTimeMillis() + 120000;
        Files.writeString(file, "players:\n  " + current + ":\n    stage: 3\n    cooldown-until: 10\n  "
                + expired + ":\n    cooldown-until: 1\n  " + legacy + ":\n    stage: 2\n");
        Files.writeString(path("nightmare-progress.journal"), current + " " + deadline + "\n");
        CooldownStore store = new CooldownStore(file, log);
        assertTrue(store.usable());
        assertEquals(deadline, store.until(current));
        assertEquals(0, store.until(expired));
        store.close();
        String saved = Files.readString(file);
        assertFalse(saved.contains("stage") || saved.contains(expired.toString()) || saved.contains(legacy.toString()));
        assertFalse(Files.exists(path("nightmare-progress.journal")));
        CooldownStore reopened = new CooldownStore(file, log);
        assertEquals(deadline, reopened.until(current));
        reopened.close();
    }

    @Test public void rapidUpdatesAreOrderedAndFlushedOnClose() throws Exception {
        Path file = path("nightmare-progress.yml");
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        CooldownStore store = new CooldownStore(file, log);
        long base = System.currentTimeMillis() + 120000;
        for (int i = 0; i < 12; i++) {
            store.record(a, base + i);
            store.record(b, base + i * 2L);
        }
        store.close();
        CooldownStore reopened = new CooldownStore(file, log);
        assertEquals(base + 11, reopened.until(a));
        assertEquals(base + 22, reopened.until(b));
        reopened.close();
    }

    @Test public void brokenJournalCannotOverwriteValidSnapshot() throws Exception {
        Path file = path("nightmare-progress.yml");
        String snapshot = "players: {}\n";
        Files.writeString(file, snapshot);
        Files.writeString(path("nightmare-progress.journal"), "broken row");
        CooldownStore store = new CooldownStore(file, log);
        assertFalse(store.usable());
        store.close();
        assertEquals(snapshot, Files.readString(file));
        assertEquals("broken row", Files.readString(path("nightmare-progress.journal")));
    }

    @Test public void savedGameruleBaselinesSurviveLostRuntimeState() throws Exception {
        Path file = path("world-rule-recovery.yml");
        UUID world = UUID.randomUUID();
        var initial = new RuleJournal(file);
        assertEquals(new RuleJournal.Baseline(true, 60), initial.remember(world, true, 60));
        var restarted = new RuleJournal(file);
        assertEquals(new RuleJournal.Baseline(true, 60), restarted.remember(world, false, 101));
        assertEquals(new RuleJournal.Baseline(true, 75), restarted.remember(world, false, 75));
        var resumed = new RuleJournal(file);
        assertEquals(new RuleJournal.Baseline(true, 75), resumed.remember(world, false, 101));
    }

    @Test public void rejectsTornOrNoncanonicalDeadlinesWithoutReplacingEitherFile() throws Exception {
        UUID id = UUID.randomUUID();
        Path snapshot = path("nightmare-progress.yml"), journal = path("nightmare-progress.journal");
        String original = "players:\n  " + id + ":\n    cooldown-until: 3000000000000\n";
        Files.writeString(snapshot, original);
        for (String suffix : new String[]{id + " 30", id + " -1\n", "1-1-1-1-1 3000000000000\n",
                id + " +3000000000000\n", id + " 9223372036854775808\n"}) {
            String data = id + " 4000000000000\n" + suffix;
            Files.writeString(journal, data);
            try (var store = new CooldownStore(snapshot, log)) {
                assertFalse(suffix, store.usable());
            }
            assertEquals(data, Files.readString(journal));
            assertEquals(original, Files.readString(snapshot));
        }
    }

    @Test public void ambiguousSnapshotRowsCannotSilentlyLoseACooldown() throws Exception {
        Path snapshot = path("nightmare-progress.yml");
        for (String row : new String[]{"{}", "{cooldown: 3000000000000}", "{cooldown-until: -1}",
                "{stage: invalid}", "{cooldown-until: 3000000000000.5}"}) {
            String original = "players:\n  " + UUID.randomUUID() + ": " + row + "\n";
            Files.writeString(snapshot, original);
            try (var store = new CooldownStore(snapshot, log)) {
                assertFalse(row, store.usable());
            }
            assertEquals(original, Files.readString(snapshot));
        }
    }

    @Test public void zeroCooldownExpiresAndClosedWriterRejectsFurtherStarts() throws Exception {
        Path snapshot = path("nightmare-progress.yml");
        var store = new CooldownStore(snapshot, log);
        UUID player = UUID.randomUUID();
        store.record(player, System.currentTimeMillis());
        assertEquals(0, store.until(player));
        store.close();
        store.close();
        assertFalse(store.usable());
        assertThrows(java.io.IOException.class, () -> store.record(player, Long.MAX_VALUE));
        assertFalse(Files.readString(snapshot).contains(player.toString()));
        assertFalse(Files.exists(path("nightmare-progress.journal")));
    }

    @Test public void recoveryMarkerRequiresAnExactIntegerAndAFullWorldId() throws Exception {
        Path file = path("world-rule-recovery.yml");
        for (String id : new String[]{"0-1-0-1-0", UUID.randomUUID().toString()}) {
            String data = id + ":\n  daylight: true\n  sleeping: 21\n  applied-daylight: false\n  applied-sleeping: "
                    + (id.length() == 36 ? "101.5" : "101") + "\n";
            Files.writeString(file, data);
            assertThrows(InvalidConfigurationException.class, () -> new RuleJournal(file));
            assertEquals(data, Files.readString(file));
        }
    }
}
