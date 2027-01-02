package com.iruixos.duskweaver;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;

import static com.iruixos.duskweaver.DuskweaverPlugin.PREFIX;

final class NightmareWave {
    private final NamespacedKey mobKey, ownerKey;
    private final Random random;

    NightmareWave(NamespacedKey mobKey, NamespacedKey ownerKey, Random random) {
        this.mobKey = mobKey;
        this.ownerKey = ownerKey;
        this.random = random;
    }

    Monster spawn(NightmareEncounter fight, NightmareSearch search, Location fallback,
                  int number, NightmareSettings.Tier tier) {
        List<EntityType> choices = new ArrayList<>(tier.monsters());
        Collections.shuffle(choices, random);
        var tried = EnumSet.noneOf(EntityType.class);
        for (EntityType type : choices) {
            // Duplicates still weight the shuffle, but an unsuitable footprint only needs testing once.
            if (!tried.add(type)) continue;
            Location at = search.placement(fight.player, type, fallback, number == 1);
            if (at == null) continue;
            return (Monster) fight.world.spawnEntity(at, type, SpawnReason.CUSTOM, entity -> {
                Monster mob = (Monster) entity;
                mob.getPersistentDataContainer().set(mobKey, PersistentDataType.INTEGER, number);
                mob.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, fight.id.toString());
                // A wave cannot survive a restart. Never destroy picked-up player equipment with its drops.
                mob.setPersistent(false);
                mob.setCanPickupItems(false);
                var health = mob.getAttribute(Attribute.MAX_HEALTH);
                if (health != null) {
                    health.setBaseValue(tier.health());
                    mob.setHealth(Math.min(tier.health(), health.getValue()));
                }
                equip(mob, tier, number);
                String name = number == 3 ? pick(tier.names()) + ", " + pick(tier.titles()) : tier.displayName();
                mob.customName(Component.text(name.isBlank() ? "Nightmare Shadow" : name, NamedTextColor.DARK_PURPLE));
                mob.setCustomNameVisible(true);
            });
        }
        return null;
    }

    private String pick(List<String> names) { return names.get(random.nextInt(names.size())); }

    private void equip(Monster mob, NightmareSettings.Tier tier, int number) {
        var eq = mob.getEquipment();
        if (eq == null) return;
        if (!tier.armor().isEmpty()) {
            eq.setHelmet(piece(tier, 0));
            eq.setChestplate(piece(tier, 1));
            eq.setLeggings(piece(tier, 2));
            eq.setBoots(piece(tier, 3));
            eq.setHelmetDropChance(0);
            eq.setChestplateDropChance(0);
            eq.setLeggingsDropChance(0);
            eq.setBootsDropChance(0);
        }
        if (number == 3 && mob.getType() == EntityType.HUSK) {
            eq.setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
            eq.setItemInMainHandDropChance(0);
        }
    }

    private ItemStack piece(NightmareSettings.Tier tier, int slot) {
        ItemStack item = new ItemStack(tier.armor().get(slot));
        if (tier.protection() > 0) item.addEnchantment(Enchantment.PROTECTION, tier.protection());
        if (tier.thorns() > 0) item.addEnchantment(Enchantment.THORNS, tier.thorns());
        return item;
    }

    // A broadcast has one component for every recipient. Re-check visibility
    // for each announcement because a player can vanish during a fight.
    static String publicName(Player owner) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer != owner && !viewer.canSee(owner)) return "A player";
        }
        return owner.getName();
    }

    static Component warning(String name) {
        return PREFIX.append(Component.text(name + " has been swallowed by the Nightmare! "
                + "You must dispel the shadows tormenting them before the night can pass.", NamedTextColor.LIGHT_PURPLE));
    }

    static void announce(NightmareEncounter fight, boolean explosion) {
        if (explosion) {
            Location at = fight.mob.getLocation().add(0, fight.mob.getHeight() * 0.5, 0);
            fight.world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 1);
            fight.world.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.0f);
        }
        Player player = fight.player;
        if (fight.tier == 1) Bukkit.broadcast(warning(publicName(player)));
        player.sendMessage(PREFIX.append(Component.text(fight.tier == 1 ? "The Nightmare has begun..."
                : "The Nightmare deepens...", NamedTextColor.DARK_PURPLE)));
        String omen = switch (fight.tier) {
            case 1 -> "A sinister presence stirs beyond your dreams.";
            case 2 -> "The shadows gather, and your restless slumber grows darker.";
            default -> "The veil between nightmare and reality begins to shatter.";
        };
        player.sendMessage(Component.text(omen + " (Stage " + fight.tier + " of 3)", NamedTextColor.LIGHT_PURPLE));
        fight.world.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_STARE, 0.8f, 0.6f);
    }
}
