package me.mrscopes.beans.enchantments;

import org.bukkit.inventory.ItemStack;

import java.util.Map;

/** Item tiers: what the next one costs, the level it needs, and how big the enchant grid gets. */
public final class Tiers {
    private Tiers() {}

    public static final int MAX = 5;

    /** grid size per tier. pickaxes get one more row */
    private static final int[] COLUMNS = {4, 5, 6, 8, 10, 10};
    private static final int[] ROWS = {2, 3, 3, 4, 4, 5};

    private static final int[] LEVEL = {0, 0, 10, 25, 50, 75};

    private static final Map<String, long[]> MONEY = Map.of(
            "pickaxe", new long[]{0, 8_000, 40_000, 500_000, 4_000_000, 25_000_000},
            "sword", new long[]{0, 9_000, 50_000, 400_000, 3_000_000, 20_000_000},
            "armor", new long[]{0, 10_000, 60_000, 500_000, 3_500_000, 22_500_000},
            "bow", new long[]{0, 5_000, 350_000, 1_000_000, 5_000_000, 25_000_000});

    private static final Map<String, long[]> DUST = Map.of(
            "pickaxe", new long[]{0, 50, 500, 5_000, 15_000, 45_000},
            "sword", new long[]{0, 50, 350, 3_000, 8_000, 25_000},
            "armor", new long[]{0, 50, 350, 3_000, 8_000, 25_000},
            "bow", new long[]{0, 50, 400, 4_000, 10_000, 30_000});

    public static int of(ItemStack item) {
        Long tier = DataTags.number(item, "tier");
        return tier == null ? 0 : (int) Math.max(0, Math.min(MAX, tier));
    }

    public static int columns(int tier) {
        return COLUMNS[clamp(tier)];
    }

    public static int rows(String type, int tier) {
        return ROWS[clamp(tier)] + ("pickaxe".equals(type) ? 1 : 0);
    }

    /** the level needed to reach {@code tier} */
    public static int level(int tier) {
        return LEVEL[clamp(tier)];
    }

    public static long money(String type, int tier) {
        long[] costs = MONEY.get(type);
        return costs == null ? 0 : costs[clamp(tier)];
    }

    public static long dust(String type, int tier) {
        long[] costs = DUST.get(type);
        return costs == null ? 0 : costs[clamp(tier)];
    }

    private static int clamp(int tier) {
        return Math.max(0, Math.min(MAX, tier));
    }
}
