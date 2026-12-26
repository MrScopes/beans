package me.mrscopes.beans.enchantments;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What the big ultimates (indra's arrow, ultra big ball rasenshuriken) are made of: scenes that run every tick until
 * they're over and always clean up after themselves, and the block displays in them. None of those are saved, so a
 * crash leaves nothing. Main thread only.
 */
public final class Scenes {
    interface Scene {
        /** true once it's over */
        boolean tick();

        void remove();
    }

    private static Plugin plugin;
    private static final List<Scene> RUNNING = new ArrayList<>();

    private Scenes() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Dunk.Safe(), owner);
        Bukkit.getScheduler().runTaskTimer(owner, () -> {
            for (Scene scene : List.copyOf(RUNNING)) {
                boolean over = true;
                try {
                    over = scene.tick();
                } finally {
                    if (over) {
                        scene.remove();
                        RUNNING.remove(scene);
                    }
                }
            }
        }, 1, 1);
    }

    public static void disable() {
        RUNNING.forEach(Scene::remove);
        RUNNING.clear();
    }

    static void add(Scene scene) {
        RUNNING.add(scene);
    }

    static List<Scene> running() {
        return RUNNING;
    }

    static void later(Runnable run, int ticks) {
        Bukkit.getScheduler().runTaskLater(plugin, run, ticks);
    }

    // ---------- displays ----------

    static BlockDisplay display(Location at, Material material, Transformation shown, boolean light) {
        return at.getWorld().spawn(at, BlockDisplay.class, made -> {
            made.setPersistent(false);
            made.setBlock(material.createBlockData());
            made.setViewRange(4);
            made.setTransformation(shown);
            if (light) made.setBrightness(new Display.Brightness(15, 15));
        });
    }

    /** a block as it is right now, to throw around */
    static BlockDisplay loose(Block block) {
        return block.getWorld().spawn(block.getLocation().add(0.5, 0.5, 0.5), BlockDisplay.class, made -> {
            made.setPersistent(false);
            made.setBlock(block.getBlockData());
            made.setViewRange(4);
            made.setTransformation(box(new Vector3f(), new Quaternionf(), new Vector3f(1)));
        });
    }

    /** a flat piece in any color, only seen from its front: the background of a text display with only a space in it */
    static TextDisplay sheet(Location at, Color color, Transformation shown) {
        return at.getWorld().spawn(at, TextDisplay.class, made -> {
            made.setPersistent(false);
            made.text(Component.text(" "));
            made.setBackgroundColor(color);
            made.setViewRange(4);
            made.setBrightness(new Display.Brightness(15, 15));
            made.setTransformation(shown);
        });
    }

    /** a sheet with its middle there. it's 0.125 by 0.25 blocks, from 0.05 left of where it is and up from there */
    static Transformation flat(Vector3f middle, Quaternionf turned, float wide, float high) {
        Vector3f size = new Vector3f(wide / 0.125f, high / 0.25f, 1);
        return new Transformation(new Vector3f(middle).sub(turned.transform(new Vector3f(0.0125f * size.x, 0.125f * size.y, 0))), new Quaternionf(turned), size, new Quaternionf());
    }

    /** a box with its middle there (a block display is drawn from its corner) */
    static Transformation box(Vector3f middle, Quaternionf turned, Vector3f size) {
        return new Transformation(turned.transform(new Vector3f(size).mul(-0.5f)).add(middle), new Quaternionf(turned), new Vector3f(size), new Quaternionf());
    }

    /** a bar from one point to another */
    static Transformation bar(Vector3f from, Vector3f to, float wide, float thick) {
        Vector3f way = new Vector3f(to).sub(from);
        float length = Math.max(0.01f, way.length());
        return box(new Vector3f(from).add(to).mul(0.5f), along(way), new Vector3f(wide, thick, length));
    }

    static Quaternionf along(Vector3f way) {
        if (way.lengthSquared() < 1e-6f) return new Quaternionf();
        return new Quaternionf().rotateY((float) Math.atan2(way.x, way.z)).rotateX((float) -Math.atan2(way.y, Math.hypot(way.x, way.z)));
    }

    static void glide(Display display, Transformation to, int ticks) {
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(ticks);
        display.setTransformation(to);
    }

    /** shrinks into a point */
    static void vanish(BlockDisplay display, int ticks) {
        Transformation now = display.getTransformation();
        Vector3f middle = now.getLeftRotation().transform(new Vector3f(now.getScale()).mul(0.5f)).add(now.getTranslation());
        glide(display, new Transformation(middle, now.getLeftRotation(), new Vector3f(0.001f), new Quaternionf()), ticks);
    }

    static void removeLater(List<? extends Entity> entities, int ticks) {
        if (!plugin.isEnabled()) entities.forEach(Entity::remove);
        else later(() -> entities.forEach(Entity::remove), ticks);
    }

    /** a jagged line that's gone again after a few ticks */
    static void bolt(Location from, Location to, float thick, Material material, Color glow, int ticks) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Vector3f end = to.toVector().subtract(from.toVector()).toVector3f(), last = new Vector3f();
        Location at = from.clone();
        at.setYaw(0);
        at.setPitch(0);
        int pieces = Math.clamp(Math.round(end.length() / 0.8f), 2, 8);
        float off = Math.min(0.6f, end.length() * 0.14f);
        List<BlockDisplay> made = new ArrayList<>(pieces);
        for (int i = 1; i <= pieces; i++) {
            Vector3f next = new Vector3f(end).mul(i / (float) pieces);
            if (i < pieces) next.add(random.nextFloat(-off, off), random.nextFloat(-off, off), random.nextFloat(-off, off));
            float wide = thick * (1 - 0.7f * i / pieces);
            BlockDisplay piece = display(at, material, bar(last, next, wide, wide), true);
            piece.setGlowing(true);
            piece.setGlowColorOverride(glow);
            made.add(piece);
            last = next;
        }
        removeLater(made, ticks);
    }

    static Plugin plugin() {
        return plugin;
    }

    static void sound(String sound, double volume, double pitch, Location at, Entity owner) {
        EnchantSounds.playAll("combat", sound, volume, pitch, at, owner instanceof Player player ? player : null);
    }

    /** the ground around a blast thrown up. only copies of it: nothing's broken */
    static final class Rubble {
        private static final int GONE = 21;
        private final List<BlockDisplay> rocks = new ArrayList<>();
        private final List<Vector3f> ways = new ArrayList<>();

        Rubble(Location at, double radius) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < 26; i++) {
                double angle = random.nextDouble(Math.PI * 2), out = radius * Math.sqrt(random.nextDouble()) * 0.8;
                Block ground = at.getWorld().getBlockAt(at.clone().add(Math.cos(angle) * out, 0.5, Math.sin(angle) * out));
                for (int down = 0; down < 4 && !ground.getType().isOccluding(); down++) ground = ground.getRelative(0, -1, 0);
                if (!ground.getType().isOccluding()) continue;
                rocks.add(display(ground.getLocation().add(0.5, 0.6, 0.5), ground.getType(), box(new Vector3f(), new Quaternionf(), new Vector3f(random.nextFloat(0.35f, 0.9f))), false));
                ways.add(new Vector3f((float) Math.cos(angle) * random.nextFloat(1, 3), random.nextFloat(2, 6), (float) Math.sin(angle) * random.nextFloat(1, 3)));
            }
        }

        /** age: ticks since it was made. up and over, then down into the ground */
        void tick(int age) {
            if (age == GONE) remove();
            if (age != 2 && age != 11) return;
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < rocks.size(); i++) {
                Vector3f way = ways.get(i), size = rocks.get(i).getTransformation().getScale();
                Quaternionf turned = new Quaternionf().rotateXYZ(random.nextFloat(3), random.nextFloat(3), random.nextFloat(3));
                if (age == 2) glide(rocks.get(i), box(way, turned, size), 9);
                else glide(rocks.get(i), box(new Vector3f(way.x * 1.7f, -0.8f, way.z * 1.7f), turned, new Vector3f(size).mul(0.6f)), 9);
            }
        }

        void remove() {
            rocks.forEach(Entity::remove);
        }
    }
}
