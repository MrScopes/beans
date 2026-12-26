package me.mrscopes.beans.sidebar;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Levels, and paying what mining earned. How much each level takes is the script's (core/levels.sk, {-required xp::*}).
 * <p>
 * Everything earned off the main thread is added on it ({@link #earn}): two threads changing the same variable at once
 * lose one of the changes, so money earned while someone bought something could be lost, or what they spent come back.
 */
public final class Levels {
    public static final int MAX = 100;
    /** the bar at the max level, so it doesn't look like it's about to level up */
    private static final float FULL = 0.99f;

    private Levels() {}

    private record Earned(UUID player, double blocks, double money, double dust, double progress) {}

    private static final ConcurrentLinkedQueue<Earned> EARNED = new ConcurrentLinkedQueue<>();
    private static BukkitTask task;
    private static int tick;

    public static void enable(Plugin plugin) {
        task = Bukkit.getScheduler().runTaskTimer(plugin, Levels::tick, 1, 1);
    }

    /** what was still waiting is paid before the scripts save */
    public static void disable() {
        if (task != null) task.cancel();
        pay();
    }

    /** any thread. progress counts towards the level */
    public static void earn(UUID player, double blocks, double money, double dust, double progress) {
        EARNED.add(new Earned(player, blocks, money, dust, progress));
        if (Bukkit.isPrimaryThread()) pay();
    }

    private static void tick() {
        pay();
        if (++tick % 5 == 0) for (Player player : Bukkit.getOnlinePlayers()) show(player);
    }

    private static void pay() {
        for (Earned each; (each = EARNED.poll()) != null; ) {
            SkriptBridge.add("blocks::" + each.player, each.blocks);
            SkriptBridge.add("money::" + each.player, each.money);
            SkriptBridge.add("dust::" + each.player, each.dust);
            SkriptBridge.add("level progress::" + each.player, each.progress);
            SkriptBridge.add("total level progress::" + each.player, each.progress);
        }
    }

    static double required(long level) {
        return SkriptBridge.number(SkriptBridge.get("-required xp::" + level), 0);
    }

    /** levels them up if they have enough (commands change it too), and shows it on the xp bar */
    private static void show(Player player) {
        Object stored = SkriptBridge.get("level::" + player.getUniqueId());
        // not set up yet
        if (stored == null) return;
        long level = (long) SkriptBridge.number(stored, 1), before = level;
        float bar = FULL;
        if (level < MAX) {
            Object kept = SkriptBridge.get("level progress::" + player.getUniqueId());
            double progress = SkriptBridge.number(kept, 0), needed = required(level + 1);
            while (needed > 0 && progress >= needed && level < MAX) {
                progress -= needed;
                needed = required(++level + 1);
            }
            if (level != before) {
                SkriptBridge.set("level progress::" + player.getUniqueId(), kept instanceof Long ? (Object) (long) progress : (Object) progress);
                SkriptBridge.set("level::" + player.getUniqueId(), level);
            }
            if (level < MAX) bar = needed <= 0 ? 0 : (float) Math.clamp(progress / needed, 0, 1);
        }
        int shown = (int) Math.clamp(level, 0, MAX);
        if (player.getLevel() != shown) player.setLevel(shown);
        if (Math.abs(player.getExp() - bar) > 0.0005) player.setExp(bar);
    }
}
