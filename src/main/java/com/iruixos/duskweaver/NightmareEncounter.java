package com.iruixos.duskweaver;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Locale;
import java.util.UUID;

/** One owner's pending sleep, combat and presentation. The deadline spans all three waves. */
final class NightmareEncounter {
    final Player player;
    final UUID id;
    final World world;
    final Block bed;
    BukkitTask waiting;
    Monster mob;
    int tier;
    long started;
    boolean transitioning;
    private BossBar health, countdown;
    private BlockDisplay beam;

    NightmareEncounter(Player player, Block bed) {
        this.player = player;
        this.id = player.getUniqueId();
        this.world = bed.getWorld();
        this.bed = bed;
    }

    boolean started() { return tier != 0; }

    boolean expired(int seconds, long now) {
        return started() && now - started >= seconds * 1000L;
    }

    boolean owns(BlockDisplay display) { return display.equals(beam); }

    void updateBars(NightmareSettings settings, long now) {
        if (settings.visuals().countdown()) {
            long duration = settings.timeoutSeconds() * 1000L;
            long remaining = Math.max(0, duration - Math.max(0, now - started));
            long seconds = Math.ceilDiv(remaining, 1000L);
            Component title = Component.text("Nightmare", NamedTextColor.GOLD).append(
                    Component.text(String.format(Locale.ROOT, " — %02d:%02d Remaining", seconds / 60, seconds % 60),
                            NamedTextColor.LIGHT_PURPLE));
            float fraction = (float) ((double) remaining / duration);
            if (countdown == null) {
                countdown = BossBar.bossBar(title, fraction, BossBar.Color.PINK, BossBar.Overlay.PROGRESS);
                player.showBossBar(countdown);
            } else {
                countdown.name(title).progress(fraction);
            }
        } else if (countdown != null) {
            player.hideBossBar(countdown);
            countdown = null;
        }
        if (tier == 3 && settings.tier(tier).bossBar() && !transitioning) {
            var max = mob.getAttribute(Attribute.MAX_HEALTH);
            double hp = max == null ? 1 : max.getValue();
            float fraction = hp <= 0 ? 0 : (float) Math.clamp(mob.getHealth() / hp, 0, 1);
            if (health == null) {
                health = BossBar.bossBar(mob.name(), fraction, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
                player.showBossBar(health);
            } else health.progress(fraction);
        } else if (health != null) {
            player.hideBossBar(health);
            health = null;
        }
    }

    void renderBeam(NamespacedKey key, NightmareSettings.Visuals visuals) {
        if (transitioning || mob == null || mob.isDead() || !mob.isValid() || mob.getWorld() != world) {
            removeBeam();
            return;
        }
        Location target = mob.getLocation().add(0, mob.getHeight() + 0.15, 0);
        if (beam != null && beam.isValid()) {
            Location previous = beam.getLocation();
            if (previous.getWorld() == world && previous.distanceSquared(target) < 0.0001) return;
            beam.teleport(target);
            return;
        }
        var display = world.spawn(target, BlockDisplay.class, d -> {
            d.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            d.setBlock(Bukkit.createBlockData(Material.LIGHT_BLUE_STAINED_GLASS));
            d.setTransformation(new Transformation(
                    new Vector3f(-0.16f, 0f, -0.16f), new Quaternionf(),
                    new Vector3f(0.32f, visuals.height(), 0.32f), new Quaternionf()));
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(1.5f);
            d.setPersistent(false);
            d.setInterpolationDuration(visuals.interval());
            d.setTeleportDuration(visuals.interval());
        });
        if (display.isValid()) beam = display;
    }

    void removeBeam() {
        if (beam != null) {
            beam.remove();
            beam = null;
        }
    }

    void cleanup() {
        if (waiting != null) waiting.cancel();
        if (mob != null && mob.isValid() && !mob.isDead()) mob.remove();
        removeBeam();
        if (health != null) player.hideBossBar(health);
        if (countdown != null) player.hideBossBar(countdown);
    }
}
