package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * The hollow purple ultimate's three techniques. Blue is a point that drags everything into it, red goes off and throws
 * everything away, purple is both of them merged: it erases what it goes through.
 * <p>
 * What's built is really gone after, by the rules of planetary devastation (the ground itself stays). The numbers, the
 * cooldowns and what a hit does are in hollow purple.sk (hollowPurpleHit). Main thread only.
 */
public final class HollowPurple {
    /** only used on the main thread */
    private static final Random RANDOM = new Random();
    private static final Color BLUE = Color.fromRGB(60, 130, 255), RED = Color.fromRGB(255, 40, 70), PURPLE = Color.fromRGB(175, 60, 255);

    /** the layers of a ball from its rim to its middle, and the streaks around it */
    private enum Look {
        BLUE(HollowPurple.BLUE, Material.LIGHT_BLUE_CONCRETE, 0x14267F, 0x2456E0, 0x4C97FF, 0x9FD4FF, 0xFFFFFF),
        RED(HollowPurple.RED, Material.RED_CONCRETE, 0x5C0418, 0xC3122F, 0xFF3352, 0xFF8FA0, 0xFFFFFF),
        PURPLE(HollowPurple.PURPLE, Material.MAGENTA_CONCRETE, 0x3A1AA8, 0x7424E0, 0xAA35FF, 0xDD7BFF, 0xFFFFFF);

        final Color color;
        final Material streak;
        final Particle.DustOptions dust;
        final int[] layers;

        Look(Color color, Material streak, int... layers) {
            this.color = color;
            this.streak = streak;
            this.dust = new Particle.DustOptions(color, 1.4f);
            this.layers = layers;
        }
    }

    private HollowPurple() {}

    // ---------- from hollow purple.sk ----------

    /** a point where they aim, for lasts ticks. radius: how far it drags from. false: in spawn, or theirs is still up */
    static boolean blue(Player owner, long level, double range, double radius, int lasts) {
        if (busy(owner, Blue.class)) return false;
        Location eye = owner.getEyeLocation();
        RayTraceResult hit = eye.getWorld().rayTrace(eye, eye.getDirection(), range, FluidCollisionMode.NEVER, true, 0.6,
                entity -> entity instanceof LivingEntity && Enchants.enemy(owner, entity));
        double far = hit == null ? range : Math.max(1.5, hit.getHitPosition().distance(eye.toVector()) - (hit.getHitEntity() == null ? 1.2 : 0));
        Location at = eye.clone().add(eye.getDirection().multiply(far));
        if (Bounds.in(at, Bounds.SPAWN)) return false;
        Scenes.add(new Blue(owner, level, at, radius, lasts));
        return true;
    }

    /** a shot that goes off on the first thing it hits */
    static boolean red(Player owner, long level, double range, double speed, double radius, double force) {
        if (busy(owner, Red.class)) return false;
        Scenes.add(new Red(owner, level, range, speed, radius, force));
        return true;
    }

    /** charge: ticks until it's let go */
    static boolean purple(Player owner, long level, double range, double speed, double radius, int charge) {
        if (busy(owner, Purple.class)) return false;
        Scenes.add(new Purple(owner, level, range, speed, radius, Math.max(charge, 24)));
        return true;
    }

    private static boolean busy(Player owner, Class<? extends Technique> kind) {
        if (Bounds.in(owner.getLocation(), Bounds.SPAWN)) return true;
        for (Scene scene : running()) if (kind.isInstance(scene) && Enchants.same(((Technique) scene).owner, owner)) return true;
        return false;
    }

    // ---------- the ball ----------

    /** discs that always face whoever looks, one in front of the other and brighter to the middle: a ball of light from every side */
    private static final class Ball {
        /** pieces a disc is made of: each reaches from one of its 16 sides to the one across */
        private static final int PIECES = 8, STREAKS = 12;
        private static final float[] SHARES = {1, 0.88f, 0.72f, 0.52f, 0.34f};
        final List<TextDisplay> discs = new ArrayList<>();
        final List<BlockDisplay> streaks = new ArrayList<>();
        final Look look;
        float size;
        int age;

