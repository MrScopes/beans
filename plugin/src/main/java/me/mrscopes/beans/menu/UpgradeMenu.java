package me.mrscopes.beans.menu;

import me.mrscopes.beans.enchantments.Books;
import me.mrscopes.beans.enchantments.DataTags;
import me.mrscopes.beans.enchantments.EnchantGrid;
import me.mrscopes.beans.enchantments.Enchants;
import me.mrscopes.beans.enchantments.Refit;
import me.mrscopes.beans.enchantments.Shape;
import me.mrscopes.beans.enchantments.Tiers;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Upgrading the item in hand, floating in front of the player:
 * <ul>
 * <li>left: the item, its tier (the next one makes the grid bigger), vanilla enchants, helmet color and trim</li>
 * <li>middle: the enchant grid. Each enchant takes up its shape. Under it, the tray: books in
 * their inventory that go on this item, enchants that don't have a spot yet</li>
 * <li>right: what they're looking at, and upgrade / move / take off for the picked enchant</li>
 * </ul>
 * Click something in the tray (or Move) and its shape follows the crosshair over the grid, green
 * where it fits: click to put it there, scroll to turn it, sneak to put it back. Sneak with nothing
 * held closes it.
 */
final class UpgradeMenu extends Menu {
    static final double LEAVE = 4;
    private static final double LIFT = 0.15;
    /** the spot on the panel that's straight ahead (its middle) */
    private static final double AHEAD = -0.1;
    /** the whole panel's size: layout numbers are in panel units, this many blocks each */
    private static final double SIZE = 0.36;

    /** one grid cell, and the gap between cells */
    private static final double CELL = 0.22, GAP = 0.025;
    private static final int MAX_COLUMNS = 10;
    private static final double GRID_TOP = 0.95, GRID_LEFT = -0.25;
    /** the left and right columns' middles, and the tray's (under the grid) */
    private static final double LEFT = -1.45, COLUMN = 2.0, TRAY_X = GRID_LEFT + CELL * MAX_COLUMNS / 2;
    private static final double TRAY_Y = -0.42, TRAY_STEP = 0.3;
    // 7 a row, rows stack down. pages only past 5 full rows
    private static final int TRAY_ROW = 7, TRAY_PAGE = TRAY_ROW * 5;
    private static final float DETAILS_SCALE = 0.34f;
    private static final int DETAILS_WIDTH = 230;

    private static final Color EMPTY = argb(255, 44, 48, 62);
    private static final Color LOCKED_NEXT = argb(255, 70, 50, 18);
    private static final Color LOCKED = argb(255, 30, 22, 24);
    private static final Color FITS = argb(255, 60, 200, 90);
    private static final Color BLOCKED = argb(255, 210, 55, 55);
    private static final Color BUTTON = argb(255, 30, 30, 44);
    private static final Color BUTTON_HOVER = argb(255, 70, 70, 110);

    private record Button(String id, double x, double y, double width, double height, FakeEntity back, Color color) {}

    /** something in the tray: a book in their inventory, an enchant without a spot, or buying Armor */
    private record TrayEntry(String kind, String enchantment, int slot, ItemStack item) {}

    /** what follows the crosshair. slot: the book's inventory slot (-1 when it's not a book) */
    private record Carry(TrayEntry entry, String enchantment, Shape base) {}

    /** the grid's top. it grows up past 5 rows (tier 5 pickaxes), so the tray under it stays put */
    private final double gridTop;
    private final int slot;
    private final String type;
    private Location origin;
    private Vector right, forward;
    private double depth;
    private Location openedAt;

    private final Map<String, Button> buttons = new LinkedHashMap<>();
    private final List<FakeEntity> parts = new ArrayList<>();
    private final FakeEntity[][] cells;
    private final Color[][] cellColors;
    private FakeEntity details, detailsSide, hint, shapeBox;
    // a book's shape squares, shown beside the details instead of under them
    private final List<Component> shapeLines = new ArrayList<>();

    private EnchantGrid grid;
    /** {@link Enchants#version} when this was drawn */
    private int enchants;
    private final List<TrayEntry> tray = new ArrayList<>();
    private String traySignature = "";
    private int trayPage;

    private String selected;
    private Carry carry;
    private int rotation;
    private String hover = "";
    private double hitX, hitY;
    private boolean hit;
    private String detailsFor = "";

    private UpgradeMenu(Player player) {
        super(player);
        this.slot = player.getInventory().getHeldItemSlot();
        this.type = Books.typeOf(player.getInventory().getItemInMainHand());
        int maxRows = Tiers.rows(type, Tiers.MAX);
        gridTop = GRID_TOP + Math.max(0, maxRows - 5) * CELL;
        cells = new FakeEntity[maxRows][MAX_COLUMNS];
        cellColors = new Color[maxRows][MAX_COLUMNS];
    }

    static UpgradeMenu open(Player player) {
        if (Books.typeOf(player.getInventory().getItemInMainHand()) == null) return null;
        UpgradeMenu menu = new UpgradeMenu(player);
        menu.build();
        return menu;
    }

    private ItemStack tool() {
        return player.getInventory().getItem(slot);
    }

    private void setTool(ItemStack item) {
        player.getInventory().setItem(slot, item);
    }

    private String key() {
        return SkriptBridge.key(player);
    }

    private double balance(String what) {
        return SkriptBridge.number(SkriptBridge.get(what + "::" + key()), 0);
    }

    // ---------- layout ----------

    private Location pos(double x, double y) {
        return origin.clone().add(right.clone().multiply(x * SIZE)).add(0, y * SIZE, 0);
    }

    /** right on the panel, a hair in front so the backing never hides it */
    private Location front(double x, double y) {
        return pos(x, y).add(forward.clone().multiply(-0.005));
    }

    private void build() {
        Location eye = player.getEyeLocation();
        float yaw = snapped(player.getLocation().getYaw());
        forward = forward(yaw);
        right = rightOf(forward);
        // close and small, so it all fits on screen. only the panel's own spot has to be clear
        for (double distance : new double[]{1, 0.9, 0.8}) {
            Location attempt = eye.clone().add(forward.clone().multiply(distance)).add(right.clone().multiply(-AHEAD * SIZE)).add(0, LIFT, 0);
            if (Menus.areaClear(attempt, forward, right, -2.7 * SIZE, 2.2 * SIZE, -1.9 * SIZE, 1.3 * SIZE, -0.6, 0.3)) {
                origin = attempt;
                depth = distance;
                break;
            }
        }
        if (origin == null) {
            origin = eye.clone().add(forward.clone().multiply(0.8)).add(right.clone().multiply(-AHEAD * SIZE)).add(0, LIFT, 0);
            depth = 0.8;
        }
        origin.setYaw(yaw + 180);
        origin.setPitch(0);
        openedAt = player.getLocation();

        catcherOn();
        rect(-0.25, -1.94, 4.78, 3.26, argb(255, 150, 90, 255), 0.09);
        rect(-0.25, -1.9, 4.7, 3.18, argb(255, 14, 14, 22), 0.07);
        text(LEFT, 1.04, "&d&lUPGRADE &8» &f" + Books.toolName(type), 0.46f, CLEAR);
        // the grid's backing, then every cell it can ever have (recolored, never rebuilt)
        int maxRows = cells.length;
        rect(TRAY_X, gridTop - maxRows * CELL - 0.04, MAX_COLUMNS * CELL + 0.08, maxRows * CELL + 0.08, argb(255, 22, 22, 32), 0.05);
        for (int y = 0; y < maxRows; y++) {
            for (int x = 0; x < MAX_COLUMNS; x++) {
                double cx = GRID_LEFT + (x + 0.5) * CELL;
                double bottom = gridTop - (y + 1) * CELL + GAP / 2;
                cells[y][x] = rect(cx, bottom, CELL - GAP, CELL - GAP, EMPTY, 0.03);
            }
        }
        details = text(LEFT, 0, " ", DETAILS_SCALE, CLEAR);
        details.lineWidth(DETAILS_WIDTH);
        details.alignLeft();
        // narrower, for when a book's shape sits beside it
        detailsSide = text(LEFT - 0.3, 0, " ", DETAILS_SCALE, CLEAR);
        detailsSide.lineWidth(DETAILS_WIDTH - 70);
        detailsSide.alignLeft();
        shapeBox = text(LEFT + 0.7, 0, " ", DETAILS_SCALE, CLEAR);
        shapeBox.alignLeft();
        hint = text(TRAY_X, -1.74, " ", 0.29f, CLEAR);

        SkriptBridge.call("tutorialDid", player, "upgrade");
        refresh(true);
        soundsFor("none", -1);
        sound("minecraft:block.enchantment_table.use", 0.7f, 1.3f);
        clickCounts(6);
    }

