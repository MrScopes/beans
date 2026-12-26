package me.mrscopes.beans.enchantments;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An item's enchant grid: its tier sets the size, each enchant sits on it as its shape (where and
 * how it's turned is kept on the item in beans:grid). An enchant that never got a spot (put on by a
 * command) is "unplaced" and still works. One that had a spot it doesn't fit anymore is also "lost":
 * it's moved, or comes off as a book (Refit).
 * <p>
 * Shapes can change in the scripts any time, so every spot is checked again whenever an item is read: the
 * enchants that are still the shape they were placed as keep theirs, the changed ones take what's left.
 */
public final class EnchantGrid {
    static final NamespacedKey KEY = new NamespacedKey("beans", "grid");

    public record Placement(String enchantment, int x, int y, int rotation, Shape shape) {}

    public final String type;
    public final int tier, columns, rows;
    /** what's on the item, by enchant: its level */
    public final Map<String, Long> levels = new LinkedHashMap<>();
    public final Map<String, Placement> placed = new LinkedHashMap<>();
    public final List<String> unplaced = new ArrayList<>();
    /** the unplaced ones that did have a spot, and what's written down for it. kept until they're placed or taken off */
    public final Map<String, int[]> lost = new LinkedHashMap<>();
    /** the ones whose shape isn't what it was when they were placed */
    public final List<String> changed = new ArrayList<>();
    /** what's written on the item isn't what's here */
    public boolean stale;
    private final String[][] owner;

    private EnchantGrid(String type, int tier) {
        this.type = type;
        this.tier = tier;
        this.columns = Tiers.columns(tier);
        this.rows = Tiers.rows(type, tier);
        this.owner = new String[rows][columns];
    }

    public static EnchantGrid of(ItemStack tool) {
        String type = Books.typeOf(tool);
        EnchantGrid grid = new EnchantGrid(type == null ? "sword" : type, Tiers.of(tool));
        grid.levels.putAll(levels(tool));
        PersistentDataContainer stored = tool.getItemMeta() == null ? null
                : tool.getItemMeta().getPersistentDataContainer().get(KEY, PersistentDataType.TAG_CONTAINER);
        Map<String, int[]> spots = new LinkedHashMap<>();
        boolean unsigned = false;
        for (String enchantment : grid.levels.keySet()) {
            int[] spot = stored == null ? null : stored.get(new NamespacedKey("beans", enchantment), PersistentDataType.INTEGER_ARRAY);
            if (spot == null || spot.length < 3) {
                grid.unplaced.add(enchantment);
                continue;
            }
            spots.put(enchantment, spot);
            if (spot.length == 3) unsigned = true;
            if (spot.length > 3 && spot[3] != Shape.of(enchantment).signature()) grid.changed.add(enchantment);
        }
        // a changed one never pushes out one that didn't change
        for (boolean changed : new boolean[]{false, true}) {
            spots.forEach((enchantment, spot) -> {
                if (grid.changed.contains(enchantment) != changed) return;
                Shape shape = Shape.of(enchantment).rotate(spot[2]);
                if (grid.fits(shape, spot[0], spot[1], null)) grid.put(enchantment, shape, spot[0], spot[1], spot[2]);
                else {
                    grid.unplaced.add(enchantment);
                    grid.lost.put(enchantment, spot);
                }
            });
        }
        // spots of enchants that came off, too
        grid.stale = !grid.changed.isEmpty() || unsigned || grid.placed.size() != (stored == null ? 0 : stored.getKeys().size());
        return grid;
    }

    /** the custom enchants on an item and their levels */
    public static Map<String, Long> levels(ItemStack item) {
        Map<String, Long> levels = new LinkedHashMap<>();
        if (item == null || item.getItemMeta() == null) return levels;
        PersistentDataContainer container = item.getItemMeta().getPersistentDataContainer()
                .get(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER);
        if (container == null) return levels;
        for (NamespacedKey key : container.getKeys()) {
            Long level = container.get(key, PersistentDataType.LONG);
            if (level != null && level > 0) levels.put(key.getKey(), level);
        }
        return levels;
    }

    public String at(int x, int y) {
        if (x < 0 || y < 0 || x >= columns || y >= rows) return null;
        return owner[y][x];
    }

    /** whether {@code shape} can go with its top left at x, y ({@code ignore}: that enchant's cells count as free) */
    public boolean fits(Shape shape, int x, int y, String ignore) {
        for (int[] cell : shape.cells()) {
            int cx = x + cell[0], cy = y + cell[1];
            if (cx < 0 || cy < 0 || cx >= columns || cy >= rows) return false;
            String there = owner[cy][cx];
            if (there != null && !there.equals(ignore)) return false;
        }
        return true;
    }