        Ball(Look look, Location at) {
            this.look = look;
            Location from = level(at);
            for (int layer = 0; layer < SHARES.length; layer++) for (int i = 0; i < PIECES; i++) {
                TextDisplay made = sheet(from, Color.fromRGB(look.layers[layer]), disc(layer, i, 0.02f));
                made.setBillboard(Display.Billboard.CENTER);
                discs.add(made);
            }
            for (int i = 0; i < STREAKS; i++) streaks.add(display(from, i % 3 == 0 ? Material.WHITE_CONCRETE : look.streak, streak(i, 0.02f), true));
        }

        static Location level(Location at) {
            Location from = at.clone();
            from.setYaw(0);
            from.setPitch(0);
            return from;
        }

        static Transformation disc(int layer, int i, float size) {
            float out = size * SHARES[layer];
            return flat(new Vector3f(0, 0, layer * 0.05f * size), new Quaternionf().rotateZ((float) Math.PI * i / PIECES), 2 * out * (float) Math.tan(Math.PI / 16), 2 * out);
        }

        /** around it every which way */
        Transformation streak(int i, float size) {
            Quaternionf plane = new Quaternionf().rotateY(i * 2.4f).rotateX(i * 1.3f);
            double angle = age * (0.22 + 0.03 * (i % 4)) + i * 1.9, length = 0.55;
            float out = size * (1.12f + 0.07f * (i % 3));
            Vector3f from = plane.transform(new Vector3f((float) Math.cos(angle) * out, 0, (float) Math.sin(angle) * out));
            Vector3f to = plane.transform(new Vector3f((float) Math.cos(angle + length) * out, 0, (float) Math.sin(angle + length) * out));
            return bar(from, to, size * 0.045f, size * 0.045f);
        }

        void size(float to, int ticks) {
            size = to;
            for (int i = 0; i < discs.size(); i++) glide(discs.get(i), disc(i / PIECES, i % PIECES, to), ticks);
        }

        /** every tick: the middle flickers and the streaks go around */
        void live() {
            age++;
            if (age % 2 != 0) return;
            for (int i = 0; i < streaks.size(); i++) glide(streaks.get(i), streak(i, size), 2);
            if (age % 4 != 0) return;
            int inner = SHARES.length - 1;
            float flicker = RANDOM.nextFloat(0.75f, 1.35f);
            for (int i = 0; i < PIECES; i++) {
                float out = size * SHARES[inner] * flicker;
                glide(discs.get(inner * PIECES + i), flat(new Vector3f(0, 0, inner * 0.05f * size), new Quaternionf().rotateZ((float) Math.PI * i / PIECES), 2 * out * (float) Math.tan(Math.PI / 16), 2 * out), 3);
            }
        }

        void move(Location to, int ticks) {
            Location at = level(to);
            for (Display each : discs) move(each, at, ticks);
            for (Display each : streaks) move(each, at, ticks);
        }

        private static void move(Display display, Location at, int ticks) {
            if (display.getTeleportDuration() != ticks) display.setTeleportDuration(ticks);
            display.teleport(at);
        }

        void remove() {
            discs.forEach(Entity::remove);
            streaks.forEach(Entity::remove);
        }
    }

    // ---------- what they share ----------

    private abstract static class Technique implements Scene {
        final Player owner;
        final long level;
        final World world;
        /** where it was cast: what a barrier between there and them stops */
        final Location origin;
        final List<Display> all = new ArrayList<>();
        int age;

        Technique(Player owner, long level) {
            this.owner = owner;
            this.level = level;
            world = owner.getWorld();
            origin = owner.getEyeLocation();
        }

        boolean here() {
            return owner.isOnline() && !owner.isDead() && owner.getWorld() == world;
        }

        /** in front of their right (1) or left (-1) hand */
        Location hand(int side, double out) {
            Location eye = owner.getEyeLocation();
            double yaw = Math.toRadians(eye.getYaw());
            return eye.add(eye.getDirection().multiply(out)).add(new Vector(-Math.cos(yaw), 0, -Math.sin(yaw)).multiply(0.55 * side)).subtract(0, 0.25, 0);
        }