    private FakeEntity text(double x, double y, String text, float scale, Color background) {
        FakeEntity entity = scene.text(pos(x, y));
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(text);
        entity.background(background);
        entity.scale((float) (scale * SIZE));
        entity.lineWidth(400);
        return entity;
    }

    private FakeEntity item(double x, double y, ItemStack item, float scale) {
        FakeEntity entity = scene.item(front(x, y));
        entity.item(item);
        // these are their 3D held model anywhere but in an inventory, way off the middle of their spot
        if (item.getType() == Material.TRIDENT || item.getType() == Material.SPYGLASS) {
            ((org.bukkit.entity.ItemDisplay) entity.bukkit).setItemDisplayTransform(org.bukkit.entity.ItemDisplay.ItemDisplayTransform.GUI);
        }
        // flat against the panel, so blocks don't show their sides off to one side
        entity.display().setBillboard(Display.Billboard.FIXED);
        // squashed flat so blocks don't stick out of the board
        float size = (float) (scale * SIZE);
        entity.scale(size, size, size * 0.05f);
        return entity;
    }

    /** a solid rectangle (see BeaconMenu.rect): x is its middle, y its bottom */
    private FakeEntity rect(double x, double y, double width, double height, Color color, double behind) {
        double sx = width * SIZE / 0.119;
        double sy = height * SIZE / 0.2385;
        FakeEntity entity = scene.text(pos(x - 0.0121 * sx / SIZE, y).add(forward.clone().multiply(behind * SIZE)));
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(" ");
        entity.background(color);
        entity.scale((float) sx, (float) sy, 1);
        return entity;
    }

    /** a button: a backing with its label in the middle. y is its bottom */
    private void button(String id, double x, double y, double width, double height, String label, float scale, Color color) {
        FakeEntity back = rect(x, y, width, height, color, 0.02);
        parts.add(back);
        int lines = label.split("\n").length;
        parts.add(text(x, y + (height - lines * 0.25 * scale) / 2, label, scale, CLEAR));
        buttons.put(id, new Button(id, x, y, width, height, back, color));
    }

    private FakeEntity part(FakeEntity entity) {
        parts.add(entity);
        return entity;
    }

    // ---------- drawing ----------

    /** reads the item again and redraws everything that isn't the panel. resetTray: back to its first page */
    private void refresh(boolean resetTray) {
        ItemStack tool = tool();
        if (Books.typeOf(tool) == null || !Objects.equals(Books.typeOf(tool), type)) {
            Menus.closeUpgrade(player);
            return;
        }
        enchants = Enchants.version();
        // a shape can have changed since: moved, or off and back to them as a book. what has no spot yet gets one
        Refit.check(player, slot, true);
        tool = tool();
        grid = EnchantGrid.of(tool);
        if (selected != null && !grid.levels.containsKey(selected)) selected = null;
        if (resetTray) trayPage = 0;

        for (FakeEntity entity : parts) scene.remove(entity);
        parts.clear();
        buttons.clear();
        // null, not "": looking at nothing still has to redraw (it kept the old tier text)
        detailsFor = null;

        left(tool);
        readTray();
        if (style != null) {
            hideCells();
            drawStyle(tool);
        } else {
            icons();
            drawTray();
            actions();
            paintCells();
        }
        renderHint();
    }

    /** where the upgrade / move / take off row goes (under everything else on the left) */
    private double actionsY;

    /** the left column: balance, the item and its tier, vanilla enchants, then the picked enchant's buttons and the details */
    private void left(ItemStack tool) {
        String balance = Books.dustSprite() + " &f" + Books.number(balance("dust")) + "   "
                + Books.moneySprite() + "&f" + Books.number(balance("money")) + " &8· &7Lv " + SkriptBridge.callText("levelDisplay", (long) balance("level"));
        part(text(LEFT, 0.84, balance, 0.3f, CLEAR));
        // the item in its own little frame, its tier beside it
        part(rect(LEFT - 0.74, 0.3, 0.44, 0.44, argb(255, 30, 30, 44), 0.02));
        toolIcon = part(item(LEFT - 0.74, 0.52, tool.clone(), 0.32f));
        int tier = grid.tier;
        StringBuilder stars = new StringBuilder();
        for (int i = 1; i <= Tiers.MAX; i++) stars.append(i <= tier ? "&6★" : "&8☆");
        FakeEntity tierText = part(text(LEFT + 0.25, 0.38, "&7Tier " + stars + "\n&7Grid &f" + grid.columns + "×" + grid.rows, 0.33f, CLEAR));
        tierText.alignLeft();
        if (tier < Tiers.MAX) {
            int next = tier + 1;
            boolean can = canTier(next);
            button("tier", LEFT, -0.12, COLUMN, 0.34,
                    (can ? "&a&l" : "&c&l") + "UPGRADE TIER &f" + tier + " ▶ " + next + "\n"
                            + Books.dustSprite() + "&f" + Books.number(Tiers.dust(type, next)) + " &8· "
                            + Books.moneySprite() + "&f" + Books.number(Tiers.money(type, next)) + " &8· &7Lv " + Tiers.level(next),
                    0.29f, can ? argb(255, 20, 80, 40) : argb(255, 80, 24, 24));
        } else {
            part(text(LEFT, -0.04, "&6&lMAX TIER", 0.34f, CLEAR));
        }

        double y = -0.42;
        for (String name : Books.vanillaFor(type)) {
            Enchantment enchantment = Books.vanilla(name);
            int level = enchantment == null ? 0 : tool.getEnchantmentLevel(enchantment);
            long max = vanillaMax(name);
            String display = vanillaDisplay(name);
            String label = level >= max ? "&c" + display + " " + roman(level) + " &7(MAX)"
                    : "&b" + display + (level > 0 ? " " + roman(level) : "") + " &8▶ &a" + roman(level + 1);
            button("vanilla:" + name, LEFT - 0.15, y, COLUMN - 0.3, 0.25, label, 0.3f, BUTTON);
            if (level > 0) button("vanillaoff:" + name, LEFT + COLUMN / 2 - 0.13, y, 0.26, 0.25, "&c✖", 0.33f, BUTTON);
            y -= 0.29;
        }
        if ("armor".equals(type)) {
            button("color", LEFT - COLUMN / 4 - 0.02, y, COLUMN / 2 - 0.04, 0.25, "&d&lColor", 0.3f, BUTTON);
            button("trim", LEFT + COLUMN / 4 + 0.02, y, COLUMN / 2 - 0.04, 0.25, "&b&lTrim", 0.3f, BUTTON);
            y -= 0.29;
        }
        actionsY = y - 0.06;
    }

    private boolean canTier(int next) {
        return balance("money") >= Tiers.money(type, next) && balance("dust") >= Tiers.dust(type, next)
                && balance("level") >= Tiers.level(next);
    }

