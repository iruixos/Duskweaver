package com.iruixos.duskweaver;

import java.lang.reflect.*;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Optional, late-bound dependency. Older VanillaPlusSuite versions use the local activity timer. */
final class AfkProvider {
    private Plugin provider;
    private Method available, query;
    Boolean isAfk(UUID id) {
        Plugin current = Bukkit.getPluginManager().getPlugin("VanillaPlusSuite");
        if (current != provider) {
            provider = current;
            available = null;
            query = null;
            if (provider != null) try {
                available = provider.getClass().getMethod("isAfkDetectionEnabled");
                query = provider.getClass().getMethod("isAfk", UUID.class);
            } catch (NoSuchMethodException ignored) { /* optional API introduced in 1.5.2 */ }
        }
        if (provider == null || !provider.isEnabled() || available == null || query == null) return null;
        try {
            if (Boolean.TRUE.equals(available.invoke(provider))) return (Boolean) query.invoke(provider, id);
        } catch (ReflectiveOperationException | ClassCastException ignored) { /* use standalone state */ }
        return null;
    }
}
