package me.mrscopes.beans.menu;

import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Beacon summons: what beacon.sk's roll did, without running any Skript per book. Main thread.
 * <p>
 * beacon.sk still owns every rule and number. This only remembers what its functions answered:
 * <ul>
 * <li>the odds (beaconLegendaryChance, beaconUltimateBaseChance, beaconTierChance over
 * {-beacon tiers::*}), until an event starts or ends (beaconRenderGui) or one that's running runs
 * out</li>
 * <li>the pools (beaconPool for each type, legendary or not, ascended or not) and the ultimates
 * (ultimateList), until an enchantment is cached again (zcache.sk)</li>
 * <li>each book (createStoredCustomBook) with its rarity and label (beaconRarity, bsumBookLabel):
 * the same enchantment at the same level is always the same item, so it's a copy after the first</li>
 * </ul>
 * Who holds an ultimate is read live. Ascended books (numbered) and ultimates (claimed) are still
 * made by Skript each time: they're 1 in 1000 or rarer.
 * <p>
 * After a reload everything is built again a little each tick (see {@link #WARM_BUDGET_NANOS}),
 * so the first summons don't pay for it.
 */
public final class BeaconRolls {

    private BeaconRolls() {}

    static final String[] TYPES = {"random", "pickaxe", "sword", "armor", "bow"};
    /** main-thread time the warm-up may use per tick */
    private static final long WARM_BUDGET_NANOS = 1_000_000;

    /**
     * a summoned book with its rarity (beaconRarity: "All", "Rare" .. "Ultimate"), how good that is
     * (0 common .. 4 ascended, 5 ultimate), its name under it on the display (label) and its item
     * name (for chat)
     */
    public record Book(ItemStack item, String rarity, int rank, String label, Component name) {
        Book copy() {
            return new Book(item.clone(), rarity, rank, label, name);
        }
    }

    private record Ultimate(String name, String type) {}

    private record Tier(String name, double chance) {}

    /** chances in %, as beacon.sk works them out (events included) */
    private record Odds(double legendaryRandom, double legendarySpecific, double ultimateRandom,
                        double ultimateSpecific, Tier[] tiers, double tierTotal, long ascendedLevel,
                        long validUntil) {}

    private static Odds odds;
    /** "type legendary ascended" → enchantments */
    private static final Map<String, String[]> POOLS = new HashMap<>();
    private static List<Ultimate> ultimates;
    /** "enchantment level" → the book */
    private static final Map<String, Book> BOOKS = new HashMap<>();
    private static final Map<String, Long> MAX_LEVELS = new HashMap<>();

    private static Plugin plugin;
    private static BukkitTask warm;

    static void enable(Plugin owner) {
        plugin = owner;
        BeaconHandout.plugin = owner;
        reload();
    }

    static void disable() {
        if (warm != null) warm.cancel();
        warm = null;
        clear();
    }

    private static void clear() {
        odds = null;
        POOLS.clear();
        ultimates = null;
        BOOKS.clear();
        MAX_LEVELS.clear();
    }

    /** an enchantment, the odds or the books' looks changed: forget everything and build it again */
    public static void reload() {
        clear();
        warmUp();
    }

    /** an event started or ended: only the odds change */
    public static void reloadOdds() {
        odds = null;
    }

    // ------------------------------------------------------------ what Skript answered

    private static Odds odds() {
        Odds current = odds;
        if (current != null && System.currentTimeMillis() / 1000 < current.validUntil) return current;
        List<Tier> tiers = new ArrayList<>();
        double total = 0;
        for (Object tier : SkriptBridge.list("-beacon tiers::*").values()) {
            String name = String.valueOf(tier);
            double chance = Math.max(0, SkriptBridge.callNumber("beaconTierChance", 0, name));
            tiers.add(new Tier(name, chance));
            total += chance;
        }
        // a running event runs out without telling anyone: the odds are good until the first end
        long until = Long.MAX_VALUE;
        long now = System.currentTimeMillis() / 1000;
        for (String key : new String[]{"legendary", "ultimate", "ascended"}) {
            double end = SkriptBridge.number(SkriptBridge.get("events::" + key + "::end"), 0);
            if (end > now) until = Math.min(until, (long) Math.ceil(end));
        }
        current = new Odds(
                SkriptBridge.callNumber("beaconLegendaryChance", 0, "random"),
                SkriptBridge.callNumber("beaconLegendaryChance", 0, "specific"),
                SkriptBridge.callNumber("beaconUltimateBaseChance", 0, "random"),
                SkriptBridge.callNumber("beaconUltimateBaseChance", 0, "specific"),
                tiers.toArray(new Tier[0]), total,
                (long) SkriptBridge.callNumber("ascendedLevel", 100),
                until);
        odds = current;
        return current;
    }

    private static String[] pool(String type, boolean legendary, boolean ascended) {
        String key = type + " " + legendary + " " + ascended;
        String[] pool = POOLS.get(key);
        if (pool == null) {
            Object[] found = SkriptBridge.callValues("beaconPool", type, legendary, ascended);
            pool = new String[found.length];
            for (int i = 0; i < found.length; i++) pool[i] = String.valueOf(found[i]);
            POOLS.put(key, pool);
        }
        return pool;
    }

    private static List<Ultimate> ultimates() {
        if (ultimates == null) {
            List<Ultimate> found = new ArrayList<>();
            for (Object name : SkriptBridge.callValues("ultimateList")) {
                String enchantment = String.valueOf(name);
                found.add(new Ultimate(enchantment, String.valueOf(SkriptBridge.get("-ce::" + enchantment + "::type"))));
            }
            ultimates = found;
        }
        return ultimates;
    }

    /** whether an ultimate of this type ("random" = any) is still in the pool (read live) */
    private static boolean ultimateFree(String type) {
        for (Ultimate ultimate : ultimates()) {
            if (!type.equals("random") && !type.equals(ultimate.type)) continue;
            if (SkriptBridge.get("ultimate::" + ultimate.name + "::owner") == null) return true;
        }
        return false;
    }

    static long maxLevel(String enchantment) {
        return MAX_LEVELS.computeIfAbsent(enchantment,
                name -> (long) SkriptBridge.number(SkriptBridge.get("-ce::" + name + "::max level"), 1));
    }

    private static Book made(ItemStack item) {
        if (item == null) return null;
        String rarity = SkriptBridge.callText("beaconRarity", item);
        int rank = (int) SkriptBridge.callNumber("beaconRarityRank", 0, rarity);
        String label = SkriptBridge.callText("bsumBookLabel", item);
        Component name = item.getItemMeta() == null ? null : item.getItemMeta().displayName();
        return new Book(item, rarity, rank, label, name == null ? Texts.parse(label) : name);
    }

    private static Book book(String enchantment, long level) {
        String key = enchantment + " " + level;
        Book book = BOOKS.get(key);
        if (book == null) {
            book = made(me.mrscopes.beans.enchantments.Books.custom(enchantment, level, null, 0));
            if (book == null) return null;
            BOOKS.put(key, book);
        }
        return book.copy();
    }

    // ------------------------------------------------------------ the roll

    /**
     * One summon of a type ("random" or pickaxe, sword, armor, bow): the book it gives. An ultimate
     * is claimed for the player right here. Null only if nothing could be rolled 10 times running.
     */
    public static Book roll(String type, Player player) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Odds odds = odds();
        boolean specific = !type.equals("random");
        double ultimate = specific ? odds.ultimateSpecific : odds.ultimateRandom;
        if (ultimate > 0 && random.nextDouble() * 100 < ultimate && ultimateFree(type)) {
            Book pulled = made(SkriptBridge.callItem("ultimatePull", player, type));
            if (pulled != null) return pulled;
        }
        for (int tries = 0; tries < 10; tries++) {
            Book book = rollOnce(type, specific, odds, random);
            if (book != null) return book;
        }
        Bukkit.getLogger().warning("[beacons] gave up rolling a " + type + " book after 10 empty rolls");
        return null;
    }

    private static Book rollOnce(String type, boolean specific, Odds odds, ThreadLocalRandom random) {
        boolean legendary = random.nextDouble() * 100 < (specific ? odds.legendarySpecific : odds.legendaryRandom);
        String tier = rollTier(odds, random);
        boolean ascended = tier.equals("ascended");
        String[] pool = pool(type, legendary, ascended);
        // nothing of this type can ascend: it's a max level instead
        if (pool.length == 0 && ascended) {
            tier = "max";
            ascended = false;
            pool = pool(type, legendary, false);
        }
        if (pool.length == 0) {
            Bukkit.getLogger().warning("[beacons] nothing to roll: type " + type + ", legendary " + legendary + ", tier " + tier);
            return null;
        }
        String enchantment = pool[random.nextInt(pool.length)];
        long max = maxLevel(enchantment);
        long level;
        if (ascended) level = odds.ascendedLevel;
        else if (tier.equals("max")) level = max;
        else level = Math.min(max, parseLevel(tier));
        // ascended books are numbered: made fresh every time
        if (ascended) return made(me.mrscopes.beans.enchantments.Books.custom(enchantment, level, null, 0));
        Book book = book(enchantment, level);
        if (book == null) {
            Bukkit.getLogger().warning("[beacons] " + enchantment + " made no book (its \"item:\" line didn't load?)");
        }
        return book;
    }

    private static long parseLevel(String tier) {
        try {
            return Long.parseLong(tier);
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static String rollTier(Odds odds, ThreadLocalRandom random) {
        double roll = random.nextDouble() * odds.tierTotal;
        for (Tier tier : odds.tiers) {
            roll -= tier.chance;
            if (roll <= 0) return tier.name;
        }
        return "1";
    }

    // ------------------------------------------------------------ warm-up

    /**
     * Builds the odds, every pool and every book a summon can give (each enchantment at levels 1,
     * 2, 3 and max), a millisecond's worth per tick.
     */
    private static void warmUp() {
        if (plugin == null || !plugin.isEnabled()) return;
        if (warm != null) warm.cancel();
        ArrayDeque<Runnable> steps = new ArrayDeque<>();
        steps.add(() -> {
            if (SkriptBridge.has("beaconTierChance")) odds();
        });
        steps.add(() -> {
            if (SkriptBridge.has("ultimateList")) ultimates();
        });
        for (String type : TYPES) {
            for (boolean legendary : new boolean[]{false, true}) {
                for (boolean ascended : new boolean[]{false, true}) {
                    steps.add(() -> {
                        if (!SkriptBridge.has("beaconPool")) return;
                        String[] pool = pool(type, legendary, ascended);
                        // random holds every type: its books are the books of all of them
                        if (!type.equals("random") || ascended) return;
                        for (String enchantment : pool) {
                            for (long tier : new long[]{1, 2, 3, Long.MAX_VALUE}) {
                                steps.add(() -> {
                                    if (SkriptBridge.has("createStoredCustomBook")) {
                                        book(enchantment, Math.min(maxLevel(enchantment), tier));
                                    }
                                });
                            }
                        }
                    });
                }
            }
        }
        warm = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            long until = System.nanoTime() + WARM_BUDGET_NANOS;
            while (!steps.isEmpty() && System.nanoTime() < until) {
                try {
                    steps.poll().run();
                } catch (Throwable throwable) {
                    Bukkit.getLogger().warning("[beacons] warm-up step failed: " + throwable);
                }
            }
            if (steps.isEmpty() && warm != null) {
                warm.cancel();
                warm = null;
            }
        }, 1, 1);
    }
}
