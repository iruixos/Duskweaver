package com.iruixos.duskweaver;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static com.iruixos.duskweaver.DuskweaverSettings.Voting.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public final class SleepVotesTest {
    @Test public void countsStrictMajorityAndRoundsWorldPercentageUp() {
        assertEquals(1, SINGLE.required(99, 100));
        assertEquals(3, MAJORITY.required(4, 1));
        assertEquals(3, MAJORITY.required(5, 1));
        assertEquals(1, WORLD.required(0, 0));
        assertEquals(2, WORLD.required(3, 50));
        assertEquals(4, WORLD.required(4, 90));
        assertEquals(5, WORLD.required(4, 101));
    }

    @Test public void spectatorsAndIdleVotersExcludedButSleepingVotersAlwaysCount() {
        var votes = new SleepVotes(mock(Plugin.class));
        var player = player(GameMode.SURVIVAL, true);
        var idle = player(GameMode.SURVIVAL, false);
        var spectator = player(GameMode.SPECTATOR, true);
        for (var p : List.of(player, idle, spectator)) {
            var join = mock(PlayerJoinEvent.class);
            when(join.getPlayer()).thenReturn(p);
            votes.onJoin(join);
        }
        var players = List.of(player, idle, spectator);
        var cfg = new DuskweaverSettings.Sleep(true, MAJORITY, true, 1, 60000L, false, true, 12);
        long now = System.currentTimeMillis();
        var before = votes.count(players, 80, cfg, now, false);
        assertEquals(new SleepVotes.Vote(2, 1, 2), before);
        assertFalse(before.passed());
        var after = votes.count(players, 80, cfg, now + 61000L, false);
        assertEquals(new SleepVotes.Vote(1, 1, 1), after);
        assertTrue(after.passed());
    }

    @Test public void schedulerSkipsProviderWhenNobodySleepsOrOneIsEnough() {
        var votes = new SleepVotes(mock(Plugin.class));
        var awake = player(GameMode.SURVIVAL, false);
        var single = new DuskweaverSettings.Sleep(true, SINGLE, true, 1, 0, true, true, 12);
        assertFalse(votes.count(List.of(awake), 100, single, 10, false).passed());
        assertTrue(votes.count(List.of(awake, player(GameMode.SURVIVAL, true)), 100, single, 10, false).passed());
        verify(awake, never()).getUniqueId();
    }

    private Player player(GameMode mode, boolean sleeping) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getGameMode()).thenReturn(mode);
        when(player.isSleeping()).thenReturn(sleeping);
        return player;
    }
}