    /** the first spot it fits, any way round: {x, y, rotation}, or null */
    public int[] firstFit(Shape base, String ignore) {
        for (int rotation = 0; rotation < 4; rotation++) {
            Shape shape = base.rotate(rotation);
            for (int y = 0; y + shape.height() <= rows; y++) {
                for (int x = 0; x + shape.width() <= columns; x++) {
                    if (fits(shape, x, y, ignore)) return new int[]{x, y, rotation};
                }
            }
        }
        return null;
    }

    public void place(String enchantment, int x, int y, int rotation) {
        remove(enchantment);
        unplaced.remove(enchantment);
        put(enchantment, Shape.of(enchantment).rotate(rotation), x, y, rotation);
    }

    /** it's not on the item anymore */
    void forget(String enchantment) {
        remove(enchantment);
        unplaced.remove(enchantment);
        lost.remove(enchantment);
    }

    private void put(String enchantment, Shape shape, int x, int y, int rotation) {
        lost.remove(enchantment);
        placed.put(enchantment, new Placement(enchantment, x, y, Math.floorMod(rotation, 4), shape));
        for (int[] cell : shape.cells()) owner[y + cell[1]][x + cell[0]] = enchantment;
    }

    public void remove(String enchantment) {
        Placement placement = placed.remove(enchantment);
        if (placement == null) return;
        for (int[] cell : placement.shape().cells()) owner[placement.y() + cell[1]][placement.x() + cell[0]] = null;
    }

    /**
     * Gives every unplaced enchant a spot: the first it fits, or if there's none, everything is laid out again,
     * biggest first. That only counts if it makes room for all of them. true if any moved
     */
    public boolean autoPlace() {
        boolean changed = fill();
        if (unplaced.isEmpty()) return changed;
        List<String> all = new ArrayList<>(levels.keySet());
        int cells = 0;
        for (String enchantment : all) cells += Shape.of(enchantment).size();
        if (cells > rows * columns) return changed;
        all.sort(java.util.Comparator.comparingInt((String enchantment) -> -Shape.of(enchantment).size()).thenComparing(enchantment -> enchantment));
        EnchantGrid again = new EnchantGrid(type, tier);
        if (!again.pack(all, 0, new int[]{TRIES})) return changed;
        for (String enchantment : new ArrayList<>(placed.keySet())) remove(enchantment);
        unplaced.clear();
        again.placed.values().forEach(each -> put(each.enchantment(), each.shape(), each.x(), each.y(), each.rotation()));
        return true;
    }

    /** how many spots a new layout may try before it gives up (a full grid has too many ways to try them all) */
    private static final int TRIES = 20_000;

    /** finds a spot for each of these from index on, taking back the ones that leave no room for the rest */
    private boolean pack(List<String> all, int index, int[] tries) {
        if (index >= all.size()) return true;
        String enchantment = all.get(index);
        Shape base = Shape.of(enchantment);
        for (int rotation = 0; rotation < 4; rotation++) {
            Shape shape = base.rotate(rotation);
            // looks the same turned: already tried
            if (rotation > 0 && shape.signature() == base.signature()) continue;
            for (int y = 0; y + shape.height() <= rows; y++) {
                for (int x = 0; x + shape.width() <= columns; x++) {
                    if (!fits(shape, x, y, null)) continue;
                    if (--tries[0] < 0) return false;
                    put(enchantment, shape, x, y, rotation);
                    if (pack(all, index + 1, tries)) return true;
                    remove(enchantment);
                }
            }
        }
        return false;
    }

    private boolean fill() {
        boolean changed = false;
        // the ones that had a spot go first
        List<String> order = new ArrayList<>(lost.keySet());
        for (String enchantment : unplaced) if (!lost.containsKey(enchantment)) order.add(enchantment);
        for (String enchantment : order) {
            int[] spot = firstFit(Shape.of(enchantment), null);
            if (spot == null) continue;
            place(enchantment, spot[0], spot[1], spot[2]);
            changed = true;
        }
        return changed;
    }

    /** writes the spots onto the item */
    public void save(ItemStack tool) {
        ItemMeta meta = tool.getItemMeta();
        if (meta == null) return;
        PersistentDataContainer data = meta.getPersistentDataContainer();
        PersistentDataContainer grid = data.getAdapterContext().newPersistentDataContainer();
        for (Placement placement : placed.values()) {
            grid.set(new NamespacedKey("beans", placement.enchantment()), PersistentDataType.INTEGER_ARRAY,
                    new int[]{placement.x(), placement.y(), placement.rotation(), Shape.of(placement.enchantment()).signature()});
        }
        lost.forEach((enchantment, spot) -> grid.set(new NamespacedKey("beans", enchantment), PersistentDataType.INTEGER_ARRAY, spot));
        data.set(KEY, PersistentDataType.TAG_CONTAINER, grid);
        tool.setItemMeta(meta);
    }

    public int used() {
        int used = 0;
        for (Placement placement : placed.values()) used += placement.shape().size();
        return used;
    }
}
