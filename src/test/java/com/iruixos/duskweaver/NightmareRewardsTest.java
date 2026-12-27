package com.iruixos.duskweaver;

import org.bukkit.Material;
import org.junit.Test;

import java.util.List;
import java.util.Random;

import static com.iruixos.duskweaver.NightmareSettings.Reward;
import static org.junit.Assert.*;

public final class NightmareRewardsTest {
    @Test public void distinctRollsUseLongWeightTotalsAndIncludeBothRangeEnds() {
        var pool = List.of(new Reward(Material.IRON_INGOT, Integer.MAX_VALUE, 1, 6),
                new Reward(Material.GOLD_INGOT, Integer.MAX_VALUE, 1, 6));
        var rng = new Random(27);
        boolean low = false, high = false, firstGold = false, firstIron = false;
        for (int i = 0; i < 100; i++) {
            var result = NightmareRewards.draw(pool, Integer.MAX_VALUE, 2, rng);
            assertEquals(2, result.size());
            assertNotEquals(result.getFirst().material(), result.getLast().material());
            firstGold |= result.getFirst().material() == Material.GOLD_INGOT;
            firstIron |= result.getFirst().material() == Material.IRON_INGOT;
            for (var grant : result) {
                assertTrue(grant.amount() > 0 && grant.amount() <= 12 && grant.amount() % 2 == 0);
                low |= grant.amount() == 2;
                high |= grant.amount() == 12;
            }
        }
        assertTrue(low && high && firstGold && firstIron);
    }

    @Test public void disabledMultipliersEmptyPoolsAndZeroRollsDoNotProduceLoot() {
        var pool = List.of(new Reward(Material.APPLE, 1, 1, 1));
        assertTrue(NightmareRewards.draw(pool, 1, 0, new Random()).isEmpty());
        assertTrue(NightmareRewards.draw(pool, 0, 2, new Random()).isEmpty());
        assertTrue(NightmareRewards.draw(List.of(), 3, 2, new Random()).isEmpty());
    }
}
