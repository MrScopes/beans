package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The ultra big ball rasenshuriken ultimate. A golden nine tailed fox with six arms rises behind the shooter with a
 * rasenshuriken on each side, a golden and a dark one, and throws both. They fly around each other (one shot: Shots
 * says where, guards stop it or send it back), take along whoever they reach, and where they end they crash into one
 * big ball that pulls enemies in, grinds them and closes in on itself before it blows up.
 * <p>
 * All of it is displays: nothing here changes blocks. The numbers are in ultra big ball rasenshuriken.sk. Main thread only.
 */
public final class Rasenshuriken {
    private static final String ID = "ultra_big_ball_rasenshuriken";
    private static final float BACK = -3;
    /** where its hands hold them: to the sides, up, and in front of the shooter */
    private static final float SIDE = 3, UP = 5.4f, OUT = 1.4f;
    /** how close to them someone gets taken along */
    private static final double REACH = 2.5;
    private static final Particle.DustOptions GOLD = new Particle.DustOptions(Color.fromRGB(255, 165, 35), 1.8f), DARK = new Particle.DustOptions(Color.fromRGB(120, 40, 190), 1.8f);
    private static final Particle.DustOptions[] DUST = {GOLD, DARK};

    private Rasenshuriken() {}

    // ---------- for the script ----------

    /** charge: ticks, speed: blocks a tick. false in spawn, or while they're at it already */
    static boolean cast(Player shooter, long level, int charge, double speed, double range) {
        if (Bounds.in(shooter.getLocation(), Bounds.SPAWN) || Titan.busy(shooter)) return false;
        Scenes.add(new Kurama(shooter, level, charge, speed, range));
        return true;
    }

    /** what happens where they end. grind: hearts a second for that many, blast: hearts at the end */
    static void burst(Entity owner, long level, Location at, double radius, double grind, int seconds, double blast) {
        Scenes.add(new Ball(owner, level, at.clone(), radius, grind, seconds, blast));
    }

    // ---------- one rasenshuriken ----------

    /** a ball with four blades of wind. item displays: they turn around their middle, so spinning is only a rotation */
    private static final class Orb {
        /** ticks between turns, and radians each */
        static final int TURN = 3;
        static final float STEP = 0.95f;
        final List<ItemDisplay> parts = new ArrayList<>();
        final List<Vector3f> sizes = new ArrayList<>();
        final List<Quaternionf> tilts = new ArrayList<>();
        float size = 0.05f, angle;

        Orb(Location at, boolean dark) {
            Material core = dark ? Material.BLACK_CONCRETE : Material.OCHRE_FROGLIGHT, shell = dark ? Material.PURPLE_STAINED_GLASS : Material.YELLOW_STAINED_GLASS;
            // boxes through each other make it round
            for (int i = 0; i < 3; i++) add(at, core, new Vector3f(1.05f), new Quaternionf().rotateXYZ(i * 0.78f, i * 0.4f, i * 0.78f));
            for (int i = 0; i < 2; i++) add(at, shell, new Vector3f(1.35f), new Quaternionf().rotateXYZ(0.4f + i * 0.78f, 0.3f, i * 0.78f));
            // each bar is two blades. a wide one on a long one: they get thinner outwards
            for (int i = 0; i < 2; i++) {
                Quaternionf way = new Quaternionf().rotateY(i * (float) Math.PI / 2);
                add(at, Material.WHITE_STAINED_GLASS, new Vector3f(1.1f, 0.12f, 3.4f), way);
                add(at, dark ? Material.MAGENTA_STAINED_GLASS : Material.LIGHT_BLUE_STAINED_GLASS, new Vector3f(0.65f, 0.16f, 4.6f), way);
                add(at, Material.WHITE_CONCRETE, new Vector3f(0.13f, 0.13f, 5.4f), way);
            }
        }

        private void add(Location at, Material material, Vector3f shape, Quaternionf tilt) {
            sizes.add(shape);
            tilts.add(tilt);
            int index = parts.size();
            parts.add(at.getWorld().spawn(at, ItemDisplay.class, made -> {
                made.setPersistent(false);
                made.setItemStack(new ItemStack(material));
                made.setBrightness(new Display.Brightness(15, 15));
                made.setViewRange(4);
                made.setTeleportDuration(2);
                made.setTransformation(shape(index));
            }));
        }