        /** whoever it can hit with their middle that close */
        List<LivingEntity> enemies(Location at, double reach) {
            List<LivingEntity> found = new ArrayList<>();
            for (LivingEntity each : world.getNearbyLivingEntities(at, reach + 1)) {
                if (each instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                if (Enchants.enemy(owner, each) && each.getBoundingBox().getCenter().distance(at.toVector()) <= reach + 0.5 && !Shots.shielded(origin, each, owner)) found.add(each);
            }
            return found;
        }

        void hit(LivingEntity victim, String technique) {
            SkriptBridge.call("hollowPurpleHit", victim, owner, level, technique);
        }

        /** what's built within reach, the closest first */
        List<Block> built(Location at, double reach) {
            List<Block> found = new ArrayList<>();
            int around = (int) Math.ceil(reach), x = at.getBlockX(), y = at.getBlockY(), z = at.getBlockZ();
            for (int dx = -around; dx <= around; dx++) for (int dy = -around; dy <= around; dy++) for (int dz = -around; dz <= around; dz++) {
                if (dx * dx + dy * dy + dz * dz > reach * reach || !world.isChunkLoaded(x + dx >> 4, z + dz >> 4)) continue;
                Block block = world.getBlockAt(x + dx, y + dy, z + dz);
                if (!block.getType().isAir() && PlanetaryDevastation.takeable(block)) found.add(block);
            }
            found.sort(Comparator.comparingDouble(block -> block.getLocation().distanceSquared(at)));
            return found;
        }

        Quaternionf spun() {
            return new Quaternionf().rotateXYZ(RANDOM.nextFloat(6), RANDOM.nextFloat(6), RANDOM.nextFloat(6));
        }

        Vector anywhere() {
            Vector way = new Vector(RANDOM.nextGaussian(), RANDOM.nextGaussian(), RANDOM.nextGaussian());
            return way.lengthSquared() < 1e-6 ? new Vector(0, 1, 0) : way.normalize();
        }

        /** lightning off the ball */
        void crackle(Location at, double size, Color color) {
            Vector way = anywhere();
            bolt(at.clone().add(way.clone().multiply(size * 0.7)), at.clone().add(way.multiply(size * RANDOM.nextDouble(1.5, 2.2)).add(anywhere().multiply(size * 0.5))),
                    (float) Math.min(0.16, 0.05 + size * 0.03), Material.WHITE_CONCRETE, color, 3);
        }

        /** a ring that opens around that way and thins out */
        void ring(Location at, Vector way, float from, float to, Material material, int ticks) {
            Quaternionf turned = along(way.toVector3f());
            Location middle = Ball.level(at);
            int pieces = 22;
            for (int i = 0; i < pieces; i++) {
                BlockDisplay made = display(middle, i % 3 == 0 ? Material.WHITE_CONCRETE : material, arc(turned, i, pieces, from, 0.16f), true);
                all.add(made);
                Transformation open = arc(turned, i, pieces, to, 0.005f);
                later(() -> glide(made, open, ticks), 1);
                later(made::remove, ticks + 2);
            }
        }

        static Transformation arc(Quaternionf turned, int i, int pieces, float out, float thick) {
            double from = Math.PI * 2 * i / pieces, to = Math.PI * 2 * (i + 1.04) / pieces;
            return bar(turned.transform(new Vector3f((float) Math.cos(from) * out, (float) Math.sin(from) * out, 0)), turned.transform(new Vector3f((float) Math.cos(to) * out, (float) Math.sin(to) * out, 0)), thick, thick);
        }

        @Override
        public void remove() {
            all.forEach(Entity::remove);
        }
    }

    // ---------- blue ----------

    private static final class Blue extends Technique {
        /** ticks: flying out and closing. the most blocks it takes */
        private static final int FLY = 7, CLOSE = 7, MOST = 160;
        private static final float SIZE = 0.95f;
        final Location at;
        final double radius;
        final int lasts;
        final Ball ball;
        final List<Block> blocks;
        int taken;

