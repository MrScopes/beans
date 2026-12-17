package me.mrscopes.beans.mine;

import ch.njol.skript.aliases.ItemType;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A broken block's rewards (core/mine.sk's blockReward), counted here on the main thread and paid
 * by mine.sk off it: every few ticks miningPayout takes {@link #drain()} and adds the money, dust,
 * blocks, levels and clan points, applying its own multipliers. What blocks are worth stays in
 * mine.sk ({-sell::*}, {-dust::*}), read at each drain, so changing it there works right away.
 * Finding a beacon runs mine.sk's miningBeaconFound.
 */
public final class MiningRewards implements Listener {

    private MiningRewards() {}

    public static void enable(Plugin plugin) {
        Bukkit.getPluginManager().registerEvents(new MiningRewards(), plugin);
    }

    private static final class Pending {
        final Player player;
        long blocks, progress;
        double compensationMoney, compensationDust, boostMoney, boostDust;
        final EnumMap<Material, Long> broken = new EnumMap<>(Material.class);
        final EnumMap<Material, Long> drops = new EnumMap<>(Material.class);

        Pending(Player player) {
            this.player = player;
        }
    }

    private static final Object LOCK = new Object();
    private static HashMap<UUID, Pending> pending = new HashMap<>();

    /**
     * One player's rewards since the last drain, before their multipliers (miningPayout applies those).
     * money: drops and compensation. dust: broken blocks, before fortune. fortunedDust: compensation's,
     * fortune already in. boostMoney/boostDust: from enchants like money boost, which get no fortune
     * (they still count as earned, see miningPayout).
     */
    public record Payout(Player player, long blocks, long progress, double money, double dust,
                         double fortunedDust, double boostMoney, double boostDust) {}

    private static Pending pending(Player player) {
        return pending.computeIfAbsent(player.getUniqueId(), ignored -> new Pending(player));
    }

    /** An area enchant paid as compensation (miningCompensate): blocks, money and dust before the player's multipliers. */
    public static void addCompensation(Player player, long blocks, double money, double dust) {
        synchronized (LOCK) {
            Pending counts = pending(player);
            counts.blocks += blocks;
            counts.progress += blocks;
            counts.compensationMoney += money;
            counts.compensationDust += dust;
        }
    }

    /** Money and dust from an enchant like money boost, before the player's multipliers. */
    public static void addBoost(Player player, double money, double dust) {
        synchronized (LOCK) {
            Pending counts = pending(player);
            counts.boostMoney += money;
            counts.boostDust += dust;
        }
    }

    /** Takes everything counted since the last call. Safe off the main thread. */
    public static List<Payout> drain() {
        HashMap<UUID, Pending> taken;
        synchronized (LOCK) {
            if (pending.isEmpty()) return List.of();
            taken = pending;
            pending = new HashMap<>();
        }
        List<Payout> payouts = new ArrayList<>(taken.size());
        for (Pending each : taken.values()) {
            double money = 0, dust = 0;
            for (Map.Entry<Material, Long> drop : each.drops.entrySet()) {
                money += worth("-sell::", drop.getKey()) * drop.getValue();
            }
            for (Map.Entry<Material, Long> broken : each.broken.entrySet()) {
                dust += worth("-dust::", broken.getKey()) * broken.getValue();
            }
            payouts.add(new Payout(each.player, each.blocks, each.progress, money + each.compensationMoney, dust,
                    each.compensationDust, each.boostMoney, each.boostDust));
        }
        return payouts;
    }

    private static final Map<Material, String> TYPE_KEYS = new ConcurrentHashMap<>();

    /** {-sell::%type%} / {-dust::%type%} for a material, 0 if it's worth nothing. */
    private static double worth(String table, Material material) {
        String key = TYPE_KEYS.computeIfAbsent(material, type -> SkriptBridge.key(new ItemType(type)));
        return SkriptBridge.number(SkriptBridge.get(table + key), 0);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        // like Skript's "cancel drops": no items and no experience orbs
        event.setDropItems(false);
        event.setExpToDrop(0);
        Player player = event.getPlayer();
        Block block = event.getBlock();
        Material type = block.getType();

        var drops = block.getDrops(player.getInventory().getItemInMainHand(), player);
        long extraIce = 0;
        if (type == Material.PACKED_ICE) {
            Object fortune = SkriptBridge.get("-cached enchantments::" + player.getUniqueId() + "::pickaxe::vanilla::fortune");
            extraIce = (long) SkriptBridge.number(fortune, 0) + 1;
        }

        synchronized (LOCK) {
            Pending counts = pending(player);
            if (!type.isAir()) counts.blocks++;
            counts.progress++;
            counts.broken.merge(type, 1L, Long::sum);
            for (ItemStack drop : drops) {
                counts.drops.merge(drop.getType(), (long) drop.getAmount(), Long::sum);
            }
            if (extraIce > 0) counts.drops.merge(Material.PACKED_ICE, extraIce, Long::sum);
        }

        if (type == Material.BEACON) SkriptBridge.call("miningBeaconFound", player);
    }
}
