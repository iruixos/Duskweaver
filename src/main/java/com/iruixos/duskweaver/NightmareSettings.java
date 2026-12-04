package com.iruixos.duskweaver;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;
import org.bukkit.enchantments.Enchantment;
import java.util.*;

record NightmareSettings(List<Tier> tiers, boolean rewardsEnabled, int normalMultiplier, int hardMultiplier) {
    record Reward(Material material, int weight, int min, int max) {}
    record Tier(double health, List<Material> armor, int protection, int thorns, List<EntityType> monsters,
                String displayName, List<String> names, List<String> titles, boolean bossBar, int rolls, List<Reward> rewards) {}
    private static final Set<EntityType> MONSTERS = Set.of(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SPIDER,
            EntityType.HUSK, EntityType.WITHER_SKELETON, EntityType.STRAY, EntityType.BOGGED, EntityType.DROWNED,
            EntityType.CAVE_SPIDER, EntityType.ZOMBIE_VILLAGER);
    Tier tier(int number) { return tiers.get(number - 1); }

    static NightmareSettings read(ConfigurationSection cfg, ConfigurationSection defaults) {
        List<Tier> tiers = new ArrayList<>();
        for (int n = 1; n <= 3; n++) {
            String path = "nightmares.tiers." + n;
            double hp = cfg.getDouble(path + ".health", Double.NaN);
            if (!Double.isFinite(hp) || hp < 1 || hp > 1024)
                throw new IllegalArgumentException(path + ".health must be from 1 to 1024");
            String armorKey = cfg.getString(path + ".armor", n == 1 ? "NONE" : n == 2 ? "IRON" : "DIAMOND");
            List<Material> armor = new ArrayList<>();
            if (!"NONE".equalsIgnoreCase(armorKey)) {
                for (String slot : List.of("HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS")) {
                    Material piece = Material.matchMaterial(armorKey.trim().toUpperCase(Locale.ROOT) + "_" + slot);
                    if (piece == null || !piece.isItem()) throw new IllegalArgumentException("Unknown armor set at " + path + ".armor");
                    armor.add(piece);
                }
            }
            int protection = integer(cfg, path + ".protection-level", 0, 0, Enchantment.PROTECTION.getMaxLevel());
            int thorns = integer(cfg, path + ".thorns-level", 0, 0, Enchantment.THORNS.getMaxLevel());
            List<EntityType> types = new ArrayList<>();
            for (String value : cfg.getStringList(path + ".monsters")) {
                EntityType type;
                try { type = EntityType.valueOf(value.trim().toUpperCase(Locale.ROOT)); }
                catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Unknown monster " + value + " at " + path); }
                if (!MONSTERS.contains(type)) throw new IllegalArgumentException("Unsupported monster " + value + " at " + path);
                types.add(type);
            }
            if (types.isEmpty()) throw new IllegalArgumentException("Empty monster pool at " + path);
            String lootPath = "nightmares.rewards.tiers." + n;
            ConfigurationSection table = cfg.getConfigurationSection(lootPath);
            if (table == null || table.getKeys(false).isEmpty()) table = defaults.getConfigurationSection(lootPath);
            List<Reward> rewards = new ArrayList<>();
            Set<Material> seen = EnumSet.noneOf(Material.class);
            for (String key : Objects.requireNonNull(table, lootPath).getKeys(false)) {
                Material item = Material.matchMaterial(key);
                if (item == null || item.isAir() || !item.isItem() || !seen.add(item))
                    throw new IllegalArgumentException("Invalid or duplicate reward item at " + lootPath + "." + key);
                int weight = integer(table, key + ".weight", 0, 0, Integer.MAX_VALUE);
                int min = integer(table, key + ".min", 1, 1, 100000);
                int max = integer(table, key + ".max", min, min, 100000);
                if (weight > 0) rewards.add(new Reward(item, weight, min, max));
            }
            int rolls = integer(cfg, "nightmares.rewards.rolls-per-tier." + n, n, 0, Integer.MAX_VALUE);
            tiers.add(new Tier(hp, List.copyOf(armor), protection, thorns, List.copyOf(types),
                    cfg.getString(path + ".display-name", "Nightmare Shadow"), names(cfg, path + ".names", "Nightmare Horror"),
                    names(cfg, path + ".titles", "the Nameless"), cfg.getBoolean(path + ".boss-bar.enabled", true), rolls,
                    List.copyOf(rewards)));
        }
        return new NightmareSettings(List.copyOf(tiers), cfg.getBoolean("nightmares.rewards.enabled", true),
                multiplier(cfg, "normal", 1), multiplier(cfg, "hard", 2));
    }

    static int integer(ConfigurationSection cfg, String path, int fallback, int min, int max) {
        if (cfg.contains(path) && !cfg.isInt(path)) throw new IllegalArgumentException(path + " must be an integer");
        int value = cfg.getInt(path, fallback);
        if (value < min || value > max) throw new IllegalArgumentException(path + " must be from " + min + " to " + max);
        return value;
    }
    private static int multiplier(ConfigurationSection cfg, String key, int fallback) {
        String path = "nightmares.rewards.difficulty-multipliers." + key;
        int value = integer(cfg, path + ".multiplier", fallback, 0, 64);
        return cfg.getBoolean(path + ".enabled", true) ? value : 1;
    }
    private static List<String> names(ConfigurationSection cfg, String path, String fallback) {
        List<String> entries = cfg.getStringList(path).stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        return entries.isEmpty() ? List.of(fallback) : entries;
    }
}
