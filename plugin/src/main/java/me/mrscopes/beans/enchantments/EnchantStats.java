package me.mrscopes.beans.enchantments;

import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.skript.SkriptBridge;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Enchant stats ("chance" of "nuke" at 5) from where the enchant files put them,
 * {-ce::<enchantment>::<stat>::<level>}, cached per enchant until zcache.sk says it changed
 * (cacheSpecificEnchantment → {@link #reload}). Resolves like the old Skript expression did: the
 * level's value, else ascended (level 100+) uses its tuned value or the old overlevel, and levels
 * above max extrapolate from the last two levels. Numbers and timespans only: a potion effect
 * above max level comes back as {@link #FALLBACK}, for enchantStatFallback in Skript to work out.
 * Safe from any thread (async sections read stats too).
 */
public final class EnchantStats {

    private EnchantStats() {}

    /** The value needs Skript to work out (a potion effect above max level). */
    public static final Object FALLBACK = new Object();
    private static final Object NONE = new Object();

    private static final class Stats {
        final String name;
        final long maxLevel; // 0 = not set
        final Map<String, Map<String, Object>> levels = new ConcurrentHashMap<>();
        final Map<String, Object> resolved = new ConcurrentHashMap<>();

        Stats(String name) {
            this.name = name;
            this.maxLevel = (long) SkriptBridge.number(SkriptBridge.get("-ce::" + name + "::max level"), 0);
        }
    }

    private static final Map<String, Stats> STATS = new ConcurrentHashMap<>();

    /** zcache.sk changed this enchant's {-ce::*}. */
    public static void reload(String enchantment) {
        STATS.remove(enchantment.toLowerCase());
    }

    public static void reloadAll() {
        STATS.clear();
    }

    /** The stat's value, null if it has none at that level, or {@link #FALLBACK}. */
    public static Object stat(String enchantment, String key, long level) {
        Stats stats = STATS.computeIfAbsent(enchantment.toLowerCase(), Stats::new);
        String memo = key + '#' + level;
        Object cached = stats.resolved.get(memo);
        if (cached != null) return cached == NONE ? null : cached;
        Object value = resolve(stats, key, level);
        stats.resolved.put(memo, value == null ? NONE : value);
        return value;
    }

    private static Object resolve(Stats stats, String key, long level) {
        Map<String, Object> levels = stats.levels.computeIfAbsent(key,
                ignored -> new HashMap<>(SkriptBridge.list("-ce::" + stats.name + "::" + key + "::*")));
        long maxLevel = stats.maxLevel;
        Object value = levels.get(Long.toString(level));
        // ascended: the tuned value, or the old overlevel's extrapolation
        if (value == null && maxLevel > 1 && level >= 100) {
            value = levels.get("ascended");
            level = maxLevel >= 5 ? maxLevel + 3 : maxLevel + 2;
        }
        if (value == null && maxLevel > 0 && level > maxLevel) {
            Object maxValue = levels.get(Long.toString(maxLevel));
            Object previousValue = levels.get(Long.toString(maxLevel - 1));
            if (maxValue != null && previousValue != null && !(maxValue instanceof Map) && !(previousValue instanceof Map)) {
                double max = magnitude(maxValue), previous = magnitude(previousValue);
                if (Double.isNaN(max) || Double.isNaN(previous)) return FALLBACK;
                double extrapolated = max > previous
                        ? max + (level - maxLevel) * (max - previous)
                        : max / Math.pow(previous / max, level - maxLevel);
                value = maxValue instanceof Timespan ? new Timespan((long) extrapolated) : (Object) extrapolated;
            }
        }
        return value instanceof Map ? null : value;
    }

    public static double magnitude(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof Timespan timespan) return timespan.getAs(Timespan.TimePeriod.MILLISECOND);
        return Double.NaN;
    }
}
