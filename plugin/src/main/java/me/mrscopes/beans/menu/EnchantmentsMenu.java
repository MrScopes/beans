package me.mrscopes.beans.menu;

import me.mrscopes.beans.enchantments.Books;
import me.mrscopes.beans.enchantments.Enchants;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every enchantment (/enchantments), floating in front of the player. Left: a tab per type and all of
 * its enchants by tier. Right: the one they look at (or clicked), one level at a time, with the
 * whole height of the panel for its text. Scrolling changes the level.
 * <p>
 * An enchantment voucher opens the same thing with only what it can give and a button to take it;
 * leaving without taking one gives the voucher back. What it lists and says comes from
 * enchantments/menu.sk.
 */
final class EnchantmentsMenu extends Menu {
    static final List<String> TYPES = List.of("pickaxe", "sword", "armor", "bow");
    private static final List<String> TIERS = List.of("ultimate", "legendary", "common");

    private static final double LEAVE = 4;
    private static final double LIFT = 0.15;
    /** layout numbers are in panel units, this many blocks each */
    private static final double SIZE = 0.36;
    private static final double HALF = 2.45, TOP = 1.3, BOTTOM = -1.9;

    /** the enchants' side */
    private static final double LIST_LEFT = -2.33, LIST_WIDTH = 2.36, LIST_TOP = 0.88, LIST_BOTTOM = -1.8;
    private static final double HEADER = 0.2, SECTION_GAP = 0.05;
    /** the text's side */
    private static final double TEXT_LEFT = 0.22, TEXT_WIDTH = 2.1, TEXT_BOTTOM = -1.47;
    private static final double LEVELS_Y = 0.42, LEVEL_HEIGHT = 0.3;
    /** the text's size: the biggest that fits */
    private static final double[] TEXT_SCALES = {0.6, 0.57, 0.54, 0.51, 0.48, 0.45, 0.42, 0.39, 0.36, 0.33, 0.3, 0.27, 0.24, 0.21};
    /** blocks per pixel of text at scale 1, and per line */
    private static final double PIXEL = 0.025, LINE = 0.25;

    private static final Color BUTTON = argb(255, 30, 30, 44);
    private static final Color HOVER = argb(255, 70, 70, 110);
    private static final Color PICKED = argb(255, 100, 62, 175);
    private static final Color CHOOSE = argb(255, 20, 80, 40);
    private static final Color CHOOSE_HOVER = argb(255, 34, 125, 62);

    /** y is its bottom */
    private record Button(String id, double x, double y, double width, double height, FakeEntity back, Color color, Color hover, Color picked) {}

    private Location origin, openedAt;
    private Vector right, forward;

    private final Map<String, Button> buttons = new LinkedHashMap<>();
    /** the tabs and enchants, made again when the type changes */
    private final List<FakeEntity> listParts = new ArrayList<>();
    private final Map<String, FakeEntity> headers = new LinkedHashMap<>();
    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private final Map<String, Double> headerSpot = new LinkedHashMap<>();
    /** the texts already asked for, by "enchant:level": sweeping over the icons asks for a lot of them */
    private final Map<String, List<Component>> texts = new HashMap<>();
    private final List<FakeEntity> levelParts = new ArrayList<>();
    private int levelButtons;
    private FakeEntity name, about, body;

    private String type;
    /** clicked, "" when the type has nothing to show */
    private String selected = "";
    private final Map<String, String> selectedOf = new LinkedHashMap<>();
    /** the level they're looking at: stays when they go to another enchant (as far as that one goes) */
    private int level = 1;
    private String hover = "";
    private String painted = "", drawn = "";
    private double hitX, hitY;
    private boolean hit;
    private int enchants;
    /** a voucher is being used, and it hasn't given anything yet */
    private boolean choosing;

    private EnchantmentsMenu(Player player, String type) {
        super(player);
        this.type = type;
    }

    static boolean choosing(Player player) {
        return !SkriptBridge.callText("enchantmentMenuChoosing", player).isEmpty();
    }

    static EnchantmentsMenu open(Player player, String type) {
        String held = Books.typeOf(player.getInventory().getItemInMainHand());
        EnchantmentsMenu menu = new EnchantmentsMenu(player, TYPES.contains(type) ? type : held != null ? held : TYPES.getFirst());
        menu.build();
        return menu;
    }

