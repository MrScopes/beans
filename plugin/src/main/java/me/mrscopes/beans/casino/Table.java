package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.menu.FakeScene;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A casino table floating in front of one player, made of fake entities ({@link FakeScene}): only
 * they see it, and the server doesn't track, tick or check any of it. Laid out in "table space":
 * x to the right, y up, depth away from the player, from {@link #origin}.
 * <p>
 * Buttons are invisible click boxes over a display; the one they aim at grows a little. The client only
 * clicks things about 3 blocks away and tables stand further off, so while they aim at a button another
 * box waits right in front of them. A click on either comes back as PlayerUseUnknownEntityEvent ({@link CasinoEvents}). Walking off puts it away.
 * Main thread only.
 */
abstract class Table {
    private static final Map<UUID, List<Table>> BY_PLAYER = new HashMap<>();
    /** how much bigger the aimed-at button gets */
    static final float HOVER_GROW = 1.1f;
    static final Color CLEAR = Color.fromARGB(0, 0, 0, 0);

    final Player player;
    final FakeScene scene;
    final Location origin;
    final Vector forward, right;
    private final double maxDistance;
    int age;

    private final Map<String, FakeEntity> entities = new HashMap<>();
    private final Map<Integer, Box> boxes = new LinkedHashMap<>();
    private final List<Task> tasks = new ArrayList<>();
    private int lastClick = Integer.MIN_VALUE / 2;
    private Box hovered;
    /** in front of their crosshair while they aim at a button, null when they don't */
    private FakeEntity catcher;
    private static final double CATCHER_DISTANCE = 1.3, CATCHER_SIZE = 1.2;
    private boolean closed;

    /** a click box: {@code display} is the entity that grows when it's aimed at (null: none) */
    record Box(FakeEntity entity, String key, String action, String display, float scale, double width, double height) {}

    private record Task(int at, Runnable run) {}

    Table(Player player, Location origin, Vector forward, double maxDistance) {
        this.player = player;
        this.scene = new FakeScene(player);
        this.forward = forward.clone().normalize();
        this.right = this.forward.getCrossProduct(new Vector(0, 1, 0));
        Location at = origin.clone();
        // upright and facing straight back at the player
        at.setYaw(yawOf(this.forward) + 180);
        at.setPitch(0);
        this.origin = at;
        this.maxDistance = maxDistance;
        BY_PLAYER.computeIfAbsent(player.getUniqueId(), uuid -> new ArrayList<>()).add(this);
    }

    // ---------- what each table does ----------

    /** a click on one of its boxes */
    abstract void click(String action);

    /** they walked further than its max distance away (or changed worlds): it's already closed */
    abstract void walkedAway();

    /** every tick, before what changed is sent */
    void tick() {}

    /** the box they aim at changed (null: none) */
    void hoverChanged(Box box) {}

    // ---------- running ----------

    static void tickAll() {
        List<Table> all = new ArrayList<>();
        for (List<Table> tables : BY_PLAYER.values()) all.addAll(tables);
        for (Table table : all) table.run();
    }

    static Table byBox(Player player, int entityId) {
        List<Table> tables = BY_PLAYER.get(player.getUniqueId());
        if (tables == null) return null;
        for (Table table : tables) {
            if (table.boxes.containsKey(entityId)) return table;
            if (table.catcher != null && table.catcher.id() == entityId) return table;
        }
        return null;
    }

    private void run() {
        if (closed) return;
        age++;
        if (!player.isOnline()) {
            close(false);
            return;
        }
        if (!tasks.isEmpty()) {
            List<Task> due = new ArrayList<>();
            Iterator<Task> iterator = tasks.iterator();
            while (iterator.hasNext()) {
                Task task = iterator.next();
                if (task.at <= age) {
                    due.add(task);
                    iterator.remove();
                }
            }
            for (Task task : due) {
                if (closed) return;
                task.run.run();
            }
        }
        if (closed) return;
        // walking off: checked every second
        if (age % 20 == 0) {
            Location at = player.getLocation();
            if (at.getWorld() != origin.getWorld() || at.distanceSquared(origin) > maxDistance * maxDistance) {
                close(true);
                walkedAway();
                return;
            }
        }
        tick();
        if (closed) return;
        updateHover();
        updateCatcher();
        scene.flush();
    }

    /** runs {@code run} in {@code ticks} ticks (at least 1) */
    final void later(int ticks, Runnable run) {
        tasks.add(new Task(age + Math.max(1, ticks), run));
    }

    final void cancelTasks() {
        tasks.clear();
    }

    final boolean closed() {
        return closed;
    }

    /** takes it off their screen. {@code send}: false when they're leaving */
    void close(boolean send) {
        if (closed) return;
        closed = true;
        tasks.clear();
        scene.close(send);
        List<Table> tables = BY_PLAYER.get(player.getUniqueId());
        if (tables != null) {
            tables.remove(this);
            if (tables.isEmpty()) BY_PLAYER.remove(player.getUniqueId());
        }
    }

    /** whichever box it landed on, it counts for the button on their crosshair right now */
    final void clicked() {
        if (closed) return;
        Box box = aimedBox();
        if (box == null) return;
        // one click can come in twice (both hands, or the attack and the use)
        int last = lastClick;
        lastClick = age;
        if (age - last < 3) return;
        click(box.action);
        if (!closed) scene.flush();
    }

    final void flush() {
        if (!closed) scene.flush();
    }

    // ---------- placing things ----------

    /** a point in table space; depth: positive is further from the player */
    final Location pos(double x, double y, double depth) {
        Location at = origin.clone();
        at.add(right.getX() * x + forward.getX() * depth, y, right.getZ() * x + forward.getZ() * depth);
        return at;
    }

    final FakeEntity entity(String key) {
        return entities.get(key);
    }

    final boolean has(String key) {
        return entities.containsKey(key);
    }

    /** a text display (made the first time, its text and background changed after that) */
    final FakeEntity text(String key, double x, double y, double depth, String text, float scale, Color background) {
        FakeEntity entity = entities.get(key);
        if (entity == null) {
            entity = scene.text(pos(x, y, depth));
            entity.display().setBillboard(Display.Billboard.FIXED);
            entity.scale(scale);
            entity.baseScale = scale;
            entities.put(key, entity);
        }
        entity.text(text);
        entity.background(background);
        return entity;
    }

    /**
     * A panel of text with a blank line above and below and a space either side of each line,
     * its middle at {@code mid} (text displays grow up from where they are).
     */
    final FakeEntity panel(String key, double x, double mid, double depth, List<String> lines, float scale, Color background) {
        List<String> padded = new ArrayList<>(lines.size() + 2);
        padded.add(" ");
        for (String line : lines) padded.add(" " + line + " ");
        padded.add(" ");
        double height = padded.size() * 0.25 * scale;
        return text(key, x, mid - height / 2, depth, String.join("\n", padded), scale, background);
    }

    /** a flat block, centered on x, its bottom edge at y */
    final FakeEntity block(String key, double x, double y, double depth, double width, double height, Material material) {
        FakeEntity entity = entities.get(key);
        if (entity == null) {
            entity = scene.block(pos(x, y, depth));
            entity.scale((float) width, (float) height, 0.02f);
            entity.translation((float) (-width / 2), 0, -0.01f);
            entities.put(key, entity);
        }
        entity.block(material.createBlockData());
        return entity;
    }

    final FakeEntity itemDisplay(String key, double x, double y, double depth, org.bukkit.inventory.ItemStack item, float scale, Display.Billboard billboard) {
        FakeEntity entity = entities.get(key);
        if (entity == null) {
            entity = scene.item(pos(x, y, depth));
            entity.display().setBillboard(billboard);
            entity.scale(scale);
            entity.baseScale = scale;
            entities.put(key, entity);
        }
        entity.item(item);
        return entity;
    }

    /**
     * An invisible click box, {@code width} wide and deep and {@code height} tall, its bottom at y.
     * It's pushed back by half its depth so its front face sits on what's drawn there.
     * {@code display}: the key of the entity that grows while it's aimed at.
     */
    final void box(String key, double x, double y, double depth, double width, double height, String action, String display) {
        FakeEntity entity = entities.get(key);
        if (entity != null) {
            Box old = boxes.get(entity.id());
            if (old != null && old.action.equals(action) && old.width == width) return;
            if (old != null && old.width != width) {
                // a longer label. its middle moves too, so the front stays where it was
                entity.size((float) width, (float) height);
                entity.moveTo(entity.location().add(forward.clone().multiply((width - old.width) / 2)));
            }
            float scale = display == null || entities.get(display) == null ? 1 : entities.get(display).baseScale;
            Box box = new Box(entity, key, action, display, scale, width, height);
            boxes.put(entity.id(), box);
            if (hovered != null && hovered.entity == entity) hovered = box;
            return;
        }
        entity = scene.interaction(pos(x, y, depth + width / 2));
        entity.size((float) width, (float) height);
        entities.put(key, entity);
        float scale = display == null || entities.get(display) == null ? 1 : entities.get(display).baseScale;
        boxes.put(entity.id(), new Box(entity, key, action, display, scale, width, height));
    }

    /** takes away what's under {@code key} (a box or a display) */
    final void remove(String key) {
        FakeEntity entity = entities.remove(key);
        if (entity == null) return;
        Box box = boxes.remove(entity.id());
        if (box != null && box == hovered) unhover();
        if (hovered != null && key.equals(hovered.display)) hovered = null;
        scene.remove(entity);
    }

    /** moves everything by {@code dy} (they glide if they have a teleport duration) */
    final void shiftAll(double dy) {
        for (FakeEntity entity : entities.values()) {
            Location at = entity.location();
            at.add(0, dy, 0);
            entity.moveTo(at);
        }
        origin.add(0, dy, 0);
    }

    /** grows or shrinks to {@code scale} over 2 ticks */
    static void scaleTo(FakeEntity entity, float scale, int ticks) {
        entity.glide(ticks);
        entity.scale(scale);
    }

    // ---------- hover ----------

    private void updateHover() {
        Box aimed = aimedBox();
        if (aimed == hovered) return;
        unhover();
        hovered = aimed;
        if (aimed != null) {
            FakeEntity display = aimed.display == null ? null : entities.get(aimed.display);
            if (display != null) {
                scaleTo(display, display.baseScale * HOVER_GROW, 2);
                Casino.sound(player, "minecraft:ui.button.click", 0.15f, 2);
            }
        }
        hoverChanged(aimed);
    }

    private void unhover() {
        if (hovered == null) return;
        FakeEntity display = hovered.display == null ? null : entities.get(hovered.display);
        if (display != null) scaleTo(display, display.baseScale, 2);
        hovered = null;
    }

    final Box hovered() {
        return hovered;
    }

    private void updateCatcher() {
        if (hovered == null) {
            if (catcher != null) scene.remove(catcher);
            catcher = null;
            return;
        }
        Location spot = player.getEyeLocation();
        spot.add(spot.getDirection().multiply(CATCHER_DISTANCE)).subtract(0, CATCHER_SIZE / 2, 0);
        spot.setYaw(0);
        spot.setPitch(0);
        if (catcher == null) {
            catcher = scene.interaction(spot);
            catcher.size((float) CATCHER_SIZE, (float) CATCHER_SIZE);
        } else {
            catcher.moveTo(spot);
        }
    }

    /**
     * The closest button on their crosshair within 8 blocks: where they look crosses its front, which is
     * exactly what's drawn (the click box itself doesn't turn with the table, its corners stick out).
     */
    private Box aimedBox() {
        if (boxes.isEmpty()) return null;
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        double facing = look.dot(forward);
        // from behind or along it
        if (facing < 0.05) return null;
        Box best = null;
        double bestDistance = 8, bestOff = 0;
        for (Box box : boxes.values()) {
            double toX = box.entity.posX() - eye.getX(), toZ = box.entity.posZ() - eye.getZ();
            double distance = (toX * forward.getX() + toZ * forward.getZ() - box.width / 2) / facing;
            if (distance < 0 || distance > 8) continue;
            double y = eye.getY() + look.getY() * distance - box.entity.posY();
            if (y < 0 || y > box.height) continue;
            double off = Math.abs((look.getX() * distance - toX) * right.getX() + (look.getZ() * distance - toZ) * right.getZ());
            if (off > box.width / 2) continue;
            // side by side and touching: the one whose middle is nearer
            boolean level = best != null && Math.abs(distance - bestDistance) < 0.01;
            if (level ? off < bestOff : distance < bestDistance) {
                best = box;
                bestDistance = distance;
                bestOff = off;
            }
        }
        // not through a wall
        if (best != null && eye.getWorld().rayTraceBlocks(eye, look, bestDistance, org.bukkit.FluidCollisionMode.NEVER, true) != null) return null;
        return best;
    }

    /** how wide a button with this label is drawn, for its click box */
    static double labelWidth(String label, float scale) {
        int pixels = 1;
        boolean bold = false;
        for (int i = 0; i < label.length(); i++) {
            char letter = label.charAt(i);
            if (letter == '&' && i + 1 < label.length()) {
                char code = label.charAt(++i);
                if (code == 'l') bold = true;
                else if ("0123456789abcdefr".indexOf(code) >= 0) bold = false;
                continue;
            }
            int width = switch (letter) {
                case 'i', '.', ',', '!', ':', ';', '\'', '|' -> 2;
                case 'l' -> 3;
                case ' ', 't', 'I', '[', ']' -> 4;
                case 'f', 'k', '(', ')' -> 5;
                default -> 6;
            };
            pixels += bold ? width + 1 : width;
        }
        // never too small to hit
        return Math.max(0.5, pixels * 0.025 * scale);
    }

    // ---------- finding room ----------

    /** the yaw a level direction faces */
    static float yawOf(Vector forward) {
        return (float) Math.toDegrees(Math.atan2(-forward.getX(), forward.getZ()));
    }

    /** the way a yaw faces, level */
    static Vector forward(double yaw) {
        double radians = Math.toRadians(yaw);
        return new Vector(-Math.sin(radians), 0, Math.cos(radians));
    }

    /** their yaw snapped to the nearest compass direction (so click boxes line up with what's drawn) */
    static Vector snappedForward(Player player) {
        return forward(Math.round(player.getLocation().getYaw() / 90.0) * 90.0);
    }

    /**
     * A spot for a table in front of them: tries each distance, raising the table up to 1.5 blocks,
     * and needs the table's box (x, y, depth up to {@code d2}) and the space in front of it clear.
     * Null if there's no room anywhere. {@code height}: the table's middle relative to their eyes.
     */
    static Location findOrigin(Player player, Vector forward, double[] distances, double height,
                               double x1, double x2, double y1, double y2, double d2) {
        Vector right = forward.getCrossProduct(new Vector(0, 1, 0));
        Location eye = player.getEyeLocation();
        for (double distance : distances) {
            for (double raise = 0; raise <= 1.5 + 1.0E-9; raise += 0.3) {
                Location origin = eye.clone().add(forward.clone().multiply(distance)).add(0, height + raise, 0);
                if (areaClear(origin, forward, right, x1, x2, y1, y2, 1 - distance, d2)) return origin;
            }
        }
        return null;
    }

    private static boolean areaClear(Location origin, Vector forward, Vector right, double x1, double x2, double y1, double y2, double d1, double d2) {
        for (double x = x1; x <= x2 + 1.0E-9; x += 0.4) {
            for (double y = y1; y <= y2 + 1.0E-9; y += 0.4) {
                for (double d = d1; d <= d2 + 1.0E-9; d += 0.4) {
                    double px = origin.getX() + right.getX() * x + forward.getX() * d;
                    double py = origin.getY() + y;
                    double pz = origin.getZ() + right.getZ() * x + forward.getZ() * d;
                    if (origin.getWorld().getBlockAt((int) Math.floor(px), (int) Math.floor(py), (int) Math.floor(pz)).getType().isSolid()) return false;
                }
            }
        }
        return true;
    }

    static Color rgb(int red, int green, int blue, int alpha) {
        return Color.fromARGB(alpha, red, green, blue);
    }
}