        private Transformation shape(int index) {
            Quaternionf spin = new Quaternionf().rotateY(angle).mul(tilts.get(index));
            return new Transformation(new Vector3f(), spin, new Vector3f(sizes.get(index)).mul(size), new Quaternionf());
        }

        void turn(float size) {
            this.size = size;
            angle += STEP;
            for (int i = 0; i < parts.size(); i++) glide(parts.get(i), shape(i), TURN);
        }

        void move(Location to, int ticks) {
            Location flat = to.clone();
            flat.setYaw(0);
            flat.setPitch(0);
            for (ItemDisplay part : parts) {
                part.setTeleportDuration(ticks);
                part.teleport(flat);
            }
        }

        void remove() {
            parts.forEach(Entity::remove);
        }
    }

    // ---------- the fox ----------

    private static final class Kurama extends Titan {
        static final int TAILS = 9, JOINTS = 5;
        /** each tail from its root: thicker, then into a point */
        static final float[] THICK = {0.55f, 0.95f, 1.15f, 0.8f, 0.4f};
        static final Material[] FUR = {Material.YELLOW_CONCRETE, Material.YELLOW_CONCRETE, Material.YELLOW_CONCRETE, Material.ORANGE_CONCRETE_POWDER, Material.ORANGE_CONCRETE};
        final double speed, range;
        final List<BlockDisplay> tails = new ArrayList<>();
        final Orb[] orbs;

        Kurama(Player shooter, long level, int charge, double speed, double range) {
            super(shooter, level, charge, BACK);
            this.speed = speed;
            this.range = range;
            raise();
            orbs = new Orb[]{new Orb(hand(0), false), new Orb(hand(1), true)};
            sound("minecraft:entity.ender_dragon.growl", 1.5, 1.4, shooter.getLocation(), shooter);
            sound("minecraft:block.beacon.power_select", 2, 1.2, shooter.getLocation(), shooter);
        }

        @Override
        Location grip() {
            return shooter.getLocation();
        }

        /** which: 0 its left, 1 its right */
        Location hand(int which) {
            Location feet = feet();
            Vector out = feet.getDirection(), left = new Vector(out.getZ(), 0, -out.getX());
            return feet.add(out.multiply(OUT)).add(left.multiply(which == 0 ? SIDE : -SIDE)).add(0, UP, 0);
        }

        void limb(Material material, float x, float y, float z, float toX, float toY, float toZ, float thick) {
            part(body, feet(), material, bar(new Vector3f(x, y, z), new Vector3f(toX, toY, toZ), thick, thick), true);
        }