        Blue(Player owner, long level, Location at, double radius, int lasts) {
            super(owner, level);
            this.at = Ball.level(at);
            this.radius = radius;
            this.lasts = lasts;
            ball = new Ball(Look.BLUE, hand(-1, 1));
            blocks = built(this.at, radius * 0.5);
            sound("minecraft:block.beacon.activate", 1.5, 1.6, origin, owner);
            sound("minecraft:entity.breeze.charge", 1.5, 0.7, origin, owner);
        }

        @Override
        public boolean tick() {
            age++;
            if (age == 2) {
                ball.size(SIZE, FLY);
                ball.move(at, FLY);
            }
            if (age <= FLY + 2) return false;
            int time = age - FLY - 2;
            if (time >= lasts) return close(time - lasts);
            ball.live();
            if (time % 2 == 0) drag();
            // hurts once a second
            if (time % 20 == 5) for (LivingEntity each : enemies(at, 3)) hit(each, "blue");
            gather();
            for (int i = 0; i < 5; i++) {
                Vector way = anywhere();
                double out = RANDOM.nextDouble(radius * 0.4, radius * 0.9);
                Location from = at.clone().add(way.clone().multiply(out));
                world.spawnParticle(Particle.DUST, from, 1, 0, 0, 0, 0, Look.BLUE.dust);
                world.spawnParticle(Particle.SOUL_FIRE_FLAME, from, 0, -way.getX(), -way.getY(), -way.getZ(), out * 0.06);
            }
            if (time % 5 == 0) crackle(at, SIZE, HollowPurple.BLUE);
            if (time % 10 == 1) {
                sound("minecraft:block.portal.ambient", 1.2, 1.6, at, owner);
                sound("minecraft:entity.breeze.inhale", 1.5, 0.6, at, owner);
            }
            return false;
        }

        void drag() {
            for (LivingEntity each : enemies(at, radius)) {
                Vector way = at.toVector().subtract(each.getBoundingBox().getCenter());
                double far = way.length();
                each.setGliding(false);
                if (far < 0.8) {
                    each.setVelocity(new Vector(0, 0.04, 0));
                    continue;
                }
                // harder the closer they are, but never past it
                double speed = Math.min(far * 0.35, 0.45 + 0.5 * (1 - far / radius));
                each.setVelocity(way.normalize().multiply(speed).add(new Vector(0, 0.06, 0)));
            }
        }

        /** a few blocks at a time come loose and spiral in. nothing built there: copies of the ground */
        void gather() {
            for (int i = 0; i < 3 && taken < Math.min(MOST, blocks.size()); i++) {
                Block block = blocks.get(taken++);
                // it could be gone by now
                if (block.getType().isAir() || !PlanetaryDevastation.takeable(block)) continue;
                if (block.getType().isOccluding()) spiral(loose(block));
                PlanetaryDevastation.take(block);
            }
            if (age % 3 != 0 || taken < Math.min(MOST, blocks.size())) return;
            double angle = RANDOM.nextDouble(Math.PI * 2), out = RANDOM.nextDouble(1, radius * 0.6);
            Block ground = world.getBlockAt(at.clone().add(Math.cos(angle) * out, 0, Math.sin(angle) * out));
            for (int down = 0; down < 6 && !ground.getType().isOccluding(); down++) ground = ground.getRelative(0, -1, 0);
            if (ground.getType().isOccluding()) spiral(loose(ground));
        }

        void spiral(BlockDisplay made) {
            all.add(made);
            Vector3f in = at.toVector().subtract(made.getLocation().toVector()).toVector3f();
            Vector3f side = new Vector3f(-in.z, 0, in.x);
            if (side.lengthSquared() > 1e-4f) side.normalize().mul(Math.min(2, in.length() * 0.4f));
            Transformation half = box(new Vector3f(in).mul(0.45f).add(side), spun(), new Vector3f(0.6f)), end = box(in, spun(), new Vector3f(0.05f));
            later(() -> glide(made, half, 6), 1);
            later(() -> glide(made, end, 5), 7);
            later(made::remove, 13);
        }

