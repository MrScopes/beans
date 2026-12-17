package me.mrscopes.beans.mine;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.util.Date;
import me.mrscopes.beans.enchantments.EnchantStats;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pickaxe enchant rolls and the mining work queue, the hot path of enchantments/events.sk and
 * enchantments/queue.sk. Everything that's ever tuned stays in Skript: the enchants themselves
 * ({-ce::*}: stats, onBreak), what a player has ({-cached enchantments::*}), cooldowns
 * ({-enchant cooldown::*}), luck, effects, multipliers and compensation payouts (miningCompensate).
 * This only reads those where the scripts keep them and runs the scripts' functions, so a reload
 * there takes effect right away. Enchant definitions are cached here until
 * cacheSpecificEnchantment (zcache.sk) says one changed.
 * <p>
 * A broken mine block queues a roll; every tick the queue runs for at most {@link #budgetNanos},
 * one job per player in turn, so a backlog only delays its own player. A roll checks each pickaxe
 * enchant (highest priority first): chance with luck, cooldown, disabled, passive disable. Procs
 * start their cooldown, are added to {-mining procs::*} (echo) and either run their onBreak now,
 * or, for area enchants (a "compensation" stat), get their own job. A job that waited over
 * {@link #maxWait} ticks pays its area enchants as compensation instead of running them late.
 */
public final class MiningEnchants implements Listener {

    private MiningEnchants() {}

    /** Main-thread time the queue may use each tick (queue.sk sets these from its options). */
    public static volatile long budgetNanos = 2_000_000;
    /** With this many of a player's jobs waiting, their new blocks stop rolling. */
    public static volatile int playerCap = 300;
    /** Ticks a job may wait before its area enchants pay compensation instead. */
    public static volatile int maxWait = 60;

    public static void configure(double budgetMs, int cap, int wait) {
        budgetNanos = (long) (budgetMs * 1_000_000);
        playerCap = cap;
        maxWait = wait;
    }

    private static BukkitTask task;
    private static long tick;

    public static void enable(Plugin plugin) {
        Bukkit.getPluginManager().registerEvents(new MiningEnchants(), plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, MiningEnchants::runQueue, 1, 1);
    }

    public static void disable() {
        if (task != null) task.cancel();
        task = null;
        QUEUES.clear();
        DEFINITIONS.clear();
    }

    // ------------------------------------------------------------ definitions

    /** One enchant as zcache.sk cached it in {-ce::<name>::*}, with its stats looked up as needed. */
    private static final class Definition {
        final String name;
        final boolean rollable; // has a display and a priority, like sortedEnchantments wants
        final double priority;
        final long maxLevel; // 0 = not set
        final boolean disabled;
        final boolean hasAbilities;
        final boolean hasCompensation;

        Definition(String name) {
            this.name = name;
            String base = "-ce::" + name + "::";
            Object priority = SkriptBridge.get(base + "priority");
            this.rollable = SkriptBridge.get(base + "display") != null && priority != null;
            this.priority = SkriptBridge.number(priority, 0);
            this.maxLevel = (long) SkriptBridge.number(SkriptBridge.get(base + "max level"), 0);
            this.disabled = Boolean.TRUE.equals(SkriptBridge.get(base + "disabled"));
            this.hasAbilities = !SkriptBridge.list(base + "abilities::*").isEmpty();
            this.hasCompensation = !SkriptBridge.list(base + "compensation::*").isEmpty();
        }

        Object onBreak() {
            return SkriptBridge.get("-ce::" + name + "::onBreak");
        }

        /** "<key>" of <name> at <level> (EnchantStats, shared with the Skript expression). */
        Object stat(String key, long level) {
            return EnchantStats.stat(name, key, level);
        }
    }

    private static long millis(Object value) {
        double magnitude = EnchantStats.magnitude(value);
        return Double.isNaN(magnitude) ? -1 : (long) magnitude;
    }

    private static final Map<String, Definition> DEFINITIONS = new HashMap<>();

    private static Definition definition(String name) {
        return DEFINITIONS.computeIfAbsent(name, Definition::new);
    }

    /** cacheSpecificEnchantment: this enchant's {-ce::*} changed. */
    public static void reload(String enchantment) {
        DEFINITIONS.remove(enchantment);
        EnchantStats.reload(enchantment);
    }

    /** zcache.sk loaded: every enchant may have changed. */
    public static void reloadAll() {
        DEFINITIONS.clear();
        EnchantStats.reloadAll();
    }

    // ------------------------------------------------------------------ roll

    private static final class Entry {
        final Definition definition;
        final long level;

        Entry(Definition definition, long level) {
            this.definition = definition;
            this.level = level;
        }
    }

    /**
     * Rolls a player's pickaxe enchants for a block (miningEnchants). type: what the block was
     * when it broke. rerolled: rolled again by reroll, which then can't proc itself.
     */
    public static void roll(Player player, Block block, Object type, boolean rerolled) {
        if (!AsyncBlocks.inBounds(block.getX(), block.getY(), block.getZ())) return;
        String key = player.getUniqueId().toString();

        // {-mining procs::*}: what procced on this block (kept across rerolls of it), for echo
        String blockKey = block.getWorld().getName() + ',' + block.getX() + ',' + block.getY() + ',' + block.getZ();
        Object procsBlock = SkriptBridge.get("-mining procs block::" + key);
        if (!blockKey.equals(procsBlock)) {
            SkriptBridge.delete("-mining procs::" + key + "::*");
            SkriptBridge.set("-mining procs block::" + key, blockKey);
        }

        // passive disable blocks every passive at once
        if (effectActive("passive disable", key)) return;

        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, Object> enchant : SkriptBridge.list("-cached enchantments::" + key + "::pickaxe::*").entrySet()) {
            if (!(enchant.getValue() instanceof Number level)) continue; // "vanilla" is a nested list
            Definition definition = definition(enchant.getKey());
            if (definition.rollable) entries.add(new Entry(definition, level.longValue()));
        }
        entries.sort((a, b) -> Double.compare(b.definition.priority, a.definition.priority));

        double luck = SkriptBridge.number(SkriptBridge.get("-mining luck::" + key), 0);
        long now = System.currentTimeMillis();
        int procIndex = SkriptBridge.list("-mining procs::" + key + "::*").size();

        for (Entry entry : entries) {
            Definition definition = entry.definition;
            if (definition.onBreak() == null) continue;
            if (rerolled && definition.name.equals("reroll")) continue;
            if (!canRun(player, key, definition, entry.level, luck, now)) continue;

            startCooldown(key, definition, entry.level, now);
            SkriptBridge.set("-mining procs::" + key + "::" + (++procIndex), definition.name);
            proc(player, definition.name, entry.level, block, type);
        }
    }

    /** enchantCanRun for a passive (passive disable is checked once per roll, before this). */
    private static boolean canRun(Player player, String key, Definition definition, long level, double luck, long now) {
        if (definition.disabled && !player.isOp()) return false;

        if (definition.stat("manual chance", level) == null) {
            Object chance = definition.stat("chance", level);
            if (chance != null) {
                double percent = SkriptBridge.number(chance, 0) * 100;
                if (percent <= 0) return false;
                percent *= 1 + luck;
                if (ThreadLocalRandom.current().nextDouble() * 100 >= percent) return false;
            }
        }

        // enchants with an ability: the "cooldown" key belongs to the ability, passives ignore it
        if (!definition.hasAbilities && definition.stat("manual cooldown", level) == null) {
            Object expires = SkriptBridge.get("-enchant cooldown::" + key + "::" + definition.name);
            if (expires instanceof java.util.Date date && date.getTime() > now) return false;
        }
        return true;
    }

    /** startEnchantCooldown for a passive. */
    private static void startCooldown(String key, Definition definition, long level, long now) {
        if (definition.hasAbilities) return;
        long cooldown = millis(definition.stat("cooldown", level));
        if (cooldown < 0) return;
        double multiplier = 1;
        for (Object each : SkriptBridge.list("-cooldown multiplier::" + key + "::*").values()) {
            multiplier *= SkriptBridge.number(each, 1);
        }
        String name = "-enchant cooldown::" + key + "::" + definition.name;
        SkriptBridge.set(name, new Date(now + (long) (cooldown * multiplier)));
        SkriptBridge.set(name + "::level", level);
    }

    /** Per enchant: [runs, total ns, max ns] of its onBreak (and "roll", "compensate"), since the last {@link #timings()}. */
    private static final Map<String, long[]> TIMINGS = new HashMap<>();

    private static void timed(String name, Runnable runnable) {
        long started = System.nanoTime();
        try {
            runnable.run();
        } finally {
            long took = System.nanoTime() - started;
            long[] timing = TIMINGS.computeIfAbsent(name, ignored -> new long[3]);
            timing[0]++;
            timing[1] += took;
            timing[2] = Math.max(timing[2], took);
        }
    }

    /** The slowest onBreaks by total time: "name runs/totalMs/maxMs ...", resetting them. */
    public static String timings() {
        StringBuilder builder = new StringBuilder();
        TIMINGS.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]))
                .limit(25)
                .forEach(entry -> builder.append(String.format("%s %d/%.1f/%.1f  ", entry.getKey(),
                        entry.getValue()[0], entry.getValue()[1] / 1e6, entry.getValue()[2] / 1e6)));
        TIMINGS.clear();
        return builder.toString();
    }

    private static boolean effectActive(String effect, String key) {
        Object until = SkriptBridge.get("-custom effect::" + effect + "::" + key);
        return until instanceof java.util.Date date && date.getTime() > System.currentTimeMillis();
    }

    /**
     * One enchant's proc (miningQueueProc): from a roll, or an enchant that runs others (miracle,
     * chaos, overdrive, echo). Area enchants get their own job (or pay compensation if the job
     * running now is stale), the rest run right away.
     */
    public static void proc(Player player, String enchantment, long level, Block block, Object type) {
        Definition definition = definition(enchantment);
        PlayerQueue queue = QUEUES.get(player.getUniqueId());
        if (!definition.hasCompensation) {
            Object onBreak = definition.onBreak();
            timed(enchantment, () -> SkriptBridge.run(onBreak, player, level, block));
        } else if (queue != null && queue.stale) {
            timed("compensate", () -> SkriptBridge.call("miningCompensate", player, enchantment, level, type));
        } else {
            add(player, new Job(block, type, enchantment, level, false));
        }
    }

    // ----------------------------------------------------------------- queue

    private record Job(Block block, Object type, String enchantment, long level, boolean rerolled, long queuedAt) {
        Job(Block block, Object type, String enchantment, long level, boolean rerolled) {
            this(block, type, enchantment, level, rerolled, tick);
        }
    }

    private static final class PlayerQueue {
        final Player player;
        final ArrayDeque<Job> jobs = new ArrayDeque<>();
        boolean stale; // the job running now waited over maxWait

        PlayerQueue(Player player) {
            this.player = player;
        }
    }

    /** Players with jobs waiting, in the order they take turns. Main thread only. */
    private static final LinkedHashMap<UUID, PlayerQueue> QUEUES = new LinkedHashMap<>();
    private static UUID turn;
    private static long ranJobs, ranNanos, maxTickNanos, compensated;

    private static void add(Player player, Job job) {
        QUEUES.computeIfAbsent(player.getUniqueId(), ignored -> new PlayerQueue(player)).jobs.add(job);
    }

    /** A block broken in the mine: roll its enchants once the queue gets to it (miningQueueBlock). */
    public static void queueBlock(Player player, Block block, Object type, boolean rerolled) {
        PlayerQueue queue = QUEUES.get(player.getUniqueId());
        if (queue != null && queue.jobs.size() >= playerCap) return;
        add(player, new Job(block, type, null, 0, rerolled));
    }

    public static void clear(Player player) {
        QUEUES.remove(player.getUniqueId());
    }

    public static int queued(Player player) {
        PlayerQueue queue = QUEUES.get(player.getUniqueId());
        return queue == null ? 0 : queue.jobs.size();
    }

    /** "jobs=.. ms=.. maxTickMs=.. waiting=.. compensated=..", resetting the counters. */
    public static String stats() {
        int waiting = 0;
        for (PlayerQueue queue : QUEUES.values()) waiting += queue.jobs.size();
        String stats = String.format("jobs=%d ms=%.3f maxTickMs=%.3f waiting=%d compensated=%d",
                ranJobs, ranNanos / 1e6, maxTickNanos / 1e6, waiting, compensated);
        ranJobs = ranNanos = maxTickNanos = compensated = 0;
        return stats;
    }

    private static void runQueue() {
        tick++;
        if (QUEUES.isEmpty()) return;
        long started = System.nanoTime();

        // take turns starting after the player served last, so a short budget doesn't keep
        // favouring the same ones
        List<PlayerQueue> order = new ArrayList<>(QUEUES.values());
        int start = 0;
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i).player.getUniqueId().equals(turn)) {
                start = i + 1;
                break;
            }
        }
        int left = order.size();
        boolean[] done = new boolean[order.size()];
        for (int step = 0; left > 0 && System.nanoTime() - started < budgetNanos; step++) {
            int index = (start + step) % order.size();
            if (done[index]) continue;
            PlayerQueue queue = order.get(index);
            turn = queue.player.getUniqueId();
            runNext(queue);
            ranJobs++;
            if (queue.jobs.isEmpty()) {
                done[index] = true;
                left--;
            }
        }

        for (Iterator<PlayerQueue> iterator = QUEUES.values().iterator(); iterator.hasNext(); ) {
            PlayerQueue queue = iterator.next();
            if (queue.jobs.isEmpty() || !queue.player.isOnline()) iterator.remove();
        }

        long took = System.nanoTime() - started;
        ranNanos += took;
        maxTickNanos = Math.max(maxTickNanos, took);
    }

    private static void runNext(PlayerQueue queue) {
        Job job = queue.jobs.poll();
        if (job == null) return;
        Player player = queue.player;
        if (!player.isOnline()) {
            queue.jobs.clear();
            return;
        }
        String key = player.getUniqueId().toString();
        // enchants that care what was broken read minedType(), the block is usually air by now
        SkriptBridge.set("-mining broken type::" + key, job.type());
        queue.stale = tick - job.queuedAt() > maxWait;
        try {
            if (job.enchantment() == null) {
                long started = System.nanoTime();
                roll(player, job.block(), job.type(), job.rerolled());
                long[] timing = TIMINGS.computeIfAbsent("job:roll", ignored -> new long[3]);
                long took = System.nanoTime() - started;
                timing[0]++;
                timing[1] += took;
                timing[2] = Math.max(timing[2], took);
            } else if (queue.stale) {
                compensated++;
                timed("compensate", () -> SkriptBridge.call("miningCompensate", player, job.enchantment(), job.level(), job.type()));
            } else {
                Object onBreak = definition(job.enchantment()).onBreak();
                timed(job.enchantment(), () -> SkriptBridge.run(onBreak, player, job.level(), job.block()));
            }
        } finally {
            queue.stale = false;
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!AsyncBlocks.inBounds(block.getX(), block.getY(), block.getZ())) return;
        queueBlock(event.getPlayer(), block, new ItemType(block), false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clear(event.getPlayer());
    }
}
