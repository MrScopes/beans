package me.mrscopes.beans.menu;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * A menu floating in front of one player, made of fake entities (see {@link FakeScene}): only they
 * see it and the server doesn't track any of it. {@link Menus} ticks every open menu and sends what
 * changed. Main thread only.
 */
abstract class Menu {
    /** how far in front of the eyes the click box sits */
    static final double CATCHER_DISTANCE = 1.3;
    static final Color CLEAR = Color.fromARGB(0, 0, 0, 0);

    final Player player;
    final FakeScene scene;
    /** ticks since it opened */
    int age;

    private final List<Task> tasks = new ArrayList<>();
    /** the click box on their crosshair: every click lands on it (see {@link #catcherOn}) */
    FakeEntity catcher;
    /** ticks (age) of the last click that counted */
    private int lastClick = Integer.MIN_VALUE / 2;

    private record Task(int at, Runnable run) {}

    Menu(Player player) {
        this.player = player;
        this.scene = new FakeScene(player);
    }

    /** every tick, before what changed is sent */
    abstract void tick();

    /** they clicked (either button) */
    abstract void click();

    /** a click: where they look is read fresh (they may have turned since the tick) */
    final void clicked() {
        eyeAge = -1;
        click();
    }

    /** they started sneaking */
    abstract void sneak();

    /**
     * Takes it down and hands out whatever it still owes them. {@code leaving}: they're quitting
     * (nothing is sent to them).
     */
    abstract void close(boolean leaving);

    final void run() {
        age++;
        if (!tasks.isEmpty()) {
            // a task can add tasks: run the due ones from a copy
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
                if (scene.closed()) return;
                task.run.run();
            }
        }
        if (scene.closed()) return;
        tick();
        if (catcher != null) catcher.moveTo(catcherSpot());
        scene.flush();
    }

    /** runs {@code run} in {@code ticks} ticks (0: this tick, after what's running now) */
    final void later(int ticks, Runnable run) {
        tasks.add(new Task(age + Math.max(1, ticks), run));
    }

    final void cancelTasks() {
        tasks.clear();
    }

    /**
     * One click can arrive more than once (both hands, the box and the air), and holding the button
     * repeats every 4 ticks: only a click {@code gap} ticks after the last one counts (every click
     * resets the wait).
     */
    final boolean clickCounts(int gap) {
        int last = lastClick;
        lastClick = age;
        return age - last >= gap;
    }

    // ---------- the click box ----------

    /**
     * An invisible interaction box on their crosshair, moved there every tick: whatever they click
     * lands on it, wherever they look (a click on a fake entity comes back as PlayerUseUnknownEntityEvent).
     */
    final void catcherOn() {
        if (catcher != null) return;
        catcher = scene.interaction(catcherSpot());
        catcher.size(1.2f, 1.2f);
    }

    final void catcherOff() {
        if (catcher == null) return;
        scene.remove(catcher);
        catcher = null;
    }

    private Location catcherSpot() {
        eye();
        return new Location(player.getWorld(), eyeX + lookX * CATCHER_DISTANCE,
                eyeY + lookY * CATCHER_DISTANCE - 0.6, eyeZ + lookZ * CATCHER_DISTANCE);
    }

    // ---------- aiming ----------

    /** their eyes and where they look, worked out once a tick (every button is checked against it) */
    private int eyeAge = -1;
    private double eyeX, eyeY, eyeZ, lookX, lookY, lookZ;

    private void eye() {
        if (eyeAge == age) return;
        eyeAge = age;
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        eyeX = eye.getX();
        eyeY = eye.getY();
        eyeZ = eye.getZ();
        lookX = look.getX();
        lookY = look.getY();
        lookZ = look.getZ();
    }

    /** how close {@code target} is to their crosshair: 1 = dead center */
    final double aim(Location target) {
        eye();
        double toX = target.getX() - eyeX, toY = target.getY() - eyeY, toZ = target.getZ() - eyeZ;
        double length = Math.sqrt(toX * toX + toY * toY + toZ * toZ);
        if (length < 1.0E-6) return -2;
        return (lookX * toX + lookY * toY + lookZ * toZ) / length;
    }

    // ---------- feedback, only to them ----------

    /** the wheel/beacon sounds setting: the least rarity that still plays (99 = nothing at all) */
    private int soundFloor = 0;
    /** how rare the spin or summon going on is, -1 = none (buttons and such) */
    private int soundRank = -1;

    /** reads {@code setting} again; rank is what's going on now (-1 = nothing, just the menu) */
    final void soundsFor(String setting, int rank) {
        soundFloor = (int) SkriptBridge.callNumber("soundFloor", 0, player, setting);
        soundRank = rank;
    }

    final void sound(String sound, float volume, float pitch) {
        if (soundFloor >= 99) return;
        if (soundRank >= 0 && soundRank < soundFloor) return;
        player.playSound(player.getLocation(), sound, SoundCategory.MASTER, volume, pitch);
    }

    final void dust(Location at, Color color, float size, int count, double spread) {
        player.spawnParticle(Particle.DUST, at, count, spread, spread, spread, 0, new Particle.DustOptions(color, size));
    }

    final void particles(Particle particle, Location at, int count, double spread, double speed) {
        player.spawnParticle(particle, at, count, spread, spread, spread, speed);
    }

    final void message(String text) {
        player.sendMessage(Texts.parse(text));
    }

    final void actionBar(String text) {
        player.sendActionBar(Texts.parse(text));
    }

    /**
     * Straight into their inventory, the rest dropped at their feet: for when the script that hands
     * things out isn't loaded (it never should be needed, the scripts close the menus as they unload)
     */
    final void giveDirectly(org.bukkit.inventory.ItemStack item) {
        for (org.bukkit.inventory.ItemStack left : player.getInventory().addItem(item.clone()).values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
    }

    // ---------- directions ----------

    /**
     * The nearest yaw the client can be told: entities spawn with theirs in 256 steps, rounded down. A board
     * laid out along any other yaw has every piece turned up to 1.4 degrees off it, enough for a wide
     * backing to cover the buttons on one side.
     */
    static float snapped(float yaw) {
        return Math.round(yaw / 1.40625f) * 1.40625f;
    }

    /** the way a yaw faces, level */
    static Vector forward(float yaw) {
        double radians = Math.toRadians(yaw);
        return new Vector(-Math.sin(radians), 0, Math.cos(radians));
    }

    /** to the right of someone facing {@code forward} */
    static Vector rightOf(Vector forward) {
        return new Vector(-forward.getZ(), 0, forward.getX());
    }

    static Color argb(int alpha, int red, int green, int blue) {
        return Color.fromARGB(alpha, red, green, blue);
    }
}
