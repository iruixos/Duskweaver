package com.iruixos.duskweaver;

import org.bukkit.World;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public final class ManagedClockTest {
    private final World world = mock(World.class);
    private final AtomicLong current = new AtomicLong();
    private final ManagedClock clock = new ManagedClock(world, 100, 0);

    public ManagedClockTest() {
        when(world.getFullTime()).thenAnswer(i -> current.get());
        doAnswer(i -> { current.set(i.getArgument(0)); return null; }).when(world).setFullTime(anyLong());
    }

    @Test public void phasesEndOnTheConfiguredTickEvenForNonDivisors() {
        for (long ticks : new long[]{1, 7, 1187, 18000}) {
            clock.reset();
            current.set(0);
            for (int n = 1; n < ticks; n++) clock.advance(ticks, 37, null);
            assertTrue(current.get() < 12000);
            clock.advance(ticks, 37, null);
            assertEquals(12000, current.get());
            for (int n = 0; n < 37; n++) clock.advance(ticks, 37, null);
            assertEquals(24000, current.get());
        }
    }

    @Test public void onlyTestsTheNightmareLockWhenCrossingDawn() {
        var nightmares = mock(NightmareManager.class);
        current.set(11999);
        clock.advance(3, 4, nightmares);
        assertEquals(12000, current.get());
        for (int n = 0; n < 3; n++) clock.advance(3, 4, nightmares);
        verifyNoInteractions(nightmares);
        when(nightmares.hasActiveNightmare(world)).thenReturn(true, true, false);
        clock.advance(3, 4, nightmares);
        assertEquals(23999, current.get());
        clock.advance(3, 4, nightmares);
        assertEquals(23999, current.get());
        clock.advance(3, 4, nightmares);
        assertEquals(24000, current.get());
    }

    @Test public void externalChangesClearTheRemainderWithoutWrappingLongs() {
        clock.advance(18000, 6000, null);
        current.set(100);
        clock.advance(18000, 6000, null);
        assertEquals(100, current.get());
        current.set(Long.MAX_VALUE);
        clock.advance(1, 1, null);
        assertEquals(Long.MAX_VALUE, current.get());
        assertFalse(clock.skipToDawn());
    }

    @Test public void rejectedTimeChangeDoesNotCountAsMorning() {
        current.set(13000);
        doNothing().when(world).setFullTime(24000L);
        assertFalse(clock.skipToDawn());
        assertEquals(13000, current.get());
    }

    @Test public void vetoPreservesWeatherTimers() {
        when(world.hasStorm()).thenReturn(true);
        when(world.isThundering()).thenReturn(true);
        when(world.getWeatherDuration()).thenReturn(315);
        when(world.getClearWeatherDuration()).thenReturn(42);
        assertFalse(clock.clearWeather(12000));
        verify(world).setWeatherDuration(315);
        verify(world).setClearWeatherDuration(42);
        verify(world, never()).setThundering(false);
        verify(world, never()).setClearWeatherDuration(12000);
    }
}
