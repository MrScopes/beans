package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Black flash: a spark over whoever was hit that only the attacker sees, closing in on itself. Looking right at its
 * middle in time charges their next hit. What that does is in black flash.sk (blackFlashAimed). Main thread only.
 */
public final class BlackFlash {
    private static final Color RED = Color.fromRGB(255, 20, 50);
    private static final Particle.DustOptions BLOOD = new Particle.DustOptions(RED, 1.1f), DARK = new Particle.DustOptions(Color.fromRGB(15, 0, 5), 1.4f);
    /** ping that still counts, and ticks a display is behind on their screen */
    private static final int MOST_PING = 150, BEHIND = 2;

    private BlackFlash() {}

    /** window: ticks to look at it, size: blocks off its middle that still count, spread: how far to the side it can be. false: they have one already */
    static boolean start(Player player, LivingEntity victim, int window, double size, double spread) {
        for (Scene scene : running()) if (scene instanceof Spark spark && spark.player.getUniqueId().equals(player.getUniqueId())) return false;
        Scenes.add(new Spark(player, victim, window, size, spread));
        return true;
    }

    /** the hit itself */
    static void strike(Entity owner, LivingEntity victim) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Location at = victim.getBoundingBox().getCenter().toLocation(victim.getWorld());
        for (int i = 0; i < 9; i++) {
            Vector way = new Vector(random.nextGaussian(), random.nextGaussian() * 0.7 + 0.2, random.nextGaussian()).normalize().multiply(random.nextDouble(2, 4.5));
            bolt(at, at.clone().add(way), random.nextFloat(0.06f, 0.16f), Material.BLACK_CONCRETE, RED, random.nextInt(4, 9));
        }
        World world = at.getWorld();
        world.spawnParticle(Particle.FLASH, at, 1, RED);
        world.spawnParticle(Particle.DUST, at, 45, 0.6, 0.6, 0.6, 0, BLOOD);
        world.spawnParticle(Particle.DUST, at, 45, 0.8, 0.8, 0.8, 0, DARK);
        world.spawnParticle(Particle.ELECTRIC_SPARK, at, 30, 0.3, 0.3, 0.3, 0.6);
        sound("minecraft:entity.lightning_bolt.impact", 1.5, 0.6, at, owner);
        sound("minecraft:entity.warden.sonic_boom", 0.8, 1.7, at, owner);
        sound("minecraft:item.mace.smash_ground", 1.5, 0.7, at, owner);
    }

    private static final class Spark implements Scene {
        final Player player;
        final LivingEntity victim;
        final int window;
        final double size, side, up;
        final Vector right;
        final List<BlockDisplay> parts = new ArrayList<>();
        /** where it was, the newest first: they aim at where it is on their screen */
        final Deque<Vector> been = new ArrayDeque<>();
        int age;

        Spark(Player player, LivingEntity victim, int window, double size, double spread) {
            this.player = player;
            this.victim = victim;
            this.window = window;
            this.size = size;
            Vector look = victim.getLocation().toVector().subtract(player.getLocation().toVector()).setY(0);
            if (look.lengthSquared() < 0.01) look = player.getLocation().getDirection().setY(0);
            if (look.lengthSquared() < 0.01) look = new Vector(0, 0, 1);
            look.normalize();
            right = new Vector(-look.getZ(), 0, look.getX());
            ThreadLocalRandom random = ThreadLocalRandom.current();
            double toSide = 0, over = 0.8;
            // never near where they're looking already, or in a block
            for (int i = 0; i < 20; i++) {
                toSide = random.nextDouble(-spread, spread);
                over = random.nextDouble(0.2, 0.4 + spread * 0.7);
                Vector spot = spot(toSide, over);
                if (off(spot) > spread * 0.55 && spot.toLocation(victim.getWorld()).getBlock().isPassable()) break;
            }
            side = toSide;
            up = over;
            Location at = spot(side, up).toLocation(victim.getWorld());
            part(at, Material.BLACK_CONCRETE, box(new Vector3f(0, 0, 0.03f), tilt(), new Vector3f(0.17f, 0.17f, 0.03f)), true);
            part(at, Material.RED_STAINED_GLASS, box(new Vector3f(), tilt(), new Vector3f(0.3f, 0.3f, 0.02f)), false);
            for (int i = 0; i < 4; i++) part(at, Material.RED_CONCRETE, frame(i, 0.62f), true);
            EnchantSounds.playFrom("combat", "minecraft:block.respawn_anchor.set_spawn", 0.6, 2, player.getLocation(), player, player);
        }

        static Quaternionf tilt() {
            return new Quaternionf().rotateZ(0.7854f);
        }

        /** a side of the square that closes in on it */
        static Transformation frame(int i, float out) {
            Quaternionf turned = new Quaternionf().rotateZ((float) Math.PI / 2 * i + 0.7854f);
            return box(turned.transform(new Vector3f(0, out / 2, 0)), turned, new Vector3f(out, 0.03f, 0.03f));
        }

        void part(Location at, Material material, Transformation shown, boolean glows) {
            BlockDisplay made = at.getWorld().spawn(at, BlockDisplay.class, each -> {
                each.setPersistent(false);
                each.setVisibleByDefault(false);
                each.setBlock(material.createBlockData());
                each.setBillboard(Display.Billboard.CENTER);
                each.setBrightness(new Display.Brightness(15, 15));
                each.setTeleportDuration(BEHIND);
                each.setTransformation(shown);
                if (glows) {
                    each.setGlowing(true);
                    each.setGlowColorOverride(RED);
                }
            });
            player.showEntity(plugin(), made);
            parts.add(made);
        }

        Vector spot(double toSide, double over) {
            return victim.getLocation().toVector().add(new Vector(0, victim.getHeight() + over, 0)).add(right.clone().multiply(toSide));
        }

        /** how far their look passes from it */
        double off(Vector spot) {
            Location eye = player.getEyeLocation();
            Vector to = spot.clone().subtract(eye.toVector()), look = eye.getDirection();
            double along = to.dot(look);
            return along <= 0 ? Double.MAX_VALUE : to.subtract(look.multiply(along)).length();
        }

        @Override
        public boolean tick() {
            age++;
            if (!player.isOnline() || player.isDead()) return true;
            if (!victim.isValid() || victim.isDead() || victim.getWorld() != player.getWorld()) return true;
            Vector now = spot(side, up);
            been.addFirst(now);
            if (been.size() > 12) been.removeLast();
            Location at = now.toLocation(victim.getWorld());
            for (BlockDisplay each : parts) each.teleport(at);
            if (age == 2) for (int i = 0; i < 4; i++) glide(parts.get(i + 2), frame(i, 0.2f), window - 2);

            int ping = Math.min(player.getPing(), MOST_PING), late = Math.round(ping / 50f) + BEHIND;
            // not before it's on their screen
            if (age > late && aimed(late, size + ping * 0.0006)) {
                done(at, true);
                return true;
            }
            if (age < window + late) return false;
            done(at, false);
            return true;
        }

        /** right at it, where they saw it when they looked */
        boolean aimed(int late, double close) {
            int i = 0;
            for (Iterator<Vector> each = been.iterator(); each.hasNext(); i++) {
                Vector spot = each.next();
                if (Math.abs(i - late) <= 1 && off(spot) <= close) return true;
            }
            return false;
        }

        void done(Location at, boolean hit) {
            if (hit) {
                player.spawnParticle(Particle.DUST, at, 18, 0.15, 0.15, 0.15, 0, BLOOD);
                player.spawnParticle(Particle.ELECTRIC_SPARK, at, 14, 0.05, 0.05, 0.05, 0.4);
            } else player.spawnParticle(Particle.SMOKE, at, 8, 0.08, 0.08, 0.08, 0.01);
            SkriptBridge.call("blackFlashAimed", player, hit);
        }

        @Override
        public void remove() {
            parts.forEach(Entity::remove);
        }
    }
}