        void raise() {
            Material fur = Material.YELLOW_CONCRETE, edge = Material.ORANGE_CONCRETE_POWDER, mark = Material.BLACK_CONCRETE;
            // hips, belly, chest
            piece(fur, 0, 1.9f, 0, 1.5f, 0.9f, 1, 0);
            piece(fur, 0, 2.9f, 0, 1.3f, 1.3f, 0.9f, 0);
            piece(fur, 0, 4.1f, 0, 2.2f, 1.4f, 1.15f, 0);
            // the line down its front, the ring on its belly and the one around its neck
            piece(mark, 0, 3.4f, 0.57f, 0.12f, 1.9f, 0.08f, 0);
            piece(mark, 0, 2.3f, 0.5f, 0.85f, 0.85f, 0.08f, 0.785f);
            piece(fur, 0, 2.3f, 0.53f, 0.6f, 0.6f, 0.08f, 0.785f);
            piece(mark, 0, 2.3f, 0.56f, 0.36f, 0.36f, 0.08f, 0.785f);
            for (int side = -1; side <= 1; side += 2) {
                piece(mark, side * 0.42f, 4.6f, 0.58f, 0.95f, 0.13f, 0.08f, side * 0.5f);
                for (int rib = 0; rib < 3; rib++) piece(mark, side * 0.5f, 2.75f + rib * 0.25f, 0.46f, 0.34f, 0.09f, 0.06f, side * 0.25f);
                piece(mark, side * 1.15f, 4.75f, 0.1f, 0.6f, 0.6f, 1.2f, 0.785f);
                piece(fur, side * 1.16f, 4.75f, 0.12f, 0.4f, 0.4f, 1.24f, 0.785f);
                // legs, bent
                limb(fur, side * 0.5f, 1.7f, BACK, side * 1.35f, 1.3f, BACK + 1, 0.65f);
                limb(fur, side * 1.35f, 1.3f, BACK + 1, side * 1.1f, 0.1f, BACK + 0.3f, 0.5f);
                piece(mark, side * 1.15f, 0.35f, 0.45f, 0.56f, 0.14f, 0.56f, 0);
                // three arms, all around the ball on that side
                for (int arm = 0; arm < 3; arm++) {
                    float reach = side * (SIDE - (arm == 1 ? 1.1f : 0.4f)), high = UP - 1.1f + arm * 0.9f, front = OUT - (arm == 1 ? 0.7f : 0.9f);
                    float elbowX = side * (2.5f + arm * 0.15f), elbowY = 3.5f + arm * 1.1f, elbowZ = BACK + 0.8f - arm * 0.4f;
                    limb(fur, side * 1, 4.6f, BACK, elbowX, elbowY, elbowZ, 0.42f);
                    limb(fur, elbowX, elbowY, elbowZ, reach, high, front, 0.36f);
                    limb(mark, (elbowX + reach * 3) / 4, (elbowY + high * 3) / 4, (elbowZ + front * 3) / 4, (elbowX + reach * 4) / 5, (elbowY + high * 4) / 5, (elbowZ + front * 4) / 5, 0.42f);
                }
                // eyes, cheeks and its long ears
                piece(mark, side * 0.33f, 5.95f, 0.72f, 0.3f, 0.11f, 0.08f, side * 0.45f);
                piece(mark, side * 0.62f, 5.62f, 0.45f, 0.06f, 0.08f, 0.5f, 0);
                piece(edge, side * 0.66f, 5.55f, 0, 0.3f, 0.7f, 0.6f, side * 0.4f);
                piece(fur, side * 0.42f, 6.75f, -0.1f, 0.34f, 1.1f, 0.24f, -side * 0.3f);
                piece(edge, side * 0.6f, 7.35f, -0.12f, 0.2f, 0.7f, 0.16f, -side * 0.3f);
            }
            piece(fur, 0, 5.85f, 0.1f, 1.25f, 1, 1.2f, 0);
            piece(fur, 0, 5.62f, 0.95f, 0.55f, 0.42f, 0.8f, 0);
            piece(mark, 0, 5.8f, 1.36f, 0.26f, 0.14f, 0.1f, 0);

            for (int tail = 0; tail < TAILS; tail++) for (int joint = 0; joint < JOINTS; joint++) {
                tails.add(part(body, feet(), FUR[joint], tail(tail, joint, 0), true));
            }
        }

        /** a fan behind it, each one bending up and thinner at its end */
        static Vector3f tailPoint(int tail, float joint, float sway) {
            double angle = Math.toRadians(-14 + tail * 26) + sway * joint * 0.07;
            float out = joint * 1.35f;
            return new Vector3f((float) Math.cos(angle) * out, 1.9f + (float) Math.sin(angle) * out * 0.95f + joint * joint * 0.09f, BACK - 0.6f - joint * 0.3f);
        }

        static Transformation tail(int tail, int joint, float sway) {
            // into the next one a bit, so bending leaves no gaps
            return bar(tailPoint(tail, joint - 0.1f, sway), tailPoint(tail, joint + 1.1f, sway), THICK[joint], THICK[joint] * 0.6f);
        }

