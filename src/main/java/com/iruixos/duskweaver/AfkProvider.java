package com.iruixos.duskweaver;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/** Resolve the optional suite once per vote. An absent or outdated provider uses local activity. */
final class AfkProvider {
    private Plugin provider;
    private Method available, query;

    boolean active() {
        Plugin current = Bukkit.getPluginManager().getPlugin("VanillaPlusSuite");
        if (current != provider) {
            provider = current;
            available = null;
            query = null;
            if (current != null) {
                try {
                    available = current.getClass().getMethod("isAfkDetectionEnabled");
                    query = current.getClass().getMethod("isAfk", UUID.class);
                } catch (NoSuchMethodException ignored) {
                    // Optional API introduced in VanillaPlusSuite 1.5.2.
                }
            }
        }
        if (provider == null || !provider.isEnabled() || available == null || query == null) return false;
        try {
            return Boolean.TRUE.equals(available.invoke(provider));
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    Boolean isAfk(UUID id) {
        try {
            return (Boolean) query.invoke(provider, id);
        } catch (ReflectiveOperationException | ClassCastException ignored) {
            return null;
        }
    }
}
