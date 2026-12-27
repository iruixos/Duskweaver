package com.iruixos.duskweaver;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public final class AfkProviderTest {
    public interface Suite extends Plugin {
        boolean isAfkDetectionEnabled();
        boolean isAfk(UUID id);
    }
    @Test public void followsActiveModuleAndFallsBackOnDisableRemovalOrOldVersion() {
        UUID player = UUID.randomUUID();
        PluginManager manager = mock(PluginManager.class);
        Suite suite = mock(Suite.class);
        try (var server = mockStatic(Bukkit.class)) {
            server.when(Bukkit::getPluginManager).thenReturn(manager);
            AfkProvider provider = new AfkProvider();
            assertFalse(provider.active());
            when(manager.getPlugin("VanillaPlusSuite")).thenReturn(suite);
            when(suite.isEnabled()).thenReturn(true);
            when(suite.isAfkDetectionEnabled()).thenReturn(true);
            when(suite.isAfk(player)).thenReturn(true, false);
            assertTrue(provider.active());
            assertEquals(Boolean.TRUE, provider.isAfk(player));
            assertEquals(Boolean.FALSE, provider.isAfk(player));
            verify(suite, times(1)).isAfkDetectionEnabled();
            when(suite.isAfkDetectionEnabled()).thenReturn(false);
            assertFalse(provider.active());
            Plugin old = mock(Plugin.class);
            when(old.isEnabled()).thenReturn(true);
            when(manager.getPlugin("VanillaPlusSuite")).thenReturn(old);
            assertFalse(provider.active());
            when(manager.getPlugin("VanillaPlusSuite")).thenReturn(null);
            assertFalse(provider.active());
        }
    }
}
