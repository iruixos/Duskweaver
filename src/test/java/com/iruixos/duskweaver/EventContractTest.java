package com.iruixos.duskweaver;

import org.bukkit.Chunk;
import org.bukkit.World;
import io.papermc.paper.world.WorldClock;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.*;

public final class EventContractTest {
    @Test public void readsDefaultClockWithoutWritingTimeAndRejectsFixedOrClocklessWorlds() {
        World world = mock(World.class);
        when(world.isFixedTime()).thenReturn(true, false);
        assertThrows(IllegalArgumentException.class, () -> DuskweaverPlugin.initialClockTime(world));
        verify(world, never()).getDefaultClock();

        assertThrows(IllegalArgumentException.class, () -> DuskweaverPlugin.initialClockTime(world));
        WorldClock clock = mock(WorldClock.class);
        when(world.getDefaultClock()).thenReturn(clock);
        when(world.getFullTime(clock)).thenReturn(36000L);
        assertEquals(36000L, DuskweaverPlugin.initialClockTime(world));
        verify(world, never()).setFullTime(anyLong());
        verify(world, never()).setFullTime(any(), anyLong());
    }

    @Test public void cancelledTeleportsCannotReadOrRemoveEncounterState() {
        NightmareManager encounters = mock(NightmareManager.class, CALLS_REAL_METHODS);
        PlayerTeleportEvent cancelled = mock(PlayerTeleportEvent.class);
        when(cancelled.isCancelled()).thenReturn(true);
        encounters.onTeleport(cancelled);
        verify(cancelled, never()).getPlayer();
    }

    @Test public void cancelledDeathsCannotConsumeOrAdvanceWaves() {
        NightmareManager encounters = mock(NightmareManager.class, CALLS_REAL_METHODS);
        PlayerDeathEvent player = mock(PlayerDeathEvent.class);
        EntityDeathEvent mob = mock(EntityDeathEvent.class);
        when(player.isCancelled()).thenReturn(true);
        when(mob.isCancelled()).thenReturn(true);
        encounters.onPlayerDeath(player);
        encounters.onDeath(mob);
        verify(player, never()).getEntity();
        verify(mob, never()).getEntity();
    }

    @Test public void cleanupReadsProvidedEntityBatchWithoutForcingChunkEntities() {
        Chunk chunk = mock(Chunk.class);
        EntitiesLoadEvent loaded = new EntitiesLoadEvent(chunk, List.of());
        NightmareManager encounters = mock(NightmareManager.class, CALLS_REAL_METHODS);
        encounters.onEntitiesLoad(loaded);
        verify(chunk, never()).getEntities();
    }
}