    boolean isChoosing() {
        return choosing;
    }

    // ---------- layout ----------

    private Location pos(double x, double y) {
        return origin.clone().add(right.clone().multiply(x * SIZE)).add(0, y * SIZE, 0);
    }

    private void build() {
        Location eye = player.getEyeLocation();
        float yaw = snapped(player.getLocation().getYaw());
        forward = forward(yaw);
        right = rightOf(forward);
        // close and small, so it all fits on screen. only the panel's own spot has to be clear
        double away = 0.8;
        for (double distance : new double[]{1, 0.9}) {
            Location attempt = eye.clone().add(forward.clone().multiply(distance)).add(0, LIFT, 0);
            if (Menus.areaClear(attempt, forward, right, -HALF * SIZE, HALF * SIZE, BOTTOM * SIZE, TOP * SIZE, -0.6, 0.3)) {
                away = distance;
                break;
            }
        }
        origin = eye.clone().add(forward.clone().multiply(away)).add(0, LIFT, 0);
        origin.setYaw(yaw + 180);
        origin.setPitch(0);
        openedAt = player.getLocation();

        catcherOn();
        rect(0, BOTTOM - 0.04, HALF * 2 + 0.08, TOP - BOTTOM + 0.08, argb(255, 150, 90, 255), 0.09);
        rect(0, BOTTOM, HALF * 2, TOP - BOTTOM, argb(255, 14, 14, 22), 0.07);
        rect(0.125, BOTTOM + 0.12, 0.012, TOP - BOTTOM - 0.24, argb(255, 44, 44, 64), 0.05);
        name = text(TEXT_LEFT, 0, " ", 0.44, CLEAR);
        about = text(TEXT_LEFT, 0, " ", 0.3, CLEAR);
        body = text(TEXT_LEFT, 0, " ", TEXT_SCALES[0], CLEAR);
        for (FakeEntity entity : new FakeEntity[]{name, about, body}) {
            entity.alignLeft();
            entity.lineWidth(2000);
        }

        String label = SkriptBridge.callText("enchantmentMenuChoosing", player);
        choosing = !label.isEmpty();
        // a max voucher: what they'd get, whichever enchant they look at
        if (choosing && String.valueOf(SkriptBridge.get("choosing custom enchantment::" + SkriptBridge.key(player))).endsWith("max")) level = Integer.MAX_VALUE;
        double middle = TEXT_LEFT + TEXT_WIDTH / 2;
        if (choosing) button("choose", middle, -1.8, TEXT_WIDTH, 0.28, label, 0.42, CHOOSE, CHOOSE_HOVER, CHOOSE, null);
        else button("website", middle, -1.8, TEXT_WIDTH, 0.28, "&dWebsite", 0.42, BUTTON, HOVER, BUTTON, null);
        drawList();
        aimPanel();
        hover = target();
        drawText();
        paint();
        soundsFor("none", -1);
        sound("minecraft:block.enchantment_table.use", 0.7f, 1.3f);
        clickCounts(6);
    }

    private FakeEntity text(double x, double y, String text, double scale, Color background) {
        FakeEntity entity = scene.text(pos(x, y));
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(text);
        entity.background(background);
        entity.scale((float) (scale * SIZE));
        entity.lineWidth(400);
        return entity;
    }

    private FakeEntity item(double x, double y, ItemStack item, double scale) {
        // a hair in front, so the backing never hides it
        FakeEntity entity = scene.item(pos(x, y).add(forward.clone().multiply(-0.005)));
        entity.item(item);
        // these are their 3D held model anywhere but in an inventory, way off the middle of their spot
        if (item.getType() == Material.TRIDENT || item.getType() == Material.SPYGLASS) {
            ((ItemDisplay) entity.bukkit).setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GUI);
        }
        entity.display().setBillboard(Display.Billboard.FIXED);
        // flat, so blocks don't stick out of the panel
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

    /** parts: what it's removed with, null when it always stays */
    private void button(String id, double x, double y, double width, double height, String label, double scale,
                        Color color, Color hover, Color picked, List<FakeEntity> parts) {
        FakeEntity back = rect(x, y, width, height, color, 0.02);
        buttons.put(id, new Button(id, x, y, width, height, back, color, hover, picked));
        FakeEntity text = label == null ? null : text(x, y + (height - LINE * scale) / 2, label, scale, CLEAR);
        if (parts == null) return;
        parts.add(back);
        if (text != null) parts.add(text);
    }