    /** each placed enchant's icon over the middle of its shape */
    private void icons() {
        for (EnchantGrid.Placement placement : grid.placed.values()) {
            if (carry != null && placement.enchantment().equals(carry.enchantment())) continue;
            Shape shape = placement.shape();
            double centerX = shape.width() / 2.0, centerY = shape.height() / 2.0;
            float scale = (float) Math.min(0.25, 0.15 + 0.025 * Math.min(shape.width(), shape.height()));
            // the middle of an odd shape can be a gap or another enchant's cell: then use its nearest own cell
            if (!ownsAround(shape, centerX, centerY)) {
                double best = Double.MAX_VALUE;
                double nearX = centerX, nearY = centerY;
                for (int[] cell : shape.cells()) {
                    double dx = cell[0] + 0.5 - centerX, dy = cell[1] + 0.5 - centerY;
                    if (dx * dx + dy * dy < best) {
                        best = dx * dx + dy * dy;
                        nearX = cell[0] + 0.5;
                        nearY = cell[1] + 0.5;
                    }
                }
                centerX = nearX;
                centerY = nearY;
                scale = Math.min(scale, 0.2f);
            }
            double x = GRID_LEFT + (placement.x() + centerX) * CELL;
            double y = gridTop - (placement.y() + centerY) * CELL;
            part(item(x, y, Books.icon(placement.enchantment()), scale));
        }
    }

    /** whether every cell touching this point (in the shape's own cells) is part of the shape */
    private static boolean ownsAround(Shape shape, double x, double y) {
        int[] xs = x == Math.floor(x) ? new int[]{(int) x - 1, (int) x} : new int[]{(int) Math.floor(x)};
        int[] ys = y == Math.floor(y) ? new int[]{(int) y - 1, (int) y} : new int[]{(int) Math.floor(y)};
        for (int cx : xs) {
            for (int cy : ys) {
                boolean found = false;
                for (int[] cell : shape.cells()) {
                    if (cell[0] == cx && cell[1] == cy) found = true;
                }
                if (!found) return false;
            }
        }
        return true;
    }