        boolean close(int time) {
            if (time == 0) {
                ball.size(0.02f, CLOSE);
                for (BlockDisplay each : ball.streaks) vanish(each, CLOSE);
                sound("minecraft:block.beacon.deactivate", 1.5, 1.8, at, owner);
                sound("minecraft:entity.breeze.wind_burst", 1.5, 1.4, at, owner);
                world.spawnParticle(Particle.DUST, at, 40, 0.8, 0.8, 0.8, 0, Look.BLUE.dust);
            }
            return time > CLOSE;
        }

        @Override
        public void remove() {
            super.remove();
            ball.remove();
        }
    }

    // ---------- red ----------

    private static final class Red extends Technique {
        /** ticks at their fingertip, and the blast */
        private static final int CHARGE = 12, AFTER = 26, DEBRIS = 70;
        final double range, speed, radius, force;
        final Ball ball;
        Location at;
        Vector way;
        double flown;
        Rubble rubble;
        int blown = -1;

        Red(Player owner, long level, double range, double speed, double radius, double force) {
            super(owner, level);
            this.range = range;
            this.speed = speed;
            this.radius = radius;
            this.force = force;
            at = hand(1, 1.3);
            ball = new Ball(Look.RED, at);
            sound("minecraft:block.respawn_anchor.charge", 1.5, 1.4, at, owner);
            sound("minecraft:item.firecharge.use", 1, 0.6, at, owner);
        }

        @Override
        public boolean tick() {
            age++;
            if (blown >= 0) return after(age - blown);
            ball.live();
            if (age <= CHARGE) {
                if (!here() || Bounds.in(owner.getLocation(), Bounds.SPAWN)) return true;
                at = hand(1, 1.3);
                ball.move(at, 1);
                if (age == 2) ball.size(0.34f, CHARGE - 3);
                Vector from = anywhere();
                world.spawnParticle(Particle.FLAME, at.clone().add(from), 0, -from.getX(), -from.getY(), -from.getZ(), 0.12);
                world.spawnParticle(Particle.DUST, at, 2, 0.3, 0.3, 0.3, 0, Look.RED.dust);
                if (age == CHARGE) {
                    way = owner.getEyeLocation().getDirection();
                    // from their eyes, so it goes where they aim
                    at = owner.getEyeLocation().add(way);
                    ball.size(0.6f, 3);
                    sound("minecraft:entity.blaze.shoot", 1.5, 0.6, at, owner);
                    sound("minecraft:entity.breeze.shoot", 1.5, 0.8, at, owner);
                }
                return false;
            }
            RayTraceResult hit = world.rayTrace(at, way, speed, FluidCollisionMode.NEVER, true, 0.7, entity -> entity instanceof LivingEntity && Enchants.enemy(owner, entity)
                    && !(entity instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)));
            Location next = hit == null ? at.clone().add(way.clone().multiply(speed)) : hit.getHitPosition().toLocation(world).subtract(way.clone().multiply(0.3));
            flown += speed;
            for (double back = 0; back < speed; back += 0.5) world.spawnParticle(Particle.DUST, next.clone().subtract(way.clone().multiply(back)), 2, 0.12, 0.12, 0.12, 0, Look.RED.dust);
            world.spawnParticle(Particle.FLAME, next, 4, 0.15, 0.15, 0.15, 0.03);
            if (Bounds.in(next, Bounds.SPAWN) || !next.isChunkLoaded()) return true;
            at = next;
            ball.move(at, 1);
            if (hit != null || flown >= range) blow();
            return false;
        }

