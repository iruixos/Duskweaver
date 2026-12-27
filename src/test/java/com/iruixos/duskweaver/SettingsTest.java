package com.iruixos.duskweaver;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.Assert.*;

public final class SettingsTest {
    private YamlConfiguration defaults() throws Exception {
        var config = new YamlConfiguration();
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/config.yml"))) {
            config.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        }
        return config;
    }

    @Test public void emptyTableAndRemovedRewardsRemainAbsent() throws Exception {
        var cfg = new YamlConfiguration();
        String tables = "nightmares.rewards.tiers.";
        cfg.createSection(tables + 1);
        cfg.set(tables + "2.APPLE.weight", 11);
        DuskweaverSettings.fillMissing(cfg, defaults());
        assertTrue(cfg.getConfigurationSection(tables + 1).getKeys(false).isEmpty());
        assertEquals(1, cfg.getConfigurationSection(tables + 2).getKeys(false).size());
        assertEquals(11, cfg.getInt(tables + "2.APPLE.weight"));
        assertTrue(cfg.contains(tables + "3.DIAMOND.weight"));
        assertEquals(18000, DuskweaverSettings.phaseTicks(cfg, "day-length-minutes"));
        assertEquals(6000, DuskweaverSettings.phaseTicks(cfg, "night-length-minutes"));
    }

    @Test public void scalarCannotReplaceSectionAndWorldNamesMustBeStrings() throws Exception {
        var defaults = defaults();
        for (String path : List.of("sleep", "nightmares.tiers.1", "nightmares.rewards.tiers.2", "worlds")) {
            var cfg = new YamlConfiguration();
            cfg.set(path, 3);
            var ex = assertThrows(IllegalArgumentException.class, () -> DuskweaverSettings.fillMissing(cfg, defaults));
            assertTrue(ex.getMessage().contains(path));
        }
        var cfg = new YamlConfiguration();
        cfg.set("worlds", List.of("world", 3));
        assertThrows(IllegalArgumentException.class, () -> DuskweaverSettings.fillMissing(cfg, defaults));
        cfg.set("worlds", List.of(" "));
        assertThrows(IllegalArgumentException.class, () -> DuskweaverSettings.read(cfg, defaults));
    }

    @Test public void rejectsOverflowFractionAndOutOfRangeNumbersBeforeCoercion() {
        var cfg = new YamlConfiguration();
        for (Number n : List.of(1.5, 1.0, 4294967297L, -1, 86401)) {
            cfg.set("seconds", n);
            assertThrows(IllegalArgumentException.class, () ->
                    DuskweaverSettings.integer(cfg, "seconds", 10, 0, 86400));
        }
        for (double minutes : new double[]{Double.NaN, Double.POSITIVE_INFINITY, 0, -1, 0.0001, Double.MAX_VALUE}) {
            cfg.set("time", minutes);
            assertThrows(IllegalArgumentException.class, () -> DuskweaverSettings.phaseTicks(cfg, "time"));
        }
    }

    @Test public void concurrentVotingModesRejectedBeforeApplyingSettings() throws Exception {
        var cfg = defaults();
        cfg.set("sleep.majority-vote", true);
        assertThrows(IllegalArgumentException.class, () -> DuskweaverSettings.read(cfg, defaults()));
    }
}