        @Override
        void draw(float drawn) {
            if (age > 10 && age % 6 == 0) for (int i = 0; i < tails.size(); i++) {
                int tail = i / JOINTS;
                glide(tails.get(i), tail(tail, i % JOINTS, (float) Math.sin(age * 0.12 + tail * 1.3)), 6);
            }
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int which = 0; which < 2; which++) {
                Location hand = hand(which);
                World world = hand.getWorld();
                if (age % 2 == 0) orbs[which].move(hand, 3);
                if (age % Orb.TURN == 0) orbs[which].turn(0.1f + 0.9f * drawn);
                // wind and chakra running in
                for (int i = 0; i < 3; i++) {
                    Vector way = new Vector(random.nextGaussian(), random.nextGaussian() * 0.5, random.nextGaussian()).normalize();
                    Location from = hand.clone().add(way.clone().multiply(2.6));
                    world.spawnParticle(i == 0 ? Particle.END_ROD : Particle.CLOUD, from, 0, -way.getX() - way.getZ() * 0.6, -way.getY(), -way.getZ() + way.getX() * 0.6, 0.2);
                }
                world.spawnParticle(Particle.DUST, hand, 3, 0.7, 0.5, 0.7, 0, DUST[which]);
            }
            Location behind = feet().add(0, 3, 0).add(feet().getDirection().multiply(BACK));
            behind.getWorld().spawnParticle(Particle.DUST, behind, 5, 1.8, 2, 1, 0, GOLD);
            if (age % 6 == 0) {
                sound("minecraft:entity.breeze.idle_air", 1.2, 0.8 + drawn * 0.8, behind, shooter);
                sound("minecraft:item.trident.return", 0.8, 0.7 + drawn, behind, shooter);
            }
            if (age % 20 == 0) sound("minecraft:block.respawn_anchor.charge", 1.2, 0.8 + drawn * 0.5, behind, shooter);
        }

        /** the shot leaves from their eyes, so it goes right where they look. they're only drawn from the hands */
        @Override
        void release() {
            Location eye = shooter.getEyeLocation();
            Shots.Shot shot = new Shots.Shot(ID, shooter, level, eye);
            shot.range = range;
            Shots.shoot(shot, eye.getDirection(), speed);
            Scenes.add(new Flight(shot, orbs, hand(0), hand(1)));
            // they're the flight's now
            orbs[0] = orbs[1] = null;
            sound("minecraft:entity.breeze.shoot", 2.5, 0.6, eye, shooter);
            sound("minecraft:item.trident.throw", 2.5, 0.5, eye, shooter);
            sound("minecraft:entity.ender_dragon.flap", 2.5, 0.7, eye, shooter);
            eye.getWorld().spawnParticle(Particle.GUST_EMITTER_SMALL, hand(0), 1);
            eye.getWorld().spawnParticle(Particle.GUST_EMITTER_SMALL, hand(1), 1);
        }