        void blow() {
            blown = age;
            ball.size((float) radius * 0.7f, 4);
            for (LivingEntity each : enemies(at, radius)) {
                Vector away = each.getBoundingBox().getCenter().subtract(at.toVector());
                double far = away.length();
                if (away.setY(0).lengthSquared() < 0.05) away = way.clone().setY(0);
                if (away.lengthSquared() < 1e-4) away = new Vector(1, 0, 0);
                each.setGliding(false);
                hit(each, "red");
                if (!each.isDead()) each.setVelocity(away.normalize().multiply(force * (1 - 0.4 * Math.min(1, far / radius))).setY(0.6));
            }
            int thrown = 0;
            for (Block block : built(at, radius)) {
                // a ragged edge
                if (block.getLocation().add(0.5, 0.5, 0.5).distance(at) > radius - 1 && RANDOM.nextInt(3) == 0) continue;
                if (thrown < DEBRIS && block.getType().isOccluding() && RANDOM.nextInt(3) == 0) {
                    thrown++;
                    fling(loose(block));
                }
                PlanetaryDevastation.take(block);
            }
            rubble = new Rubble(at, radius);
            ring(at, new Vector(0, 1, 0), 0.6f, (float) radius * 1.6f, Material.RED_CONCRETE, 9);
            ring(at, way, 0.6f, (float) radius * 1.3f, Material.RED_CONCRETE, 8);
            for (int i = 0; i < 8; i++) crackle(at, radius * 0.6, HollowPurple.RED);
            world.spawnParticle(Particle.FLASH, at, 1, HollowPurple.RED);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 1);
            world.spawnParticle(Particle.GUST_EMITTER_LARGE, at, 1);
            world.spawnParticle(Particle.DUST, at, 90, radius * 0.4, radius * 0.4, radius * 0.4, 0, Look.RED.dust);
            world.spawnParticle(Particle.FLAME, at, 50, 0.3, 0.3, 0.3, 0.25);
            sound("minecraft:entity.generic.explode", 3, 0.7, at, owner);
            sound("minecraft:entity.warden.sonic_boom", 2, 1.3, at, owner);
            sound("minecraft:item.mace.smash_ground_heavy", 2.5, 0.8, at, owner);
        }

        void fling(BlockDisplay made) {
            all.add(made);
            Vector3f out = made.getLocation().toVector().subtract(at.toVector()).toVector3f();
            if (out.lengthSquared() < 0.01f) out.set(0, 1, 0);
            out.normalize().mul(RANDOM.nextFloat(4, 9));
            Transformation over = box(new Vector3f(out).mul(0.6f).add(0, RANDOM.nextFloat(1.5f, 4), 0), spun(), new Vector3f(0.8f)), down = box(new Vector3f(out.x, -2.5f, out.z), spun(), new Vector3f(0.4f));
            later(() -> glide(made, over, 7), 1);
            later(() -> glide(made, down, 10), 8);
            later(() -> vanish(made, 5), 19);
        }

        boolean after(int time) {
            rubble.tick(time);
            if (time == 5) {
                ball.size(0.02f, 6);
                for (BlockDisplay each : ball.streaks) vanish(each, 5);
            }
            if (time == 12) ball.remove();
            return time >= AFTER;
        }