    // ---------- the left side ----------

    /** the tabs, and every enchant of the type under its tier, as big as fits */
    private void drawList() {
        if (enchants != Enchants.version()) texts.clear();
        enchants = Enchants.version();
        for (FakeEntity entity : listParts) scene.remove(entity);
        listParts.clear();
        headers.clear();
        counts.clear();
        buttons.keySet().removeIf(id -> id.startsWith("enchant:") || id.startsWith("type:"));

        double tab = (LIST_WIDTH - 0.04 * 3) / 4;
        for (int i = 0; i < 4; i++) {
            String each = TYPES.get(i);
            button("type:" + each, LIST_LEFT + tab / 2 + i * (tab + 0.04), 0.96, tab, 0.24,
                    Books.typeSprite(each) + " " + Books.toolName(each), 0.29, BUTTON, HOVER, PICKED, listParts);
        }

        Map<String, List<String>> tiers = new LinkedHashMap<>();
        for (String tier : TIERS) {
            List<String> ids = new ArrayList<>();
            for (Object id : SkriptBridge.callValues("enchantmentMenuList", player, type, tier)) ids.add(String.valueOf(id));
            if (!ids.isEmpty()) tiers.put(tier, ids);
        }

        int columns = 7;
        while (columns < 24 && height(tiers, columns) > LIST_TOP - LIST_BOTTOM) columns++;
        double step = LIST_WIDTH / columns, box = step * 0.9;
        double y = LIST_TOP;
        String first = "";
        boolean kept = false;
        selected = selectedOf.getOrDefault(type, selected);
        for (Map.Entry<String, List<String>> tier : tiers.entrySet()) {
            FakeEntity header = text(LIST_LEFT, 0, " ", 0.31, CLEAR);
            header.alignLeft();
            header.lineWidth(2000);
            listParts.add(header);
            headers.put(tier.getKey(), header);
            counts.put(tier.getKey(), tier.getValue().size());
            y -= HEADER;
            headerSpot.put(tier.getKey(), y + 0.05);
            Color back = switch (tier.getKey()) {
                case "ultimate" -> argb(255, 66, 24, 30);
                case "legendary" -> argb(255, 62, 45, 16);
                default -> argb(255, 36, 36, 54);
            };
            for (int i = 0; i < tier.getValue().size(); i++) {
                String id = tier.getValue().get(i);
                if (first.isEmpty()) first = id;
                kept |= id.equals(selected);
                double x = LIST_LEFT + step * (i % columns + 0.5);
                double bottom = y - step * (i / columns + 1) + (step - box) / 2;
                TextColor own = Books.color(id);
                button("enchant:" + id, x, bottom, box, box, null, 0, back, shade(back, own, 0.35), shade(back, own, 0.75), listParts);
                listParts.add(item(x, bottom + box / 2, Books.icon(id), box * 0.72));
            }
            y -= Math.ceil((double) tier.getValue().size() / columns) * step + SECTION_GAP;
        }
        if (!kept) selected = first;
        drawHeaders();
        drawn = "";
        painted = "";
    }

    private static double height(Map<String, List<String>> tiers, int columns) {
        double height = 0;
        for (List<String> ids : tiers.values()) height += HEADER + Math.ceil((double) ids.size() / columns) * LIST_WIDTH / columns + SECTION_GAP;
        return height - SECTION_GAP;
    }

    private void drawHeaders() {
        for (Map.Entry<String, FakeEntity> header : headers.entrySet()) {
            String label = SkriptBridge.callText("enchantmentMenuSection", player, type, header.getKey(), (long) counts.get(header.getKey()));
            place(header.getValue(), List.of(Books.component(label)), LIST_WIDTH, headerSpot.get(header.getKey()), 0.31);
        }
    }

    /** from {@code from} towards the enchant's own color */
    private static Color shade(Color from, TextColor to, double by) {
        return argb(255, (int) (from.getRed() + (to.red() - from.getRed()) * by),
                (int) (from.getGreen() + (to.green() - from.getGreen()) * by),
                (int) (from.getBlue() + (to.blue() - from.getBlue()) * by));
    }