    private void readTray() {
        tray.clear();
        ItemStack tool = tool();
        for (String enchantment : grid.unplaced) tray.add(new TrayEntry("unplaced", enchantment, -1, Books.icon(enchantment)));
        if ("armor".equals(type) && !grid.levels.containsKey("armor") && Books.exists("armor")) {
            tray.add(new TrayEntry("buy", "armor", -1, Books.icon("armor")));
        }
        StringBuilder signature = new StringBuilder();
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item == null || item.isEmpty() || i == slot || !Books.isBook(item)) continue;
            String custom = DataTags.text(item, "stored_custom_enchantment");
            String vanilla = DataTags.text(item, "stored_vanilla_enchantment");
            if (custom != null) {
                if (!type.equals(String.valueOf(Books.ce(custom, "type")))) continue;
                tray.add(new TrayEntry("book", custom, i, item));
            } else if (vanilla != null) {
                Enchantment enchantment = Books.vanilla(vanilla);
                if (enchantment == null || !enchantment.canEnchantItem(tool)) continue;
                tray.add(new TrayEntry("vanilla", vanilla, i, item));
            } else {
                continue;
            }
            signature.append(i).append(':').append(item.hashCode()).append(';');
        }
        traySignature = signature.toString();
    }

    /** the tray changed in their inventory (checked every few ticks) */
    private boolean trayChanged() {
        StringBuilder signature = new StringBuilder();
        ItemStack[] contents = player.getInventory().getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item == null || item.isEmpty() || i == slot || !Books.isBook(item)) continue;
            String custom = DataTags.text(item, "stored_custom_enchantment");
            if (custom != null && !type.equals(String.valueOf(Books.ce(custom, "type")))) continue;
            if (custom == null) {
                Enchantment enchantment = Books.vanilla(DataTags.text(item, "stored_vanilla_enchantment"));
                if (enchantment == null || !enchantment.canEnchantItem(tool())) continue;
            }
            signature.append(i).append(':').append(item.hashCode()).append(';');
        }
        return !signature.toString().equals(traySignature);
    }

    private void drawTray() {
        int pages = Math.max(1, (tray.size() + TRAY_PAGE - 1) / TRAY_PAGE);
        trayPage = Math.min(trayPage, pages - 1);
        if (tray.isEmpty()) {
            part(text(TRAY_X, TRAY_Y - 0.06, "&8No books for this " + Books.toolName(type).toLowerCase() + " in your inventory", 0.29f, CLEAR));
            return;
        }
        int from = trayPage * TRAY_PAGE;
        int count = Math.min(TRAY_PAGE, tray.size() - from);
        // one row is centered; more line up under the first
        double start = TRAY_X - (Math.min(count, TRAY_ROW) - 1) * TRAY_STEP / 2;
        for (int i = 0; i < count; i++) {
            TrayEntry entry = tray.get(from + i);
            double x = start + (i % TRAY_ROW) * TRAY_STEP;
            double rowY = TRAY_Y - (i / TRAY_ROW) * TRAY_STEP;
            Color color = entry.kind().equals("unplaced") ? argb(255, 110, 30, 30)
                    : entry.kind().equals("buy") ? argb(255, 30, 90, 50) : argb(255, 36, 36, 54);
            FakeEntity back = rect(x, rowY - 0.13, 0.26, 0.26, color, 0.02);
            parts.add(back);
            buttons.put("tray:" + (from + i), new Button("tray:" + (from + i), x, rowY - 0.13, 0.26, 0.26, back, color));
            part(item(x, rowY, entry.item(), 0.19f));
            if (entry.item().getAmount() > 1) part(text(x + 0.08, rowY - 0.13, "&f" + entry.item().getAmount(), 0.2f, CLEAR));
        }
        if (pages > 1) {
            double edge = (TRAY_ROW - 1) * TRAY_STEP / 2 + 0.26;
            if (trayPage > 0) button("prev", TRAY_X - edge, TRAY_Y - 0.11, 0.18, 0.22, "&f‹", 0.32f, BUTTON);
            if (trayPage < pages - 1) button("next", TRAY_X + edge, TRAY_Y - 0.11, 0.18, 0.22, "&f›", 0.32f, BUTTON);
        }
    }

    /** upgrade / move / take off, for the picked enchant */
    /** upgrade / move / take off for the picked enchant, one row on the left */
    private void actions() {
        if (selected == null || carry != null) return;
        Long level = grid.levels.get(selected);
        if (level == null) return;
        double width = (COLUMN - 0.08) / 3, step = width + 0.04;
        if (level < Books.maxLevel(selected)) {
            boolean can = balance("dust") >= cost(selected, level + 1, "dust") && balance("money") >= cost(selected, level + 1, "money");
            button("upgrade", LEFT - step, actionsY, width, 0.27, (can ? "&a&l" : "&c&l") + "UPGRADE",
                    0.3f, can ? argb(255, 20, 80, 40) : argb(255, 80, 24, 24));
        }
        button("move", LEFT, actionsY, width, 0.27, "&e&lMOVE", 0.3f, BUTTON);
        button("takeoff", LEFT + step, actionsY, width, 0.27, "&c&lTAKE OFF", 0.3f, BUTTON);
    }

    private long cost(String enchantment, long level, String what) {
        return Books.ceNumber(enchantment, what + " cost::" + level);
    }

    private void renderHint() {
        if (style != null) hint.text("&fLook &7to preview &8· &fClick &7to apply &8· &fSneak &7to go back");
        else if (carry != null) hint.text("&fScroll &7to turn it &8· &fClick &7a green spot &8· &fSneak &7to cancel");
        else hint.text("&7Click a book, then a spot on the grid &8· &fSneak &7to close");
    }

    // ---------- the grid's colors ----------

    /** the cell the crosshair is on, or null */
    private int[] hoveredCell() {
        if (!hit) return null;
        int x = (int) Math.floor((hitX - GRID_LEFT) / CELL);
        int y = (int) Math.floor((gridTop - hitY) / CELL);
        if (x < 0 || y < 0 || x >= MAX_COLUMNS || y >= cells.length) return null;
        return new int[]{x, y};
    }

    /** where what they carry would go: {x, y} of its top left, from the cell they look at */
    private int[] carrySpot(Shape shape) {
        int[] cell = hoveredCell();
        if (cell == null) return null;
        return new int[]{cell[0] - (shape.width() - 1) / 2, cell[1] - (shape.height() - 1) / 2};
    }

    private void paintCells() {
        String lookingAt = null;
        int[] cell = hoveredCell();
        if (cell != null && carry == null) lookingAt = grid.at(cell[0], cell[1]);
        Map<String, Color> ghost = new HashMap<>();
        if (carry != null) {
            Shape shape = carry.base().rotate(rotation);
            int[] spot = carrySpot(shape);
            if (spot != null) {
                boolean fits = grid.fits(shape, spot[0], spot[1], carry.enchantment());
                for (int[] at : shape.cells()) ghost.put((spot[0] + at[0]) + "," + (spot[1] + at[1]), fits ? FITS : BLOCKED);
            }
        }
        for (int y = 0; y < cells.length; y++) {
            for (int x = 0; x < MAX_COLUMNS; x++) {
                Color color;
                Color shadow = ghost.get(x + "," + y);
                String owner = grid.at(x, y);
                if (carry != null && owner != null && owner.equals(carry.enchantment())) owner = null;
                if (shadow != null) color = shadow;
                else if (x >= grid.columns || y >= grid.rows) color = unlockTier(x, y) == grid.tier + 1 ? LOCKED_NEXT : LOCKED;
                else if (owner != null) color = enchantColor(owner, owner.equals(selected) ? 2 : owner.equals(lookingAt) ? 1 : 0);
                else color = EMPTY;
                if (!color.equals(cellColors[y][x])) {
                    cellColors[y][x] = color;
                    cells[y][x].background(color);
                }
            }
        }
    }

    /** the first tier whose grid has this cell */
    private int unlockTier(int x, int y) {
        for (int tier = 0; tier <= Tiers.MAX; tier++) {
            if (x < Tiers.columns(tier) && y < Tiers.rows(type, tier)) return tier;
        }
        return Tiers.MAX;
    }

    /** brightness 0 normal, 1 looked at, 2 picked */
    private static Color enchantColor(String enchantment, int brightness) {
        net.kyori.adventure.text.format.TextColor color = Books.color(enchantment);
        // dimmer until it's looked at, but never as dark as an empty cell
        double most = Math.max(1, Math.max(color.red(), Math.max(color.green(), color.blue())));
        double by = Math.max(0.72 + 0.14 * brightness, (120 + 40 * brightness) / most);
        int white = brightness == 2 ? 45 : 0;
        return argb(255, shade(color.red(), by, white), shade(color.green(), by, white), shade(color.blue(), by, white));
    }

    private static int shade(int channel, double by, int white) {
        return (int) Math.min(255, Math.round(channel * by) + white);
    }

    // ---------- details on the right ----------

    private void renderDetails(String about) {
        if (about.equals(detailsFor)) return;
        detailsFor = about;
        List<Component> lines = new ArrayList<>();
        shapeLines.clear();
        if (about.startsWith("enchant:")) enchantDetails(about.substring(8), lines);
        else if (about.startsWith("tray:")) trayDetails(Integer.parseInt(about.substring(5)), lines);
        else if (about.equals("tier")) tierDetails(lines);
        else if (about.startsWith("vanilla:")) vanillaDetails(about.substring(8), lines);
        else if (about.startsWith("vanillaoff:")) lines.add(Books.component("&7Take " + vanillaDisplay(about.substring(11)) + " &7off as a book."));
        else if (about.startsWith("locked:")) lines.add(Books.component("&7Unlocks at &6Tier " + about.substring(7)));
        else if (about.equals("color")) lines.add(Books.component("&7Dye your helmet any color."));
        else if (about.equals("trim")) lines.add(Books.component("&7Add an armor trim pattern."));
        else if (about.startsWith("pick:")) {
            Component name = lookNames.get(about);
            if (name != null) lines.add(name);
            lines.add(Books.component("&eClick &7to put it on"));
        }
        else if (about.equals("style:none")) lines.add(Books.component("color".equals(style) ? "&7Back to plain leather." : "&7Take the trim off."));
        else if (about.equals("style:custom")) lines.add(Books.component("&7Mix any color you want."));
        else if (about.equals("style:back")) lines.add(Books.component("&7Back to the enchant grid."));
        // with a shape beside it, the text gets a narrower column
        boolean side = !shapeLines.isEmpty();
        int width = side ? DETAILS_WIDTH - 70 : DETAILS_WIDTH;
        Component text = lines.isEmpty() ? Component.text(" ") : Component.empty();
        int rows = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) text = text.append(Component.newline());
            text = text.append(lines.get(i));
            // about how many rows it wraps to (6 pixels a letter)
            int letters = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(lines.get(i)).length();
            rows += Math.max(1, (int) Math.ceil(letters * 6.0 / width));
        }
        // hangs down from under the buttons (or the top when there are none): text grows up from where it sits.
        // pushed up if it would run off the bottom of the panel
        double top = buttons.containsKey("move") ? actionsY - 0.05 : actionsY + 0.25;
        double height = Math.max(rows, side ? shapeLines.size() : 0) * 0.25 * DETAILS_SCALE + 0.03;
        top = Math.max(top, -1.84 + height);
        // the displays never move: a shift goes in with the text so they change together (moving them flickered)
        FakeEntity shown = side ? detailsSide : details;
        (side ? details : detailsSide).text(" ");
        shown.text(text);
        shown.translation(0, (float) ((top - rows * 0.25 * DETAILS_SCALE - 0.03) * SIZE), 0);

        Component shape = Component.empty();
        for (int i = 0; i < shapeLines.size(); i++) {
            if (i > 0) shape = shape.append(Component.newline());
            shape = shape.append(shapeLines.get(i));
        }
        shapeBox.text(side ? shape : Component.text(" "));
        shapeBox.translation(0, (float) ((top - shapeLines.size() * 0.25 * DETAILS_SCALE - 0.03) * SIZE), 0);
    }

    private void enchantDetails(String enchantment, List<Component> lines) {
        long level = grid.levels.getOrDefault(enchantment, 0L);
        ItemStack tool = tool();
        String special = DataTags.text(tool, "special_" + enchantment);
        Long serial = DataTags.number(tool, "serial_" + enchantment);
        lines.add(Books.component(Books.display(enchantment, level, special, serial == null ? 0 : serial)));
        for (Object line : SkriptBridge.callValues("descriptionLore", enchantment, level, player)) lines.add(Books.component(line));
        long max = Books.maxLevel(enchantment);
        lines.add(Component.empty());
        if (level < max) {
            lines.add(Books.component("&7Next level: " + Books.dustSprite() + "&f" + Books.number(cost(enchantment, level + 1, "dust"))
                    + " &8· " + Books.moneySprite() + "&f" + Books.number(cost(enchantment, level + 1, "money"))));
        } else {
            lines.add(Books.component("&7Max level."));
        }
        if (grid.unplaced.contains(enchantment)) lines.add(Books.component("&cNo spot on the grid yet."));
        else if (!enchantment.equals(selected)) lines.add(Books.component("&8Click to pick it"));
    }

    /** its shape, beside the text */
    private void shapeDetails(String enchantment) {
        shapeLines.add(Books.component("&7Shape"));
        for (String row : Books.shapeRows(enchantment)) shapeLines.add(Books.component(row));
    }

    private void trayDetails(int index, List<Component> lines) {
        if (index < 0 || index >= tray.size()) return;
        TrayEntry entry = tray.get(index);
        if (entry.kind().equals("unplaced")) {
            enchantDetails(entry.enchantment(), lines);
            shapeDetails(entry.enchantment());
            lines.add(Books.component("&eClick &7to give it a spot"));
            return;
        }
        if (entry.kind().equals("buy")) {
            lines.add(Books.component(Books.display("armor", 1, null, 0)));
            for (Object line : SkriptBridge.callValues("descriptionLore", "armor", 1L, player)) lines.add(Books.component(line));
            lines.add(Component.empty());
            lines.add(Books.component("&7Buy: " + Books.dustSprite() + "&f" + Books.number(cost("armor", 1, "dust"))
                    + " &8· " + Books.moneySprite() + "&f" + Books.number(cost("armor", 1, "money"))));
            shapeDetails("armor");
            lines.add(Books.component("&eClick &7then place it"));
            return;
        }
        if (entry.kind().equals("book")) {
            // built fresh, not the book's tooltip: an ultimate's tooltip is huge (name twice, wielder, rules)
            String enchantment = entry.enchantment();
            Long level = DataTags.number(entry.item(), "stored_level");
            Long serial = DataTags.number(entry.item(), "serial");
            long shown = level == null ? 1 : level;
            lines.add(Books.component(Books.display(enchantment, shown, DataTags.text(entry.item(), "special"), serial == null ? 0 : serial)));
            for (Object line : SkriptBridge.callValues("descriptionLore", enchantment, shown, player)) lines.add(Books.component(line));
            shapeDetails(enchantment);
            lines.add(Books.component("&eClick &7then place it"));
            return;
        }
        ItemMeta meta = entry.item().getItemMeta();
        if (meta != null && meta.displayName() != null) lines.add(meta.displayName());
        if (meta != null && meta.lore() != null) {
            for (Component line : meta.lore()) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(line);
                // the book's hints are about dragging and selling: not what this does
                if (plain.startsWith("Drag onto") || plain.startsWith("Quick Sell")) continue;
                // the shape goes in its own box beside the text, so a big one doesn't run off the panel
                String squares = plain.trim();
                if (plain.startsWith("Shape (")) {
                    shapeLines.add(Books.component("&7Shape"));
                    continue;
                }
                if (!squares.isEmpty() && squares.chars().allMatch(c -> c == '■')) {
                    shapeLines.add(line);
                    continue;
                }
                lines.add(line);
            }
        }
        lines.add(Books.component(entry.kind().equals("vanilla") ? "&eClick &7to apply" : "&eClick &7then place it"));
    }

    private void tierDetails(List<Component> lines) {
        int next = grid.tier + 1;
        lines.add(Books.component("&6&lTier " + grid.tier + " ▶ " + next));
        lines.add(Books.component("&7Grid &f" + grid.columns + "×" + grid.rows + " &8▶ &a" + Tiers.columns(next) + "×" + Tiers.rows(type, next)));
        lines.add(Component.empty());
        lines.add(Books.component(have(balance("level") >= Tiers.level(next)) + "Level " + Tiers.level(next)));
        lines.add(Books.component(have(balance("dust") >= Tiers.dust(type, next)) + Books.dustSprite() + " " + Books.number(Tiers.dust(type, next))
                + " &8(" + Books.number(balance("dust")) + ")"));
        lines.add(Books.component(have(balance("money") >= Tiers.money(type, next)) + Books.moneySprite() + Books.number(Tiers.money(type, next))
                + " &8(" + Books.number(balance("money")) + ")"));
    }

    private static String have(boolean enough) {
        return enough ? "&a✔ &f" : "&c✖ &f";
    }

    private void vanillaDetails(String name, List<Component> lines) {
        Enchantment enchantment = Books.vanilla(name);
        int level = enchantment == null ? 0 : tool().getEnchantmentLevel(enchantment);
        long max = vanillaMax(name);
        lines.add(Books.component("&b" + vanillaDisplay(name) + (level > 0 ? " " + roman(level) : "") + " &7(max " + max + ")"));
        if (level >= max) {
            lines.add(Books.component("&7Max level."));
            return;
        }
        lines.add(Books.component(have(balance("dust") >= vanillaCost(name, level + 1, "dust")) + Books.dustSprite() + " "
                + Books.number(vanillaCost(name, level + 1, "dust")) + " &8(" + Books.number(balance("dust")) + ")"));
        lines.add(Books.component(have(balance("money") >= vanillaCost(name, level + 1, "money")) + Books.moneySprite()
                + Books.number(vanillaCost(name, level + 1, "money")) + " &8(" + Books.number(balance("money")) + ")"));
        lines.add(Books.component("&eClick &7to upgrade"));
    }

    private static long vanillaMax(String name) {
        return (long) SkriptBridge.number(SkriptBridge.get("-vanilla enchantment::" + name + "::max level"), 1);
    }

    private static String vanillaDisplay(String name) {
        Object display = SkriptBridge.get("-vanilla enchantment::" + name + "::display");
        return display instanceof String text ? text : name;
    }

    private static long vanillaCost(String name, int level, String what) {
        return (long) SkriptBridge.number(SkriptBridge.get("-vanilla enchantment::" + name + "::" + what + " cost::" + level), 0);
    }

    private static String roman(long number) {
        return SkriptBridge.callText("romanNumeral", number);
    }

    // ---------- aiming ----------

    /** where the crosshair meets the panel (panel coordinates) */
    private void aimPanel() {
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        double facing = look.dot(forward);
        hit = facing > 0.2;
        if (!hit) return;
        Vector toOrigin = origin.toVector().subtract(eye.toVector());
        double distance = toOrigin.dot(forward) / facing;
        Vector at = eye.toVector().add(look.multiply(distance)).subtract(origin.toVector());
        hitX = at.dot(right) / SIZE;
        hitY = at.getY() / SIZE;
    }

    /** the button, tray slot, enchant or locked cell under the crosshair, "" for none */
    private String target() {
        if (!hit) return "";
        for (Button button : buttons.values()) {
            if (Math.abs(hitX - button.x) <= button.width / 2 && hitY >= button.y && hitY <= button.y + button.height) return button.id;
        }
        int[] cell = hoveredCell();
        if (cell == null) return "";
        if (cell[0] >= grid.columns || cell[1] >= grid.rows) return "locked:" + unlockTier(cell[0], cell[1]);
        String owner = grid.at(cell[0], cell[1]);
        return owner == null ? "cell" : "enchant:" + owner;
    }

    @Override
    void tick() {
        if (shouldClose()) {
            Menus.closeUpgrade(player);
            return;
        }
        if (enchants != Enchants.version()) {
            // an enchant changed while this is open: its shape may have
            carry = null;
            refresh(false);
        } else if (age % 10 == 0 && carry == null && trayChanged()) refresh(false);
        if (scene.closed()) return;
        aimPanel();
        String now = target();
        if (!now.equals(hover)) {
            Button old = buttons.get(hover);
            if (old != null) old.back.background(old.color);
            Button button = buttons.get(now);
            if (button != null) {
                button.back.background(BUTTON_HOVER);
                sound("minecraft:ui.button.click", 0.12f, 2);
            }
            hover = now;
        }
        if (style != null) showPreview(now);
        else paintCells();
        // what's held, else what they look at, else what's picked
        String about;
        if (carry != null) about = carry.entry() != null ? "tray:" + tray.indexOf(carry.entry()) : "enchant:" + carry.enchantment();
        else if (informs(now)) about = now;
        else about = selected == null ? "" : "enchant:" + selected;
        renderDetails(about);
    }

    private static boolean informs(String target) {
        return target.startsWith("enchant:") || target.startsWith("tray:") || target.startsWith("vanilla")
                || target.startsWith("pick:") || target.startsWith("style:")
                || target.startsWith("locked:") || target.equals("tier") || target.equals("color") || target.equals("trim");
    }

    private boolean shouldClose() {
        if (player.isDead()) return true;
        if (!player.getWorld().equals(openedAt.getWorld())) return true;
        if (player.getInventory().getHeldItemSlot() != slot) return true;
        if (!Objects.equals(Books.typeOf(tool()), type)) return true;
        return player.getLocation().distanceSquared(openedAt) > LEAVE * LEAVE;
    }

    // ---------- clicks ----------

    @Override
    void click() {
        if (!clickCounts(4)) return;
        aimPanel();
        String id = target();
        if (carry != null) {
            if (id.startsWith("tray:")) pickUp(Integer.parseInt(id.substring(5)));
            else drop();
            return;
        }
        if (id.startsWith("tray:")) {
            pickUp(Integer.parseInt(id.substring(5)));
        } else if (id.startsWith("enchant:")) {
            String enchantment = id.substring(8);
            selected = enchantment.equals(selected) ? null : enchantment;
            sound("minecraft:block.note_block.hat", 0.7f, 1.5f);
            refresh(false);
        } else if (id.equals("tier")) {
            upgradeTier();
        } else if (id.startsWith("vanilla:")) {
            upgradeVanilla(id.substring(8));
        } else if (id.startsWith("vanillaoff:")) {
            removeVanilla(id.substring(11));
        } else if (id.equals("color") || id.equals("trim")) {
            style = id;
            selected = null;
            sound("minecraft:item.armor.equip_leather", 0.7f, 1.2f);
            refresh(false);
        } else if (id.startsWith("pick:") || id.equals("style:none")) {
            applyLook(id);
        } else if (id.equals("style:custom")) {
            pickCustom();
        } else if (id.equals("style:back")) {
            leaveStyle();
        } else if (id.equals("upgrade")) {
            upgradeEnchant();
        } else if (id.equals("move")) {
            if (selected != null) startCarry(null, selected);
        } else if (id.equals("takeoff")) {
            takeOff();
        } else if (id.equals("prev") || id.equals("next")) {
            trayPage += id.equals("next") ? 1 : -1;
            sound("minecraft:item.book.page_turn", 0.8f, 1);
            refresh(false);
        } else if (selected != null) {
            selected = null;
            refresh(false);
        }
    }

    private void pickUp(int index) {
        if (index < 0 || index >= tray.size()) return;
        TrayEntry entry = tray.get(index);
        if (entry.kind().equals("vanilla")) {
            // vanilla enchants don't take up the grid: straight on
            applyBook(entry, null);
            return;
        }
        startCarry(entry, entry.enchantment());
    }

    private void startCarry(TrayEntry entry, String enchantment) {
        EnchantGrid.Placement placement = grid.placed.get(enchantment);
        rotation = placement == null ? 0 : placement.rotation();
        carry = new Carry(entry, enchantment, Shape.of(enchantment));
        selected = null;
        sound("minecraft:item.armor.equip_leather", 0.8f, 1.4f);
        refresh(false);
    }

    /** scrolled: turns what they carry a quarter */
    void scroll(int direction) {
        if (carry == null) return;
        rotation = Math.floorMod(rotation + direction, 4);
        sound("minecraft:block.wooden_button.click_on", 0.6f, 1.6f + 0.1f * rotation);
        paintCells();
    }

    private void cancelCarry() {
        carry = null;
        sound("minecraft:block.note_block.hat", 0.7f, 0.8f);
        refresh(false);
    }

    private void drop() {
        Shape shape = carry.base().rotate(rotation);
        int[] spot = carrySpot(shape);
        if (spot == null || !grid.fits(shape, spot[0], spot[1], carry.enchantment())) {
            if (spot == null) {
                cancelCarry();
                return;
            }
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return;
        }
        int[] placement = {spot[0], spot[1], rotation};
        TrayEntry entry = carry.entry();
        if (entry == null || entry.kind().equals("unplaced")) {
            // moving one that's already on the item
            ItemStack tool = tool().clone();
            EnchantGrid moved = EnchantGrid.of(tool);
            moved.place(carry.enchantment(), placement[0], placement[1], placement[2]);
            moved.save(tool);
            setTool(tool);
            selected = carry.enchantment();
            carry = null;
            sound("minecraft:block.stone_button.click_on", 0.8f, 1.2f);
            refresh(false);
        } else if (entry.kind().equals("buy")) {
            buyArmor(placement);
        } else {
            applyBook(entry, placement);
        }
    }

    private void applyBook(TrayEntry entry, int[] placement) {
        ItemStack book = player.getInventory().getItem(entry.slot());
        if (book == null || !book.isSimilar(entry.item())) {
            carry = null;
            refresh(true);
            return;
        }
        ItemStack result = Books.apply(player, book, tool(), placement);
        carry = null;
        if (result == null) {
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            refresh(false);
            return;
        }
        setTool(result);
        ItemStack left = book.clone();
        left.setAmount(book.getAmount() - 1);
        player.getInventory().setItem(entry.slot(), left.getAmount() <= 0 ? null : left);
        selected = entry.kind().equals("book") ? entry.enchantment() : null;
        sound("minecraft:block.enchantment_table.use", 0.9f, 1.2f);
        sound("minecraft:entity.player.levelup", 0.5f, 1.6f);
        refresh(false);
    }

    private boolean pay(long dust, long money) {
        if (balance("dust") < dust) {
            message("&cYou need &f" + Books.number(dust - balance("dust")) + " &cmore dust.");
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return false;
        }
        if (balance("money") < money) {
            message("&cYou need &f$" + Books.number(money - balance("money")) + " &cmore money.");
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return false;
        }
        add("dust", -dust);
        add("money", -money);
        return true;
    }

    private void add(String what, double amount) {
        String variable = what + "::" + key();
        double total = SkriptBridge.number(SkriptBridge.get(variable), 0) + amount;
        SkriptBridge.set(variable, total == Math.rint(total) ? (Object) (long) total : (Object) total);
    }

    private void buyArmor(int[] placement) {
        if (!Boolean.TRUE.equals(SkriptBridge.callValue("inSpawn", player))) {
            message("&cYou can only upgrade items in spawn.");
            return;
        }
        if (!pay(cost("armor", 1, "dust"), cost("armor", 1, "money"))) return;
        ItemStack result = SkriptBridge.callItem("enchantItem", tool(), "armor", 1L, player);
        carry = null;
        if (result != null) {
            EnchantGrid after = EnchantGrid.of(result);
            after.place("armor", placement[0], placement[1], placement[2]);
            after.save(result);
            setTool(result);
            selected = "armor";
            sound("minecraft:block.enchantment_table.use", 0.9f, 1.2f);
        }
        refresh(false);
    }

    private void upgradeEnchant() {
        if (selected == null) return;
        long level = grid.levels.getOrDefault(selected, 0L);
        if (level >= Books.maxLevel(selected)) return;
        if (!pay(cost(selected, level + 1, "dust"), cost(selected, level + 1, "money"))) return;
        ItemStack result = SkriptBridge.callItem("enchantItem", tool(), selected, level + 1, player);
        if (result != null) setTool(result);
        sound("minecraft:block.enchantment_table.use", 0.9f, 1.4f);
        sound("minecraft:entity.player.levelup", 0.5f, 1.8f);
        refresh(false);
    }

    private void takeOff() {
        if (selected == null) return;
        String enchantment = selected;
        long level = grid.levels.getOrDefault(enchantment, 0L);
        if (level <= 0) return;
        ItemStack tool = tool();
        // only the wielder's real copy comes off as a book
        if (Books.ultimate(enchantment) && !Boolean.TRUE.equals(SkriptBridge.callValue("ultimateActive", player, tool, enchantment))) {
            message("&cThat ultimate isn't yours to take off.");
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return;
        }
        String special = DataTags.text(tool, "special_" + enchantment);
        Long serial = DataTags.number(tool, "serial_" + enchantment);
        ItemStack book = Books.custom(enchantment, level, special, serial == null ? 0 : serial);
        ItemStack result = SkriptBridge.callItem("enchantItem", tool, enchantment, 0L, player);
        if (result == null) return;
        EnchantGrid.of(result).save(result);
        setTool(result);
        give(book);
        selected = null;
        sound("minecraft:item.book.page_turn", 0.9f, 0.9f);
        refresh(false);
    }

    private void give(ItemStack item) {
        if (SkriptBridge.has("giveORvaultORdrop")) SkriptBridge.call("giveORvaultORdrop", player, item);
        else giveDirectly(item);
    }

    private void upgradeTier() {
        int next = grid.tier + 1;
        if (next > Tiers.MAX) return;
        if (balance("level") < Tiers.level(next)) {
            message("&cYou need to be at least level " + Tiers.level(next) + ".");
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return;
        }
        if (!pay(Tiers.dust(type, next), Tiers.money(type, next))) return;
        ItemStack tool = tool().clone();
        DataTags.set(tool, "tier", (long) next);
        setTool(tool);
        message("&aUpgraded your " + Books.toolName(type).toLowerCase() + " to tier " + next + "! &7The grid is now &f"
                + Tiers.columns(next) + "×" + Tiers.rows(type, next) + "&7.");
        sound("minecraft:ui.toast.challenge_complete", 0.7f, 1.3f);
        refresh(false);
    }

    private void upgradeVanilla(String name) {
        Enchantment enchantment = Books.vanilla(name);
        if (enchantment == null) return;
        ItemStack tool = tool().clone();
        int level = tool.getEnchantmentLevel(enchantment);
        if (level >= vanillaMax(name)) {
            message("&cThe max level for that enchantment is " + vanillaMax(name) + ".");
            return;
        }
        if (!pay(vanillaCost(name, level + 1, "dust"), vanillaCost(name, level + 1, "money"))) return;
        tool.addUnsafeEnchantment(enchantment, level + 1);
        setTool(tool);
        sound("minecraft:block.enchantment_table.use", 0.9f, 1.4f);
        refresh(false);
    }

    private void removeVanilla(String name) {
        Enchantment enchantment = Books.vanilla(name);
        if (enchantment == null) return;
        ItemStack tool = tool().clone();
        int level = tool.getEnchantmentLevel(enchantment);
        if (level <= 0) return;
        tool.removeEnchantment(enchantment);
        setTool(tool);
        give(Books.vanillaBook(name, level, null));
        sound("minecraft:item.book.page_turn", 0.9f, 0.9f);
        refresh(false);
    }

    // ---------- helmet color and trim ----------

    /** "color" or "trim" while picking one (it covers the grid), else null */
    private String style;
    private FakeEntity preview;
    private String previewFor = "";
    private final Map<String, Component> lookNames = new HashMap<>();

    private static final Color STYLE_CURRENT = argb(255, 90, 70, 20);
    /** the try-on stand: its size, and how far it stands out from the board toward them */
    private static final double STAND_SCALE = 0.3;
    private static final double STAND_OUT = 0.11;
    private FakeEntity toolIcon;

    private void drawStyle(ItemStack tool) {
        lookNames.clear();
        part(rect(TRAY_X, -1.66, 2.5, 2.8, argb(255, 22, 22, 32), 0.025));
        boolean color = style.equals("color");
        part(text(TRAY_X, 0.98, color ? "&d&lHELMET COLOR" : "&b&lHELMET TRIM", 0.36f, CLEAR));
        preview = part(wearing(TRAY_X, 0.56, tool));
        previewFor = "";

        if (color) {
            Color current = tool.getItemMeta() instanceof LeatherArmorMeta meta ? meta.getColor() : null;
            List<String> ids = new ArrayList<>();
            Map<String, ItemStack> icons = new HashMap<>();
            String now = null;
            for (DyeColor dye : DyeColor.values()) {
                String id = "pick:color:" + dye.name();
                ids.add(id);
                icons.put(id, styled(tool, id));
                lookNames.put(id, Books.component("&f" + nice(dye.name())));
                if (dye.getColor().equals(current)) now = id;
            }
            options(ids, icons, now, 0.1, 8);
            double width = 0.75;
            button("style:none", TRAY_X - width - 0.05, -0.6, width, 0.26, "&7Plain", 0.3f, BUTTON);
            button("style:custom", TRAY_X, -0.6, width, 0.26, "&d&lCustom", 0.3f, BUTTON);
            button("style:back", TRAY_X + width + 0.05, -0.6, width, 0.26, "&f« Back", 0.3f, BUTTON);
            return;
        }

        ArmorTrim trim = tool.getItemMeta() instanceof ArmorMeta meta && meta.hasTrim() ? meta.getTrim() : null;
        part(text(TRAY_X, 0.17, "&7Pattern", 0.28f, CLEAR));
        List<String> patternIds = new ArrayList<>();
        Map<String, ItemStack> icons = new HashMap<>();
        String nowPattern = null;
        Registry<TrimPattern> patterns = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN);
        for (TrimPattern pattern : patterns) {
            NamespacedKey key = patterns.getKeyOrThrow(pattern);
            String id = "pick:pattern:" + key;
            patternIds.add(id);
            icons.put(id, new ItemStack(iconOf(key.getKey().toUpperCase() + "_ARMOR_TRIM_SMITHING_TEMPLATE")));
            lookNames.put(id, Component.translatable("trim_pattern." + key.getNamespace() + "." + key.getKey()).color(net.kyori.adventure.text.format.NamedTextColor.WHITE));
            if (trim != null && trim.getPattern().equals(pattern)) nowPattern = id;
        }
        options(patternIds, icons, nowPattern, 0.02, 9);

        double materialsY = 0.02 - ((patternIds.size() + 8) / 9) * 0.26 - 0.2;
        part(text(TRAY_X, materialsY + 0.15, "&7Material", 0.28f, CLEAR));
        List<String> materialIds = new ArrayList<>();
        String nowMaterial = null;
        Registry<TrimMaterial> materials = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL);
        for (TrimMaterial material : materials) {
            NamespacedKey key = materials.getKeyOrThrow(material);
            String id = "pick:material:" + key;
            materialIds.add(id);
            icons.put(id, new ItemStack(materialIcon(key.getKey())));
            lookNames.put(id, Component.translatable("trim_material." + key.getNamespace() + "." + key.getKey()).color(net.kyori.adventure.text.format.NamedTextColor.WHITE));
            if (trim != null && trim.getMaterial().equals(material)) nowMaterial = id;
        }
        options(materialIds, icons, nowMaterial, materialsY, 9);

        double buttonsY = materialsY - ((materialIds.size() + 8) / 9) * 0.26 - 0.15;
        button("style:none", TRAY_X - 0.42, buttonsY, 0.8, 0.26, "&7No trim", 0.3f, BUTTON);
        button("style:back", TRAY_X + 0.42, buttonsY, 0.8, 0.26, "&f« Back", 0.3f, BUTTON);
    }

    /** a row (or rows) of picks, each a square with its item. y: the first row's middle */
    private void options(List<String> ids, Map<String, ItemStack> icons, String current, double y, int perRow) {
        double step = 0.26;
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            int row = i / perRow, column = i % perRow;
            int inRow = Math.min(perRow, ids.size() - row * perRow);
            double x = TRAY_X + (column - (inRow - 1) / 2.0) * step;
            double middle = y - row * step;
            Color color = id.equals(current) ? STYLE_CURRENT : BUTTON;
            FakeEntity back = part(rect(x, middle - 0.11, 0.22, 0.22, color, 0.02));
            buttons.put(id, new Button(id, x, middle - 0.11, 0.22, 0.22, back, color));
            part(item(x, middle, icons.get(id), 0.17f));
        }
    }

    /** the big helmet shows what they look at, tried on */
    private void showPreview(String looking) {
        if (preview == null) return;
        String want = looking.startsWith("pick:") || looking.equals("style:none") ? looking : "";
        if (want.equals(previewFor)) return;
        previewFor = want;
        preview.helmet(want.isEmpty() ? tool() : styled(tool(), want));
    }

    /** the item with this pick on it */
    private ItemStack styled(ItemStack base, String id) {
        ItemStack item = base.clone();
        ItemMeta meta = item.getItemMeta();
        if (id.equals("style:none")) {
            if ("color".equals(style) && meta instanceof LeatherArmorMeta leather) leather.setColor(null);
            if ("trim".equals(style) && meta instanceof ArmorMeta armor) armor.setTrim(null);
        } else if (id.startsWith("pick:color:") && meta instanceof LeatherArmorMeta leather) {
            leather.setColor(DyeColor.valueOf(id.substring(11)).getColor());
        } else if (id.startsWith("pick:rgb:") && meta instanceof LeatherArmorMeta leather) {
            leather.setColor(Color.fromRGB(Integer.parseInt(id.substring(9))));
        } else if (meta instanceof ArmorMeta armor) {
            ArmorTrim trim = armor.hasTrim() ? armor.getTrim() : null;
            Registry<TrimPattern> patterns = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN);
            Registry<TrimMaterial> materials = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL);
            TrimPattern pattern = trim != null ? trim.getPattern() : patterns.iterator().next();
            TrimMaterial material = trim != null ? trim.getMaterial() : materials.iterator().next();
            if (id.startsWith("pick:pattern:")) pattern = patterns.get(NamespacedKey.fromString(id.substring(13)));
            if (id.startsWith("pick:material:")) material = materials.get(NamespacedKey.fromString(id.substring(14)));
            if (pattern != null && material != null) armor.setTrim(new ArmorTrim(material, pattern));
        }
        item.setItemMeta(meta);
        return item;
    }

    private void applyLook(String id) {
        ItemStack tool = tool();
        ItemStack changed = styled(tool, id);
        if (changed.isSimilar(tool)) return;
        setTool(changed);
        sound("minecraft:item.armor.equip_leather", 0.8f, 1.1f);
        // changed in place: redrawing it all flashed the grid behind for a frame
        if (toolIcon != null) toolIcon.item(changed.clone());
        for (Map.Entry<String, Button> entry : buttons.entrySet()) {
            Button button = entry.getValue();
            if (!button.id().startsWith("pick:")) continue;
            Color color = isCurrent(button.id(), changed) ? STYLE_CURRENT : BUTTON;
            if (color.equals(button.color())) continue;
            entry.setValue(new Button(button.id(), button.x(), button.y(), button.width(), button.height(), button.back(), color));
            if (!button.id().equals(hover)) button.back().background(color);
        }
        previewFor = null;
        showPreview(hover);
    }

    /** the custom color dialog is up, over the board (which stays) */
    private boolean picking;

    private void pickCustom() {
        ItemStack tool = tool();
        if (!(tool.getItemMeta() instanceof LeatherArmorMeta meta)) return;
        picking = true;
        sound("minecraft:ui.button.click", 0.5f, 1.2f);
        new ColorDialog(player, tool, () -> picking && !scene.closed(),
                color -> applyLook("pick:rgb:" + color.asRGB()), () -> picking = false).show(meta.getColor(), null);
    }

    /** whether the item already has this pick */
    private static boolean isCurrent(String id, ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        if (id.startsWith("pick:color:")) {
            return meta instanceof LeatherArmorMeta leather && DyeColor.valueOf(id.substring(11)).getColor().equals(leather.getColor());
        }
        if (!(meta instanceof ArmorMeta armor) || !armor.hasTrim()) return false;
        ArmorTrim trim = armor.getTrim();
        if (id.startsWith("pick:pattern:")) {
            return id.substring(13).equals(RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN).getKeyOrThrow(trim.getPattern()).toString());
        }
        if (id.startsWith("pick:material:")) {
            return id.substring(14).equals(RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL).getKeyOrThrow(trim.getMaterial()).toString());
        }
        return false;
    }

    /** an invisible armor stand wearing it, so the trim shows (an item's icon never draws it). y: the helmet's middle */
    private FakeEntity wearing(double x, double y, ItemStack helmet) {
        Location at = pos(x, y).add(forward.clone().multiply(-STAND_OUT)).subtract(0, 1.75 * STAND_SCALE, 0);
        // faces straight out, like the board
        at.setYaw(origin.getYaw());
        at.setPitch(0);
        FakeEntity entity = scene.armorStand(at);
        org.bukkit.entity.ArmorStand stand = (org.bukkit.entity.ArmorStand) entity.bukkit;
        stand.setInvisible(true);
        stand.setMarker(true);
        stand.setBasePlate(false);
        stand.setGravity(false);
        stand.getAttribute(org.bukkit.attribute.Attribute.SCALE).setBaseValue(STAND_SCALE);
        entity.helmet(helmet);
        return entity;
    }

    /** the board's cells go see-through while picking a look (they showed through its backing) */
    private void hideCells() {
        Color clear = argb(0, 0, 0, 0);
        for (int y = 0; y < cells.length; y++) {
            for (int x = 0; x < MAX_COLUMNS; x++) {
                if (clear.equals(cellColors[y][x])) continue;
                cellColors[y][x] = clear;
                cells[y][x].background(clear);
            }
        }
    }

    private void leaveStyle() {
        style = null;
        preview = null;
        sound("minecraft:block.note_block.hat", 0.7f, 0.8f);
        refresh(false);
    }

    private static Material iconOf(String name) {
        Material material = Material.matchMaterial(name);
        return material == null ? Material.PAPER : material;
    }

    /** the item a trim material comes from */
    private static Material materialIcon(String key) {
        return switch (key) {
            case "lapis" -> Material.LAPIS_LAZULI;
            case "amethyst" -> Material.AMETHYST_SHARD;
            case "resin" -> Material.RESIN_BRICK;
            default -> {
                Material ingot = Material.matchMaterial(key + "_ingot");
                yield ingot != null ? ingot : iconOf(key);
            }
        };
    }

    private static String nice(String name) {
        String[] words = name.toLowerCase().split("_");
        StringBuilder out = new StringBuilder();
        for (String word : words) {
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    @Override
    void sneak() {
        if (carry != null) {
            cancelCarry();
            return;
        }
        if (style != null) {
            leaveStyle();
            return;
        }
        Menus.closeUpgrade(player);
        sound("minecraft:block.enchantment_table.use", 0.5f, 0.7f);
    }

    @Override
    void close(boolean leaving) {
        cancelTasks();
        // it was for this item: nothing to dye without the menu
        if (picking && !leaving) player.closeDialog();
        picking = false;
        scene.close(!leaving);
    }

    /** for load tests: what it's doing, and what the crosshair is on */
    String state() {
        String doing = carry != null ? "carry:" + carry.enchantment() + ":" + rotation : selected != null ? "selected:" + selected : "menu";
        return doing + " aim=" + (hover.isEmpty() ? "-" : hover) + String.format(" at=%.2f,%.2f depth=%.1f", hitX, hitY, depth);
    }
}
