package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The rasengan: a ball of chakra that spins in their left hand while they run at someone. It drills into the first enemy
 * they reach, then throws them. The numbers and what it does to them are in rasengan.sk (rasenganHit). Main thread only.
 */
public final class Rasengan {
    private static final Color BLUE = Color.fromRGB(110, 200, 255);
    private static final Particle.DustOptions CHAKRA = new Particle.DustOptions(BLUE, 0.9f), PALE = new Particle.DustOptions(Color.WHITE, 0.6f);
    private static final Material CORE = Material.WHITE_CONCRETE, SHELL = Material.LIGHT_BLUE_STAINED_GLASS, WIND = Material.LIGHT_BLUE_CONCRETE;

    private Rasengan() {}

    /** lasts: ticks, reach: blocks from the ball, launch: how hard it throws them. false: in spawn, or theirs is still up */
    static boolean cast(Player owner, long level, int lasts, double reach, double launch) {
        if (Bounds.in(owner.getLocation(), Bounds.SPAWN)) return false;
        for (Scene scene : running()) if (scene instanceof Orb orb && orb.owner.getUniqueId().equals(owner.getUniqueId())) return false;
        Scenes.add(new Orb(owner, level, lasts, reach, launch));
        return true;
    }

    private static final class Orb implements Scene {
        /** ticks: between turns, it forming, and drilling into them */
        private static final int TURN = 2, FORM = 10, DRILL = 12;
        private static final int STREAKS = 14;
        final Player owner;
        final long level;
        final int lasts;
        final double reach, launch;
        final World world;
        final List<BlockDisplay> ball = new ArrayList<>(), rest = new ArrayList<>();
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        Location last;
        LivingEntity victim;
        Vector way;
        int age, drilling = -1;

        Orb(Player owner, long level, int lasts, double reach, double launch) {
            this.owner = owner;
            this.level = level;
            this.lasts = lasts;
            this.reach = reach;
            this.launch = launch;
            world = owner.getWorld();
            last = owner.getLocation();
            Location hand = hand();
            for (int i = 0; i < 6 + STREAKS; i++) {
                BlockDisplay made = display(hand, i < 3 ? CORE : i < 6 ? SHELL : i % 3 == 0 ? CORE : WIND, part(i, 0.02f), true);
                made.setTeleportDuration(TURN);
                ball.add(made);
            }
            sound("minecraft:block.beacon.power_select", 1, 1.8, hand, owner);
            sound("minecraft:entity.allay.ambient_with_item", 0.6, 2, hand, owner);
            sound("minecraft:entity.breeze.charge", 0.8, 1.6, hand, owner);
        }

        /** the light in the middle, the shell around it, and the wind that goes around both every which way */
        Transformation part(int i, float size) {
            if (i < 6) {
                float wide = size * (i < 3 ? 0.55f : 1.05f), flat = wide * 0.58f;
                int across = i % 3;
                Quaternionf turned = new Quaternionf().rotateXYZ(age * 0.31f + (i < 3 ? 0 : 0.8f), age * 0.42f, age * 0.19f);
                return box(new Vector3f(), turned, new Vector3f(across == 0 ? flat : wide, across == 1 ? flat : wide, across == 2 ? flat : wide));
            }
            int index = i - 6;
            Quaternionf plane = new Quaternionf().rotateY(index * 2.4f).rotateX(index * 1.3f);
            double angle = age * (0.55 + 0.05 * (index % 4)) + index * 1.9;
            float out = size * 0.62f;
            Vector3f from = plane.transform(new Vector3f((float) Math.cos(angle) * out, 0, (float) Math.sin(angle) * out));
            Vector3f to = plane.transform(new Vector3f((float) Math.cos(angle + 0.7) * out, 0, (float) Math.sin(angle + 0.7) * out));
            return bar(from, to, size * 0.07f, size * 0.07f);
        }