    // ---------- the right side ----------

    /** the enchant on the right: the one they look at, else the clicked one */
    private String shown() {
        return hover.startsWith("enchant:") ? hover.substring(8) : selected;
    }

    private int shownLevel(String enchantment) {
        return (int) Math.max(1, Math.min(level, Books.maxLevel(enchantment)));
    }

    /** redraws only when it's about something else ({@code drawn} is emptied to force it) */
    private void drawText() {
        String enchantment = shown();
        int at = enchantment.isEmpty() ? 1 : shownLevel(enchantment);
        String now = enchantment + ":" + at;
        if (now.equals(drawn)) return;
        drawn = now;
        drawAbout();
        if (enchantment.isEmpty()) {
            drawLevels(0);
            body.text(" ");
            return;
        }
        int max = (int) Books.maxLevel(enchantment);
        drawLevels(max > 1 ? max : 0);
        double top = max > 1 ? LEVELS_Y - 0.08 : LEVELS_Y + LEVEL_HEIGHT;
        // sized for the last level too, so the text doesn't change size from level to level
        double scale = Math.min(fitting(enchantment, at, top), fitting(enchantment, max, top));
        Wrapped text = Wrapped.of(textOf(enchantment, at), TEXT_WIDTH / (PIXEL * scale));
        put(body, text, top - text.rows() * LINE * scale, scale);
    }

    private List<Component> textOf(String enchantment, int level) {
        return texts.computeIfAbsent(enchantment + ":" + level, key -> {
            List<Component> made = new ArrayList<>();
            for (Object line : SkriptBridge.callValues("enchantmentMenuText", player, enchantment, (long) level)) made.add(Books.component(line));
            return made;
        });
    }

    /** the biggest size this level's text fits under {@code top} at */
    private double fitting(String enchantment, int level, double top) {
        for (double scale : TEXT_SCALES) {
            if (top - Wrapped.of(textOf(enchantment, level), TEXT_WIDTH / (PIXEL * scale)).rows() * LINE * scale >= TEXT_BOTTOM) return scale;
        }
        return TEXT_SCALES[TEXT_SCALES.length - 1];
    }

    /** the name and the line under it (an ultimate's says who has it and for how long) */
    private void drawAbout() {
        String enchantment = shown();
        if (enchantment.isEmpty()) {
            place(name, List.of(Books.component("&7Nothing here yet")), TEXT_WIDTH, 1.0, 0.5);
            about.text(" ");
            return;
        }
        place(name, List.of(Books.component(SkriptBridge.callText("enchantmentMenuName", enchantment))), TEXT_WIDTH, 1.0, 0.64);
        place(about, List.of(Books.component(SkriptBridge.callText("enchantmentMenuAbout", enchantment))), TEXT_WIDTH, 0.81, 0.4);
    }

    /** one line starting at the entity's left edge, smaller if it's too wide */
    private void place(FakeEntity entity, List<Component> line, double width, double y, double scale) {
        Wrapped text = Wrapped.of(line, Double.MAX_VALUE);
        put(entity, text, y, Math.min(scale, width / Math.max(1, text.width() * PIXEL)));
    }

    /**
     * Puts text with its left edge on the entity's spot and its bottom at y. The entity never moves: the
     * shift goes with the text, so both change in the same frame.
     */
    private void put(FakeEntity entity, Wrapped text, double y, double scale) {
        entity.text(text.text());
        entity.scale((float) (scale * SIZE));
        entity.translation((float) (text.width() / 2 * PIXEL * scale * SIZE), (float) (y * SIZE), 0);
    }

    /** a button per level (0: none) */
    private void drawLevels(int max) {
        if (max == levelButtons) return;
        levelButtons = max;
        for (FakeEntity entity : levelParts) scene.remove(entity);
        levelParts.clear();
        buttons.keySet().removeIf(id -> id.startsWith("level:"));
        double step = (TEXT_WIDTH + 0.025) / Math.max(1, max);
        for (int i = 1; i <= max; i++) {
            button("level:" + i, TEXT_LEFT + step * (i - 0.5) - 0.0125, LEVELS_Y, step - 0.025, LEVEL_HEIGHT,
                    "&f" + SkriptBridge.callText("romanNumeral", (long) i), max > 6 ? 0.37 : 0.48, BUTTON, HOVER, PICKED, levelParts);
        }
        painted = "";
    }

