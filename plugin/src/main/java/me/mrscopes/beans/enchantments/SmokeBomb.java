package me.mrscopes.beans.enchantments;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.object.ObjectContents;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The smoke bomb's cloud: a dome of puffs that stays exactly as wide as where it works. The puffs are the game's own
 * campfire smoke, but on displays, so they don't float off. Only looks. Main thread only.
 */
final class SmokeBomb {
    /** the full puffs of the smoke's 12 pictures. the ones after them fall apart */
    private static final int FIRST = 2, FULL = 5, LAST = 11;
    /** ticks: to get out, for one drift, to fall apart, and for all of them to start on that */
    private static final int OUT = 6, DRIFT = 30, APART = 10, THIN = 12;

    private SmokeBomb() {}

    /** at: on the ground in its middle */
    static boolean start(Location at, double radius, int ticks) {
        add(new Cloud(at, radius, Math.max(ticks, 40)));
        return true;
    }

    private static Component picture(int frame, TextColor shade) {
        return Component.object(ObjectContents.sprite(Key.key("particles"), Key.key("big_smoke_" + frame))).color(shade);
    }

    private static final class Puff {
        final TextDisplay display;
        final Location spot;
        final TextColor shade;
        final double size;
        float turned;
        int frame;

        Puff(Location from, Location spot, TextColor shade, double size, float turned, int frame) {
            this.spot = spot;
            this.shade = shade;
            this.size = size;
            this.turned = turned;
            this.frame = frame;
            display = from.getWorld().spawn(from, TextDisplay.class, made -> {
                made.setPersistent(false);
                made.setBillboard(Display.Billboard.CENTER);
                made.setBackgroundColor(Color.fromARGB(0));
                made.setViewRange(4);
                made.setTeleportDuration(OUT);
                made.text(picture(frame, shade));
                made.setTransformation(shown(0.2f));
            });
        }

        /** a picture is 0.2 blocks wide and its middle is 0.1375 up. the puff on it is three quarters of that */
        Transformation shown(float big) {
            float scale = (float) size * big / 0.15f;
            Quaternionf turn = new Quaternionf().rotateZ(turned);
            return new Transformation(turn.transform(new Vector3f(0, -0.1375f * scale, 0)), turn, new Vector3f(scale), new Quaternionf());
        }
    }

    private static final class Cloud implements Scene {
        final Random random = new Random();
        final List<Puff> puffs = new ArrayList<>();
        final Location at;
        final double radius;
        final int ticks;
        int age;

        Cloud(Location where, double radius, int ticks) {
            at = where.clone();
            at.setYaw(0);
            at.setPitch(0);
            this.radius = radius;
            this.ticks = ticks;
            puffs(44, 0.55);
            puffs(24, 0.32);
        }

        /** spread evenly over a dome, their outside at the radius */
        void puffs(int amount, double part) {
            double start = random.nextDouble(6);
            Location middle = at.clone().add(0, 0.6, 0);
            for (int i = 0; i < amount; i++) {
                double up = (i + 0.5) / amount, flat = Math.sqrt(1 - up * up), angle = start + i * 2.39996;
                double size = radius * part * random.nextDouble(0.85, 1.15), far = radius - size * 0.5;
                Vector way = new Vector(flat * Math.cos(angle), up * 0.85, flat * Math.sin(angle));
                // it doesn't go through walls
                RayTraceResult wall = at.getWorld().rayTraceBlocks(middle, way, far + size * 0.4, FluidCollisionMode.NEVER, true);
                if (wall != null) far = Math.max(0.1, wall.getHitPosition().distance(middle.toVector()) - size * 0.4);
                int shade = (int) Math.clamp(175 + 80 * up + random.nextDouble(-20, 20), 160, 255);
                puffs.add(new Puff(middle, at.clone().add(way.multiply(far)).add(0, size * 0.1, 0), TextColor.color(shade, shade, shade), size, random.nextFloat(-0.4f, 0.4f), FIRST + random.nextInt(FULL)));
            }
        }

        @Override
        public boolean tick() {
            age++;
            int left = ticks - age;
            if (left <= 0) return true;
            if (age == 2) for (Puff puff : puffs) {
                puff.display.teleport(puff.spot);
                glide(puff.display, puff.shown(1), OUT + 2);
            }
            // how long a move takes only counts for the ones after it
            if (age == 4) for (Puff puff : puffs) puff.display.setTeleportDuration(DRIFT);
            boolean thins = left <= APART + THIN;
            if (age > OUT + 4 && !thins) for (int i = age % DRIFT; i < puffs.size(); i += DRIFT) {
                Puff puff = puffs.get(i);
                double off = radius * 0.05;
                puff.display.teleport(puff.spot.clone().add(random.nextDouble(-off, off), random.nextDouble(-off, off), random.nextDouble(-off, off)));
                puff.turned = random.nextFloat(-0.4f, 0.4f);
                glide(puff.display, puff.shown(random.nextFloat(0.9f, 1.05f)), DRIFT);
            }
            if (thins) for (int i = 0; i < puffs.size(); i++) {
                int since = APART + THIN - left - i * 7 % THIN;
                if (since < 0 || since % 2 != 0) continue;
                Puff puff = puffs.get(i);
                int frame = FIRST + FULL + since / 2;
                if (frame <= LAST) puff.display.text(picture(frame, puff.shade));
                else puff.display.remove();
            }
            return false;
        }

        @Override
        public void remove() {
            puffs.forEach(puff -> puff.display.remove());
        }
    }
}
