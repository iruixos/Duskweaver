package com.iruixos.duskweaver;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.iruixos.duskweaver.DuskweaverSettings.decimal;
import static com.iruixos.duskweaver.DuskweaverSettings.integer;

record NightmareSettings(boolean enabled, boolean debug, double chance, long cooldownMillis, int timeoutSeconds,
                         int delaySeconds, boolean regularBeds, boolean strawBeds, Search search, Visuals visuals,
                         List<Tier> tiers, boolean rewardsEnabled, int normalMultiplier, int hardMultiplier) {
    record Search(int radius, int vertical, int attempts, int nodes) {}
    record Visuals(boolean countdown, boolean beam, int height, int interval, boolean explosion, boolean outcomes) {}
    record Reward(Material material, int weight, int min, int max) {}
    record Tier(double health, List<Material> armor, int protection, int thorns, List<EntityType> monsters,
                String displayName, List<String> names, List<String> titles, boolean bossBar, int rolls, List<Reward> rewards) {}

    private static final Set<EntityType> MONSTERS = Set.of(EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SPIDER,
            EntityType.HUSK, EntityType.WITHER_SKELETON, EntityType.STRAY, EntityType.BOGGED, EntityType.DROWNED,
            EntityType.CAVE_SPIDER, EntityType.ZOMBIE_VILLAGER);

    Tier tier(int number) { return tiers.get(number - 1); }

    static NightmareSettings read(ConfigurationSection cfg) {
        String cooldown = "nightmares.cooldown-minutes";
        Object raw = cfg.get(cooldown);
        long minutes = cfg.getLong(cooldown);
        if (!(raw instanceof Long || raw instanceof Integer)
                || minutes < 0 || minutes > (Long.MAX_VALUE - System.currentTimeMillis()) / 60000L)
            throw new IllegalArgumentException(cooldown + " must be a nonnegative whole number of minutes in range");
        var search = new Search(integer(cfg, "nightmares.search-radius", 24, 2, 24),
                integer(cfg, "nightmares.vertical-search-range", 16, 1, 16),
                integer(cfg, "nightmares.pathfinding.random-attempts", 20, 1, 100),
                integer(cfg, "nightmares.pathfinding.max-visited-nodes", 3000, 128, 12000));
        var visuals = new Visuals(cfg.getBoolean("nightmares.countdown-bossbar.enabled"),
                cfg.getBoolean("nightmares.visuals.beam.enabled"),
                integer(cfg, "nightmares.visuals.beam.height-blocks", 12, 2, 32),
                integer(cfg, "nightmares.visuals.beam.interval-ticks", 2, 1, 40),
                cfg.getBoolean("nightmares.visuals.spawn-explosion.enabled"),
                cfg.getBoolean("nightmares.broadcasts.outcomes.enabled"));
        int normal = multiplier(cfg, "normal", 1);
        int hard = multiplier(cfg, "hard", 2);
        boolean enabled = cfg.getBoolean("nightmares.enabled");
        boolean rewards = cfg.getBoolean("nightmares.rewards.enabled");
        List<Tier> tiers = new ArrayList<>(3);
        for (int n = 1; n <= 3; n++) {
            Tier tier = readTier(cfg, n);
            if (enabled && rewards) checkStackBudget(tier, n, Math.max(normal, hard));
            tiers.add(tier);
        }
        return new NightmareSettings(enabled, cfg.getBoolean("nightmares.debug"),
                decimal(cfg, "nightmares.spawn-chance-percent", 0, 100), minutes * 60000L,
                integer(cfg, "nightmares.encounter-timeout-seconds", 300, 10, Integer.MAX_VALUE),
                integer(cfg, "nightmares.start-delay-seconds", 5, 0, 30),
                cfg.getBoolean("nightmares.regular-beds"), cfg.getBoolean("nightmares.straw-beds"),
                search, visuals, List.copyOf(tiers), rewards, normal, hard);
    }

    private static Tier readTier(ConfigurationSection cfg, int n) {
        String path = "nightmares.tiers." + n;
        double hp = decimal(cfg, path + ".health", 1, 1024);
        List<Material> armor = armor(cfg, path + ".armor");
        int protection = integer(cfg, path + ".protection-level", 0, 0, Enchantment.PROTECTION.getMaxLevel());
        int thorns = integer(cfg, path + ".thorns-level", 0, 0, Enchantment.THORNS.getMaxLevel());
        List<EntityType> types = new ArrayList<>();
        for (String value : cfg.getStringList(path + ".monsters")) {
            EntityType type;
            try {
                type = EntityType.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Unknown monster " + value + " at " + path);
            }
            if (!MONSTERS.contains(type)) throw new IllegalArgumentException("Unsupported monster " + value + " at " + path);
            types.add(type);
        }
        if (types.isEmpty()) throw new IllegalArgumentException("Empty monster pool at " + path);
        int rolls = integer(cfg, "nightmares.rewards.rolls-per-tier." + n, n, 0, Integer.MAX_VALUE);
        String bar = path + ".boss-bar.enabled";
        if (cfg.contains(bar) && !cfg.isBoolean(bar)) throw new IllegalArgumentException(bar + " must be boolean");
        return new Tier(hp, armor, protection, thorns, List.copyOf(types),
                cfg.getString(path + ".display-name", "Nightmare Shadow"), names(cfg, path + ".names", "Nightmare Horror"),
                names(cfg, path + ".titles", "the Nameless"), cfg.getBoolean(bar, true), rolls,
                rewards(cfg, "nightmares.rewards.tiers." + n));
    }

    private static List<Material> armor(ConfigurationSection cfg, String path) {
        if (cfg.contains(path) && !cfg.isString(path)) throw new IllegalArgumentException(path + " must be a set name");
        String key = cfg.getString(path, "NONE").trim().toUpperCase(Locale.ROOT);
        if (key.equals("NONE")) return List.of();
        List<Material> armor = new ArrayList<>(4);
        for (String slot : List.of("HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS")) {
            Material piece = Material.matchMaterial(key + "_" + slot);
            if (piece == null || !piece.isItem()) throw new IllegalArgumentException("Unknown armor set at " + path);
            armor.add(piece);
        }
        return List.copyOf(armor);
    }

    private static List<Reward> rewards(ConfigurationSection cfg, String path) {
        ConfigurationSection table = cfg.getConfigurationSection(path);
        if (table == null) throw new IllegalArgumentException(path + " must be a section");
        List<Reward> rewards = new ArrayList<>();
        Set<Material> seen = EnumSet.noneOf(Material.class);
        for (String key : table.getKeys(false)) {
            String row = path + "." + key;
            Material item = Material.matchMaterial(key);
            if (item == null || item.isAir() || !item.isItem() || !seen.add(item))
                throw new IllegalArgumentException("Invalid or duplicate reward item at " + row);
            if (!table.isConfigurationSection(key) || !table.contains(key + ".weight"))
                throw new IllegalArgumentException(row + " requires a reward section with a weight");
            int weight = integer(cfg, row + ".weight", 0, 0, Integer.MAX_VALUE);
            int min = integer(cfg, row + ".min", 1, 1, 100000);
            int max = integer(cfg, row + ".max", min, min, 100000);
            if (weight > 0) rewards.add(new Reward(item, weight, min, max));
        }
        return List.copyOf(rewards);
    }

    // A full inventory turns every remaining stack into an entity on the primary thread.
    private static void checkStackBudget(Tier tier, int number, int multiplier) {
        long worst = tier.rewards().stream()
                .map(r -> Math.ceilDiv(r.max() * multiplier, r.material().getMaxStackSize()))
                .sorted(Comparator.reverseOrder()).limit(tier.rolls()).mapToLong(Integer::longValue).sum();
        if (worst > 256) throw new IllegalArgumentException("nightmares.rewards.tiers." + number
                + " can exceed 256 stacks per wave after difficulty multipliers");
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