    /** the buttons' colors: what they look at and what's picked */
    private void paint() {
        String enchantment = shown();
        int at = enchantment.isEmpty() ? 0 : shownLevel(enchantment);
        String now = hover + "|" + selected + "|" + type + "|" + at;
        if (now.equals(painted)) return;
        painted = now;
        for (Button button : buttons.values()) {
            boolean picked = button.id.equals("enchant:" + selected) || button.id.equals("type:" + type) || button.id.equals("level:" + at);
            button.back.background(picked ? button.picked : button.id.equals(hover) ? button.hover : button.color);
        }
    }

    // ---------- aiming ----------

    /** where the crosshair meets the panel (panel coordinates) */
    private void aimPanel() {
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        double facing = look.dot(forward);
        hit = facing > 0.2;
        if (!hit) return;
        double distance = origin.toVector().subtract(eye.toVector()).dot(forward) / facing;
        Vector at = eye.toVector().add(look.multiply(distance)).subtract(origin.toVector());
        hitX = at.dot(right) / SIZE;
        hitY = at.getY() / SIZE;
    }

    private String target() {
        if (!hit) return "";
        for (Button button : buttons.values()) {
            if (Math.abs(hitX - button.x) <= button.width / 2 && hitY >= button.y && hitY <= button.y + button.height) return button.id;
        }
        return "";
    }

    @Override
    void tick() {
        if (player.isDead() || !player.getWorld().equals(openedAt.getWorld()) || player.getLocation().distanceSquared(openedAt) > LEAVE * LEAVE) {
            Menus.closeEnchantments(player, true);
            return;
        }
        if (enchants != Enchants.version()) drawList();
        else if (age % 20 == 0) {
            // ultimates change hands, and how long one has been held keeps counting
            drawHeaders();
            drawAbout();
        }
        aimPanel();
        String now = target();
        if (!now.equals(hover)) {
            hover = now;
            if (!now.isEmpty()) sound("minecraft:ui.button.click", 0.12f, 2);
            // looking at a level is enough to see it
            if (now.startsWith("level:")) level = Integer.parseInt(now.substring(6));
        }
        drawText();
        paint();
    }

    // ---------- clicks ----------

    @Override
    void click() {
        if (!clickCounts(4)) return;
        aimPanel();
        String id = target();
        if (id.startsWith("type:")) {
            show(id.substring(5));
        } else if (id.startsWith("enchant:")) {
            selected = id.substring(8);
            selectedOf.put(type, selected);
            sound("minecraft:block.note_block.hat", 0.7f, 1.5f);
        } else if (id.equals("website")) {
            sound("minecraft:ui.button.click", 0.5f, 1.2f);
            SkriptBridge.call("enchantmentMenuWebsite", player);
        } else if (id.equals("choose") && choosing && !selected.isEmpty()) {
            if (!Boolean.TRUE.equals(SkriptBridge.callValue("enchantmentMenuPick", player, selected))) return;
            choosing = false;
            // the rest of this click would use the next voucher in their hand
            Menus.swallowClicks(player);
            sound("minecraft:entity.player.levelup", 0.6f, 1.4f);
            Menus.closeEnchantments(player, true);
        }
    }

    void show(String tab) {
        if (!TYPES.contains(tab) || tab.equals(type)) return;
        type = tab;
        sound("minecraft:ui.button.click", 0.5f, 1.2f);
        drawList();
    }

    /** the level, one up or down */
    void scroll(int direction) {
        String enchantment = shown();
        if (enchantment.isEmpty()) return;
        int next = (int) Math.max(1, Math.min(shownLevel(enchantment) + direction, Books.maxLevel(enchantment)));
        if (next == shownLevel(enchantment)) return;
        level = next;
        sound("minecraft:ui.button.click", 0.25f, 1.6f);
    }

    @Override
    void sneak() {
        Menus.closeEnchantments(player, true);
    }

    @Override
    void close(boolean leaving) {
        cancelTasks();
        scene.close(!leaving);
    }

    String state() {
        return (choosing ? "choosing " : "") + type + " " + selected + " " + level;
    }
}