        /** in front of their left side, a little ahead of where the server has them */
        Location hand() {
            Location at = owner.getLocation();
            Vector ahead = at.toVector().subtract(last.toVector()).setY(0);
            if (ahead.lengthSquared() > 1) ahead = new Vector();
            double yaw = Math.toRadians(at.getYaw());
            Vector forward = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
            Location hand = owner.getEyeLocation().add(forward.clone().multiply(0.55)).add(new Vector(forward.getZ(), 0, -forward.getX()).multiply(0.5)).add(ahead.multiply(2)).subtract(0, 0.6, 0);
            hand.setYaw(0);
            hand.setPitch(0);
            return hand;
        }

        @Override
        public boolean tick() {
            age++;
            if (drilling >= 0) return drill();
            if (!owner.isOnline() || owner.isDead() || owner.getWorld() != world || Bounds.in(owner.getLocation(), Bounds.SPAWN)) return true;
            Location hand = hand();
            last = owner.getLocation();
            for (BlockDisplay each : ball) each.teleport(hand);
            boolean ending = age >= lasts - 6;
            if (age % TURN == 0) for (int i = 0; i < ball.size(); i++) glide(ball.get(i), part(i, ending ? 0.05f : 0.5f * Math.min(1, age / (float) FORM)), ending ? 5 : TURN);
            if (age % 5 == 1) {
                owner.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 8, 2, false, false, false));
                owner.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 8, 0, false, false, false));
            }
            world.spawnParticle(Particle.DUST, hand, 2, 0.16, 0.16, 0.16, 0, CHAKRA);
            world.spawnParticle(Particle.DUST, hand, 1, 0.12, 0.12, 0.12, 0, PALE);
            if (age % 3 == 0) world.spawnParticle(Particle.ELECTRIC_SPARK, hand, 1, 0.15, 0.15, 0.15, 0.05);
            if (age % 4 == 0) {
                sound("minecraft:block.respawn_anchor.deplete", 0.25, 2, hand, owner);
                sound("minecraft:entity.breeze.idle_air", 0.5, 1.9, hand, owner);
            }
            if (age > FORM && (victim = target(hand)) != null) {
                drilling = 0;
                way = victim.getLocation().toVector().subtract(owner.getLocation().toVector()).setY(0);
                if (way.lengthSquared() < 0.01) way = owner.getLocation().getDirection().setY(0);
                if (way.lengthSquared() < 0.01) way = new Vector(0, 0, 1);
                way.normalize();
                sound("minecraft:entity.breeze.wind_burst", 1.2, 1.5, hand, owner);
                sound("minecraft:item.trident.thunder", 0.6, 2, hand, owner);
            }
            return age >= lasts;
        }

        LivingEntity target(Location hand) {
            LivingEntity best = null;
            double closest = reach;
            for (LivingEntity each : world.getNearbyLivingEntities(hand, reach + 1)) {
                if (!Enchants.enemy(owner, each) || each instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                double far = each.getBoundingBox().getCenter().distance(hand.toVector());
                if (far > closest || !owner.hasLineOfSight(each) || Shots.shielded(owner.getEyeLocation(), each, owner)) continue;
                best = each;
                closest = far;
            }
            return best;
        }

        /** into their chest, bigger and bigger, with them held in place */
        boolean drill() {
            drilling++;
            if (drilling > DRILL) return drilling > DRILL + 12;
            if (!victim.isValid() || victim.isDead() || victim.getWorld() != world) return true;
            Location chest = victim.getBoundingBox().getCenter().toLocation(world).subtract(way.clone().multiply(0.45));
            for (BlockDisplay each : ball) each.teleport(chest);
            if (drilling < DRILL) {
                float size = 0.5f + 1.3f * drilling / DRILL;
                if (drilling % TURN == 1) for (int i = 0; i < ball.size(); i++) glide(ball.get(i), part(i, size), TURN);
                victim.setVelocity(new Vector(0, 0.02, 0));
                for (int i = 0; i < 6; i++) {
                    double angle = random.nextDouble(Math.PI * 2);
                    Vector side = new Vector(-way.getZ(), 0, way.getX()).multiply(Math.cos(angle)).add(new Vector(0, Math.sin(angle), 0)), turn = way.clone().crossProduct(side);
                    world.spawnParticle(i % 2 == 0 ? Particle.CLOUD : Particle.END_ROD, chest.clone().add(side.clone().multiply(size * 0.6)), 0, turn.getX(), turn.getY(), turn.getZ(), 0.35);
                }
                world.spawnParticle(Particle.DUST, chest, 8, size * 0.35, size * 0.35, size * 0.35, 0, CHAKRA);
                if (drilling % 2 == 0) {
                    sound("minecraft:block.grindstone.use", 0.7, 1.6 + drilling * 0.03, chest, owner);
                    sound("minecraft:entity.player.attack.sweep", 0.7, 1.4 + drilling * 0.05, chest, owner);
                }
                return false;
            }
            burst(chest);
            return false;
        }

        void burst(Location chest) {
            ball.forEach(Entity::remove);
            ball.clear();
            SkriptBridge.call("rasenganHit", victim, owner, level);
            if (victim.isValid() && !victim.isDead()) victim.setVelocity(way.clone().multiply(launch).setY(0.45));

            // three rings around the way they fly, and a spiral after them
            Vector3f forward = way.toVector3f();
            Quaternionf along = along(forward);
            for (int ring = 0; ring < 3; ring++) for (int i = 0; i < 16; i++) {
                double angle = Math.PI * 2 * i / 16;
                Vector3f middle = new Vector3f(forward).mul(0.4f + ring * 1.5f);
                float out = 2.4f - ring * 0.6f;
                BlockDisplay made = display(chest, i % 2 == 0 ? CORE : SHELL, ringPart(along, middle, angle, 0.2f, 0.14f), true);
                rest.add(made);
                later(() -> glide(made, ringPart(along, middle, angle, out, 0.02f), 9), 1 + ring * 2);
            }
            for (int i = 0; i < 24; i++) {
                double angle = i * 0.75;
                Vector3f from = spiral(along, forward, i, angle), to = spiral(along, forward, i + 1, angle + 0.75);
                BlockDisplay made = display(chest, i % 3 == 0 ? CORE : WIND, bar(from, to, 0.11f, 0.11f), true);
                rest.add(made);
                later(() -> glide(made, bar(from, to, 0.001f, 0.001f), 6), 2 + i / 5);
            }
            world.spawnParticle(Particle.FLASH, chest, 1, BLUE);
            world.spawnParticle(Particle.GUST_EMITTER_SMALL, chest, 1);
            world.spawnParticle(Particle.DUST, chest, 50, 0.7, 0.7, 0.7, 0, CHAKRA);
            world.spawnParticle(Particle.END_ROD, chest, 30, 0.1, 0.1, 0.1, 0.35);
            world.spawnParticle(Particle.ELECTRIC_SPARK, chest, 30, 0.4, 0.4, 0.4, 0.6);
            sound("minecraft:entity.generic.explode", 1.5, 1.6, chest, owner);
            sound("minecraft:entity.breeze.wind_burst", 1.5, 0.8, chest, owner);
            sound("minecraft:item.mace.smash_air", 1.5, 0.9, chest, owner);
        }

        static Transformation ringPart(Quaternionf along, Vector3f middle, double angle, float out, float thick) {
            Vector3f from = along.transform(new Vector3f((float) Math.cos(angle) * out, (float) Math.sin(angle) * out, 0)).add(middle);
            Vector3f to = along.transform(new Vector3f((float) Math.cos(angle + 0.41) * out, (float) Math.sin(angle + 0.41) * out, 0)).add(middle);
            return bar(from, to, thick, thick);
        }

        static Vector3f spiral(Quaternionf along, Vector3f forward, int i, double angle) {
            float out = 0.35f + i * 0.035f;
            return along.transform(new Vector3f((float) Math.cos(angle) * out, (float) Math.sin(angle) * out, 0)).add(new Vector3f(forward).mul(i * 0.28f));
        }

        @Override
        public void remove() {
            ball.forEach(Entity::remove);
            rest.forEach(Entity::remove);
        }
    }
}