        @Override
        public void remove() {
            super.remove();
            ball.remove();
            if (rubble != null) rubble.remove();
        }
    }

    // ---------- purple ----------

    private static final class Purple extends Technique {
        /** ticks: growing once it's let go, and fading */
        private static final int GROW = 6, FADE = 8;
        /** in front of them while it's charging: small enough to aim past */
        private static final float HELD = 0.75f;
        final double range, speed, radius;
        final int charge, merge;
        final Set<UUID> hit = new HashSet<>();
        Ball blue, red, purple;
        Location at;
        Vector way;
        double flown;
        int faded = -1;

        Purple(Player owner, long level, double range, double speed, double radius, int charge) {
            super(owner, level);
            this.range = range;
            this.speed = speed;
            this.radius = radius;
            this.charge = charge;
            merge = charge * 7 / 10;
            blue = new Ball(Look.BLUE, side(-1));
            red = new Ball(Look.RED, side(1));
            sound("minecraft:block.beacon.power_select", 2, 0.6, origin, owner);
            sound("minecraft:block.respawn_anchor.charge", 2, 0.6, origin, owner);
        }

        Location front() {
            Location eye = owner.getEyeLocation();
            return eye.add(eye.getDirection().multiply(2.4)).subtract(0, 0.15, 0);
        }

        /** blue at their left (-1), red at their right (1), around each other and closer until they're one */
        Location side(int side) {
            double share = Math.clamp((age - 8) / (double) (merge - 8), 0, 1), out = 1.5 * (1 - share * share), turn = share * share * Math.PI * 3;
            double yaw = Math.toRadians(owner.getEyeLocation().getYaw());
            Vector right = new Vector(-Math.cos(yaw), 0, -Math.sin(yaw));
            return front().add(right.multiply(Math.cos(turn) * out * side)).add(0, Math.sin(turn) * out * side, 0);
        }

        @Override
        public boolean tick() {
            age++;
            if (faded >= 0) return age - faded > FADE;
            if (age <= charge) return charging();
            return flying();
        }

        boolean charging() {
            if (!here() || Bounds.in(owner.getLocation(), Bounds.SPAWN)) return true;
            if (age % 5 == 1) owner.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 8, 3, false, false, false));
            Location front = front();
            if (age < merge) {
                Location left = side(-1), right = side(1);
                if (age == 2) {
                    blue.size(0.5f, 7);
                    red.size(0.5f, 7);
                }
                blue.live();
                red.live();
                blue.move(left, 1);
                red.move(right, 1);
                world.spawnParticle(Particle.DUST, left, 2, 0.25, 0.25, 0.25, 0, Look.BLUE.dust);
                world.spawnParticle(Particle.DUST, right, 2, 0.25, 0.25, 0.25, 0, Look.RED.dust);
                if (age > 10 && age % 3 == 0) bolt(left, right, 0.05f, Material.WHITE_CONCRETE, HollowPurple.PURPLE, 2);
                if (age % 6 == 0) sound("minecraft:block.beacon.ambient", 2, 0.8 + age * 0.03, front, owner);
                return false;
            }
            if (age == merge) {
                blue.remove();
                red.remove();
                purple = new Ball(Look.PURPLE, front);
                world.spawnParticle(Particle.FLASH, front, 1, HollowPurple.PURPLE);
                world.spawnParticle(Particle.DUST, front, 50, 0.6, 0.6, 0.6, 0, Look.PURPLE.dust);
                ring(front, owner.getEyeLocation().getDirection(), 0.4f, 3.2f, Material.PURPLE_CONCRETE, 7);
                sound("minecraft:entity.lightning_bolt.impact", 2, 0.6, front, owner);
                sound("minecraft:entity.warden.sonic_charge", 2.5, 1.2, front, owner);
                return false;
            }
            if (age == merge + 1) purple.size(HELD, Math.max(2, charge - merge - 2));
            purple.live();
            purple.move(front, 1);
            if (age % 2 == 0) crackle(front, HELD, HollowPurple.PURPLE);
            world.spawnParticle(Particle.DUST, front, 4, 0.6, 0.6, 0.6, 0, Look.PURPLE.dust);
            if (age == charge) {
                at = front;
                way = owner.getEyeLocation().getDirection();
                purple.size((float) radius, GROW);
                ring(front, way, 0.6f, (float) radius * 1.5f, Material.MAGENTA_CONCRETE, 8);
                world.spawnParticle(Particle.GUST_EMITTER_LARGE, front, 1);
                sound("minecraft:entity.warden.sonic_boom", 4, 0.6, front, owner);
                sound("minecraft:entity.generic.explode", 4, 0.5, front, owner);
                sound("minecraft:item.trident.thunder", 3, 0.7, front, owner);
            }
            return false;
        }

        boolean flying() {
            int time = age - charge;
            at = at.clone().add(way.clone().multiply(speed));
            flown += speed;
            double size = HELD + (radius - HELD) * Math.min(1, time / (double) GROW);
            if (flown >= range || Bounds.in(at, Bounds.SPAWN) || !at.isChunkLoaded() || at.getY() < world.getMinHeight()) {
                fade();
                return false;
            }
            purple.move(at, 1);
            purple.live();
            for (LivingEntity each : enemies(at, size)) {
                if (!hit.add(each.getUniqueId())) continue;
                each.setGliding(false);
                hit(each, "purple");
                if (!each.isDead()) each.setVelocity(way.clone().multiply(0.8).setY(0.35));
                world.spawnParticle(Particle.FLASH, each.getLocation().add(0, 1, 0), 1, HollowPurple.PURPLE);
            }
            // nothing's thrown: what it touches just isn't there anymore
            int seen = 0;
            for (Block block : built(at, size)) {
                if (seen++ % 8 == 0) world.spawnParticle(Particle.DUST, block.getLocation().add(0.5, 0.5, 0.5), 2, 0.3, 0.3, 0.3, 0, Look.PURPLE.dust);
                PlanetaryDevastation.take(block);
            }
            if (time % 2 == 0) crackle(at, size, HollowPurple.PURPLE);
            if (time % 5 == 0) {
                ring(at, way, (float) size, (float) size * 1.5f, Material.PURPLE_CONCRETE, 9);
                sound("minecraft:entity.breeze.idle_air", 3, 0.5, at, owner);
                sound("minecraft:entity.lightning_bolt.impact", 1.5, 0.7, at, owner);
            }
            if (time % 4 == 0) scorch(size);
            world.spawnParticle(Particle.DUST, at.clone().subtract(way.clone().multiply(size)), 14, size * 0.5, size * 0.5, size * 0.5, 0, Look.PURPLE.dust);
            world.spawnParticle(Particle.END_ROD, at, 5, size * 0.6, size * 0.6, size * 0.6, 0.05);
            return false;
        }

        /** lightning into the ground it goes over, and pieces of that come up */
        void scorch(double size) {
            for (int i = 0; i < 3; i++) {
                double angle = RANDOM.nextDouble(Math.PI * 2);
                Location from = at.clone().add(Math.cos(angle) * size, 0, Math.sin(angle) * size);
                RayTraceResult ground = world.rayTraceBlocks(from, new Vector(0, -1, 0), size + 4, FluidCollisionMode.NEVER, true);
                if (ground == null || ground.getHitBlock() == null) continue;
                Location where = ground.getHitPosition().toLocation(world);
                bolt(at.clone().add(anywhere().multiply(size * 0.6)), where, 0.14f, Material.WHITE_CONCRETE, HollowPurple.PURPLE, 4);
                if (!ground.getHitBlock().getType().isOccluding()) continue;
                BlockDisplay made = loose(ground.getHitBlock());
                all.add(made);
                Vector3f up = new Vector3f(RANDOM.nextFloat(-1.5f, 1.5f), RANDOM.nextFloat(1.5f, 4), RANDOM.nextFloat(-1.5f, 1.5f));
                Transformation high = box(up, spun(), new Vector3f(0.6f)), low = box(new Vector3f(up.x * 1.6f, -1, up.z * 1.6f), spun(), new Vector3f(0.4f));
                later(() -> glide(made, high, 7), 1);
                later(() -> glide(made, low, 8), 8);
                later(made::remove, 17);
            }
        }

        void fade() {
            faded = age;
            purple.size(0.02f, FADE - 1);
            for (BlockDisplay each : purple.streaks) vanish(each, FADE - 1);
            ring(at, way, (float) radius, (float) radius * 2, Material.MAGENTA_CONCRETE, FADE - 1);
            world.spawnParticle(Particle.FLASH, at, 1, HollowPurple.PURPLE);
            world.spawnParticle(Particle.DUST, at, 90, radius * 0.5, radius * 0.5, radius * 0.5, 0, Look.PURPLE.dust);
            sound("minecraft:block.beacon.deactivate", 3, 0.6, at, owner);
        }

        @Override
        public void remove() {
            super.remove();
            blue.remove();
            red.remove();
            if (purple != null) purple.remove();
        }
    }
}