        @Override
        public void remove() {
            super.remove();
            for (Orb orb : orbs) if (orb != null) orb.remove();
        }
    }

    // ---------- in the air ----------

    private static boolean fair(LivingEntity entity) {
        return !(entity instanceof Player player) || player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR;
    }

    private static void push(LivingEntity entity, Vector velocity) {
        entity.setFallDistance(0);
        // or the server kicks them for flying
        if (entity instanceof CraftPlayer player) player.getHandle().connection.resetFlyingTicks();
        entity.setVelocity(velocity);
    }

    private static final class Flight implements Scenes.Scene {
        /** blocks until they've come in from the hands, and how far from the middle they go around */
        private static final double JOIN = 12, AROUND = 1.7;
        final Shots.Shot shot;
        final Orb[] orbs = new Orb[2];
        final Vector[] off = new Vector[2];
        int age;

        Flight(Shots.Shot shot, Orb[] orbs, Location left, Location right) {
            this.shot = shot;
            for (int i = 0; i < 2; i++) {
                this.orbs[i] = orbs[i];
                off[i] = (i == 0 ? left : right).toVector().subtract(shot.at);
            }
        }

        @Override
        public boolean tick() {
            if (shot.over) return true;
            age++;
            Location at = shot.location();
            World world = at.getWorld();
            Vector way = at.getDirection(), side = new Vector(way.getZ(), 0, -way.getX());
            if (side.lengthSquared() < 1e-6) side = new Vector(1, 0, 0);
            side.normalize();
            Vector up = way.clone().crossProduct(side);
            double joined = Math.min(1, shot.travelled / JOIN);
            for (int i = 0; i < 2; i++) {
                double angle = age * 0.3 + i * Math.PI;
                Vector around = side.clone().multiply(Math.cos(angle) * AROUND).add(up.clone().multiply(Math.sin(angle) * AROUND));
                Location to = at.clone().add(off[i].clone().multiply(1 - joined)).add(around.multiply(joined));
                orbs[i].move(to, 1);
                if (age % Orb.TURN == 0) orbs[i].turn(1);
                world.spawnParticle(Particle.DUST, to, 6, 0.6, 0.5, 0.6, 0, DUST[i]);
                world.spawnParticle(Particle.CLOUD, to, 2, 0.9, 0.2, 0.9, 0.02);
            }
            if (age % 4 == 0) {
                sound("minecraft:entity.breeze.idle_air", 2, 1.3, at, shot.owner);
                sound("minecraft:item.trident.return", 1.5, 1.2, at, shot.owner);
            }

            // whoever's in the way comes along
            for (LivingEntity entity : world.getNearbyLivingEntities(at, REACH)) {
                if (!fair(entity) || !Enchants.enemy(shot.owner, entity) || Shots.shielded(at, entity, shot.owner)) continue;
                Vector in = shot.at.clone().add(shot.velocity).subtract(entity.getBoundingBox().getCenter());
                push(entity, shot.velocity.clone().add(in.multiply(0.25)));
            }
            return false;
        }

        @Override
        public void remove() {
            for (Orb orb : orbs) orb.remove();
        }
    }

    // ---------- where they crash ----------

    private static final class Ball implements Scenes.Scene {
        /** ticks: growing, closing in on itself, and what's left after the blast */
        private static final int GROW = 8, CLOSE = 8, AFTER = 16, TURN = 4;
        private static final int STREAKS = 22, WAVES = 24;
        private static final Material[] LAYERS = {
                Material.WHITE_CONCRETE, Material.WHITE_CONCRETE, Material.WHITE_CONCRETE,
                Material.RED_STAINED_GLASS, Material.MAGENTA_STAINED_GLASS, Material.RED_STAINED_GLASS,
                Material.PURPLE_STAINED_GLASS, Material.MAGENTA_STAINED_GLASS, Material.PURPLE_STAINED_GLASS,
                Material.PURPLE_STAINED_GLASS, Material.PURPLE_STAINED_GLASS, Material.MAGENTA_STAINED_GLASS};
        final Entity owner;
        final Location at;
        final World world;
        final long level;
        final double radius, grind, blast;
        final int closes, blows;
        /** the dome and what's in it, streaks of wind around it, and the ring that rolls out at the end */
        final List<ItemDisplay> dome = new ArrayList<>();
        final List<BlockDisplay> streaks = new ArrayList<>(), wave = new ArrayList<>();
        final Orb blades;
        final Rubble rubble;
        int age;

        Ball(Entity owner, long level, Location at, double radius, double grind, int seconds, double blast) {
            this.owner = owner;
            this.level = level;
            at.setYaw(0);
            at.setPitch(0);
            this.at = at;
            world = at.getWorld();
            this.radius = radius;
            this.grind = grind;
            this.blast = blast;
            // the last second counts too
            closes = GROW + seconds * 20 - CLOSE + 1;
            blows = closes + CLOSE;

            for (Material material : LAYERS) {
                int index = dome.size();
                dome.add(world.spawn(at, ItemDisplay.class, made -> {
                    made.setPersistent(false);
                    made.setItemStack(new ItemStack(material));
                    made.setBrightness(new Display.Brightness(15, 15));
                    made.setViewRange(4);
                    made.setTransformation(layer(index, 0.05f));
                }));
            }
            for (int i = 0; i < STREAKS; i++) streaks.add(display(at, i % 3 == 0 ? Material.PURPLE_CONCRETE : Material.WHITE_CONCRETE, streak(i, 0.05f), true));
            blades = new Orb(at, true);
            rubble = new Rubble(at, radius);

            world.spawnParticle(Particle.FLASH, at, 3, Color.WHITE);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 1);
            world.spawnParticle(Particle.END_ROD, at, 80, 0.3, 0.3, 0.3, radius * 0.06);
            sound("minecraft:entity.generic.explode", 4, 1.2, at, owner);
            sound("minecraft:entity.warden.sonic_boom", 3, 0.8, at, owner);
            sound("minecraft:entity.breeze.wind_burst", 3, 0.5, at, owner);
        }

        /**
         * a box in the ball at that share of its size. three flat ones across each other are nearly round, so it's three
         * balls of those: the light in the middle, one half as big and the outside twice, turned against itself
         */
        Transformation layer(int index, float share) {
            int ball = index / 3, across = index % 3;
            float size = (float) (radius * (ball == 0 ? 0.3 : ball == 1 ? 0.65 : 1)) * share, flat = 0.75f * size, wide = 1.3f * size;
            Quaternionf turned = new Quaternionf().rotateY(age * (ball % 2 == 0 ? 0.09f : -0.07f) + ball * 0.8f).rotateX(ball == 3 ? 0.78f : 0);
            return new Transformation(new Vector3f(), turned, new Vector3f(across == 0 ? flat : wide, across == 1 ? flat : wide, across == 2 ? flat : wide), new Quaternionf());
        }

        /** a bit of wind going around it, on its own height */
        Transformation streak(int index, float share) {
            double up = 1 - 2 * (index + 0.5) / STREAKS, flat = Math.sqrt(1 - up * up), angle = index * 2.4 + age * 0.16;
            float out = (float) radius * share;
            Vector3f from = new Vector3f((float) (Math.cos(angle) * flat), (float) up, (float) (Math.sin(angle) * flat)).mul(out);
            Vector3f to = new Vector3f((float) (Math.cos(angle + 0.5) * flat), (float) up + 0.06f, (float) (Math.sin(angle + 0.5) * flat)).mul(out);
            return bar(from, to, 0.16f * share, 0.16f * share);
        }

        List<LivingEntity> enemies() {
            List<LivingEntity> found = new ArrayList<>();
            for (LivingEntity entity : world.getNearbyLivingEntities(at, radius + 1)) {
                if (entity.getBoundingBox().getCenter().distance(at.toVector()) > radius + 0.5 || !fair(entity)) continue;
                if (Enchants.enemy(owner, entity) && !Shots.shielded(at, entity, owner)) found.add(entity);
            }
            return found;
        }

        /** blows: the blast at the end, not the grinding. what else that does is in the script */
        void hurt(LivingEntity entity, double damage, boolean blows) {
            SkriptBridge.call("damage", entity, owner, damage, ID, true, false);
            if (!entity.isDead()) SkriptBridge.call("rasenshurikenHit", entity, level, blows);
        }

        @Override
        public boolean tick() {
            age++;
            rubble.tick(age);
            if (age < blows) {
                spin();
                hold();
            } else if (age == blows) blow();
            if (age == blows + 2) for (int i = 0; i < wave.size(); i++) glide(wave.get(i), ring(i, (float) radius * 1.5f, 0.02f), AFTER - 4);
            return age >= blows + AFTER;
        }

        void spin() {
            boolean closing = age >= closes;
            if (age == 1 || age % TURN == 0) {
                // open first, then all of it into one point
                float share = closing ? Math.max(0.05f, 1 - (age + TURN - closes) / (float) CLOSE) : 1;
                int ticks = age == 1 ? GROW : TURN;
                if (age == 1 || age > GROW) {
                    for (int i = 0; i < dome.size(); i++) glide(dome.get(i), layer(i, share), ticks);
                    for (int i = 0; i < streaks.size(); i++) glide(streaks.get(i), streak(i, share), ticks);
                }
            }
            if (age % Orb.TURN == 0) blades.turn((float) (radius * 0.5 * Math.min(1, age / (double) GROW) * (closing ? Math.max(0.05, 1 - (age - closes) / (double) CLOSE) : 1)));

            // it draws the air in, along the ground
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < 8; i++) {
                double angle = random.nextDouble(Math.PI * 2), x = Math.cos(angle), z = Math.sin(angle);
                world.spawnParticle(i < 5 ? Particle.CLOUD : Particle.WITCH, at.getX() + x * radius * 1.2, at.getY() + random.nextDouble(0.1, 1.5), at.getZ() + z * radius * 1.2, 0, -x - z * 0.7, 0.1, -z + x * 0.7, 0.35);
            }
            for (int i = 0; i < 24; i++) {
                double angle = Math.PI * 2 * i / 24 + age * 0.08;
                world.spawnParticle(Particle.DUST, at.getX() + Math.cos(angle) * radius, at.getY() + 0.2, at.getZ() + Math.sin(angle) * radius, 1, 0.05, 0.1, 0.05, 0, i % 2 == 0 ? GOLD : DARK);
            }
            if (age % 5 == 0) {
                sound("minecraft:entity.breeze.idle_air", 3, closing ? 1.8 : 0.6, at, owner);
                sound("minecraft:block.grindstone.use", 1.5, 1.6, at, owner);
            }
            if (age == closes) sound("minecraft:block.respawn_anchor.deplete", 3, 0.6, at, owner);
        }

        /** in to the middle and around it */
        void hold() {
            boolean hurts = (age - GROW) % 20 == 0 && age > GROW;
            for (LivingEntity entity : enemies()) {
                Vector in = at.toVector().add(new Vector(0, 0.8, 0)).subtract(entity.getBoundingBox().getCenter());
                Vector around = new Vector(in.getZ(), 0, -in.getX()).multiply(0.12);
                double far = in.length();
                if (far > 0.01) in.multiply(Math.min(0.3, far * 0.2) / far);
                push(entity, entity.getVelocity().multiply(0.4).add(in).add(around));
                if (hurts && owner.isValid()) hurt(entity, grind, false);
            }
        }

        Transformation ring(int index, float out, float thick) {
            double angle = Math.PI * 2 * index / WAVES, next = Math.PI * 2 * (index + 1.05) / WAVES;
            return bar(new Vector3f((float) Math.cos(angle) * out, 0.3f, (float) Math.sin(angle) * out), new Vector3f((float) Math.cos(next) * out, 0.3f, (float) Math.sin(next) * out), thick, thick * 2);
        }

        void blow() {
            dome.forEach(Entity::remove);
            streaks.forEach(Entity::remove);
            blades.remove();
            for (int i = 0; i < WAVES; i++) wave.add(display(at, i % 2 == 0 ? Material.WHITE_CONCRETE : Material.MAGENTA_CONCRETE, ring(i, 0.6f, 0.5f), true));
            for (LivingEntity entity : enemies()) {
                Vector away = entity.getLocation().toVector().subtract(at.toVector()).setY(0);
                if (away.lengthSquared() < 0.01) away = Vector.getRandom().subtract(new Vector(0.5, 0, 0.5)).setY(0);
                if (away.lengthSquared() > 1e-6) away.normalize();
                if (owner.isValid()) hurt(entity, blast, true);
                push(entity, away.multiply(1.1).setY(0.6));
            }
            world.spawnParticle(Particle.FLASH, at, 2, Color.fromRGB(255, 220, 255));
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 3, radius * 0.3, 0.5, radius * 0.3);
            world.spawnParticle(Particle.GUST_EMITTER_LARGE, at, 1);
            world.spawnParticle(Particle.DUST, at, 160, radius * 0.45, radius * 0.3, radius * 0.45, 0, GOLD);
            world.spawnParticle(Particle.DUST, at, 160, radius * 0.45, radius * 0.3, radius * 0.45, 0, DARK);
            for (int i = 0; i < 60; i++) {
                double angle = Math.PI * 2 * i / 60;
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, at, 0, Math.cos(angle), 0.06, Math.sin(angle), radius * 0.045);
            }
            sound("minecraft:entity.generic.explode", 5, 0.5, at, owner);
            sound("minecraft:item.mace.smash_ground_heavy", 4, 0.5, at, owner);
            sound("minecraft:entity.dragon_fireball.explode", 4, 0.7, at, owner);
        }

        @Override
        public void remove() {
            dome.forEach(Entity::remove);
            streaks.forEach(Entity::remove);
            wave.forEach(Entity::remove);
            blades.remove();
            rubble.remove();
        }
    }
}
