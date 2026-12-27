package com.iruixos.duskweaver;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static com.iruixos.duskweaver.DuskweaverPlugin.PREFIX;
import static com.iruixos.duskweaver.NightmareSettings.Reward;

final class NightmareRewards {
    private NightmareRewards() {}

    record Grant(Material material, int amount) {}

    static List<Grant> draw(List<Reward> pool, int rolls, int multiplier, Random random) {
        if (multiplier <= 0 || rolls == 0 || pool.isEmpty()) return List.of();
        var remaining = new ArrayList<>(pool);
        long total = 0;
        for (Reward reward : pool) total += reward.weight();
        int count = Math.min(rolls, pool.size());
        var grants = new ArrayList<Grant>(count);
        for (int n = 0; n < count; n++) {
            long roll = random.nextLong(total);
            int selected = 0;
            while (roll >= remaining.get(selected).weight()) {
                roll -= remaining.get(selected).weight();
                selected++;
            }
            Reward reward = remaining.remove(selected);
            total -= reward.weight();
            int amount = random.nextInt(reward.min(), reward.max() + 1) * multiplier;
            grants.add(new Grant(reward.material(), amount));
        }
        return grants;
    }

    static void award(Player player, NightmareSettings settings, int tier, Random random) {
        if (!settings.rewardsEnabled()) return;
        int multiplier = switch (player.getWorld().getDifficulty()) {
            case HARD -> settings.hardMultiplier();
            case NORMAL -> settings.normalMultiplier();
            default -> 0;
        };
        var definition = settings.tier(tier);
        for (var grant : draw(definition.rewards(), definition.rolls(), multiplier, random)) {
            int delivered = deliver(player, grant);
            String detail = delivered == grant.amount() ? "" : " (some drops blocked)";
            player.sendMessage(PREFIX.append(Component.text(
                    "Nightmare reward: " + grant.material() + " x" + delivered + detail, NamedTextColor.GOLD)));
        }
    }

    private static int deliver(Player player, Grant grant) {
        int delivered = 0;
        var inventory = player.getInventory();
        var at = player.getLocation();
        int stackSize = grant.material().getMaxStackSize();
        for (int left = grant.amount(); left > 0; left -= stackSize) {
            int amount = Math.min(stackSize, left);
            var overflow = inventory.addItem(new ItemStack(grant.material(), amount));
            delivered += amount;
            for (var item : overflow.values()) {
                int extra = item.getAmount();
                if (extra > 0 && !at.getWorld().dropItemNaturally(at, item).isValid()) delivered -= extra;
            }
        }
        return delivered;
    }
}
