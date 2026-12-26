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
import org.bukkit.entity.Projectile;

import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;

/**
 * The almighty push ultimate. The caster rises with a rinnegan behind them, then pushes down: everything below them
 * within the radius is crushed, however deep. Whoever's in the air goes down, the rest is thrown away as it rolls out over
 * the ground. Whoever hits a wall or the ground is hurt again.
 * <p>
 * What's built below them is really gone after, by the rules of planetary devastation. The ground itself stays, what lifts
 * of it is only copies. The numbers and what it does to them are in almighty push.sk
 * (almightyPushHit). Main thread only.
 */
public final class AlmightyPush {
    private static final Color VIOLET = Color.fromRGB(170, 120, 255);
    private static final Particle.DustOptions EYE = new Particle.DustOptions(VIOLET, 1.3f);
    private static final Material DARK = Material.BLACK_CONCRETE;

    private AlmightyPush() {}

    /** charge: ticks, height: blocks they rise, force: blocks a tick next to them, bottom: the lowest y. false: in spawn, or theirs is still going */
    static boolean cast(Player owner, long level, double radius, int charge, double height, double force, double bottom) {
        if (Bounds.in(owner.getLocation(), Bounds.SPAWN)) return false;
        for (Scene scene : running()) if (scene instanceof Push push && push.owner.getUniqueId().equals(owner.getUniqueId())) return false;
        Scenes.add(new Push(owner, level, radius, charge, height, force, bottom));
        return true;
    }

    private static final class Push implements Scene {
        /** ticks: it coming down, rolling out, how long after being thrown a wall still counts (the ground takes longer), and until it's all gone */
        private static final int FALL = 5, ROLL = 8, THROWN = 16, DROPPED = 40, AFTER = 50;
        private static final int SIDES = 20;
        /** no further than this is drawn */
        private static final double SEEN = 60;
        /** the most blocks that are seen flying off */
        private static final int DEBRIS = 140;
        final Player owner;
        final long level;
        final double radius, force, bottom;
        final int charge;
        final World world;
        final List<Part> eye = new ArrayList<>();
        final List<BlockDisplay> all = new ArrayList<>(), dome = new ArrayList<>();
        final Set<UUID> hit = new HashSet<>();
        final Map<LivingEntity, Thrown> thrown = new HashMap<>();
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        /** where they are when they push, where they rise to, and the ground under them (null: none above the bottom) */
        Location at, top, floor;
        int age, ring, debris;

        private record Thrown(Vector way, int until) {}

        Push(Player owner, long level, double radius, int charge, double height, double force, double bottom) {
            this.owner = owner;
            this.level = level;
            this.radius = radius;
            this.charge = Math.max(charge, 16);
            this.force = force;
            this.bottom = bottom;
            world = owner.getWorld();
            at = owner.getLocation();
            RayTraceResult roof = world.rayTraceBlocks(owner.getEyeLocation(), new Vector(0, 1, 0), height + 0.5, FluidCollisionMode.NEVER, true);
            top = at.clone().add(0, roof == null ? height : Math.max(0, roof.getHitPosition().getY() - owner.getEyeLocation().getY() - 0.5), 0);
            floor = under(at);
            owner.leaveVehicle();
            owner.setGliding(false);
            world.spawnParticle(Particle.GUST_EMITTER_SMALL, at, 1);
            sound("minecraft:entity.breeze.jump", 2, 0.6, at, owner);
            rinnegan();
            sound("minecraft:block.respawn_anchor.charge", 2, 0.5, at, owner);
            sound("minecraft:entity.warden.sonic_charge", 2, 0.7, at, owner);
        }

        // ---------- the eye ----------

        Location feet() {
            Location feet = owner.getLocation();
            feet.setPitch(0);
            return feet;
        }

        /** half its width, how far the lids open, the rings, and the round middle */
        private static final float WIDE = 4.4f, UPPER = 2.4f, LOWER = 2f, IRIS = 0.85f;
        private static final float[] RINGS = {IRIS, 1.5f, 2.2f, 2.9f, 3.6f};
        private static final Color LIGHT = Color.fromRGB(199, 183, 209), SHADE = Color.fromRGB(125, 102, 138), IRIS_COLOR = Color.fromRGB(174, 158, 196);
        /** its middle, behind and over them, looking down a little */
        private static final Vector3f MIDDLE = new Vector3f(0, 2.6f, -2.2f);
        private static final Quaternionf TILT = new Quaternionf().rotateX(0.3f);
        private static final int OPENS = 9;

        /** one piece of it, by how far the eye is open (0 to 1) */
        private record Part(Display display, Function<Float, Transformation> shape) {}

        static float upper(float x) {
            return UPPER * (1 - x * x / (WIDE * WIDE));
        }

        static float lower(float x) {
            return -LOWER * (1 - x * x / (WIDE * WIDE));
        }

        static boolean inside(float x, float y) {
            return Math.abs(x) < WIDE && y < upper(x) && y > lower(x);
        }

        /** how much of the way from inside the eye to outside is inside */
        static float cut(float x, float y, float x2, float y2) {
            float in = 0, out = 1;
            for (int i = 0; i < 8; i++) {
                float half = (in + out) / 2;
                if (inside(x + (x2 - x) * half, y + (y2 - y) * half)) in = half;
                else out = half;
            }
            return in;
        }

        /** a rinnegan like pain's, with its lids. it stays where they'll hang, so only they move */
        void rinnegan() {
            Location at = top.clone();
            at.setPitch(0);
            // the white of it, darker under the upper lid
            int columns = 42;
            float step = 2 * WIDE / columns;
            for (int i = 0; i < columns; i++) {
                float x = -WIDE + step * (i + 0.5f), high = upper(x), low = lower(x), edge = high - 0.3f * high;
                fill(at, LIGHT, x, (edge + low) / 2, step + 0.01f, edge - low + 0.01f, 0, 0.02f);
                fill(at, SHADE, x, (high + edge) / 2, step + 0.01f, high - edge, 0, 0.02f);
            }
            // the round middle: each flat piece reaches from one of 16 sides to the one across
            for (int i = 0; i < 8; i++) fill(at, IRIS_COLOR, 0, 0, 2 * IRIS * (float) Math.tan(Math.PI / 16), 2 * IRIS, (float) Math.PI * i / 8, 0.04f);
            fill(at, Color.WHITE, 0.95f, 0.02f, 0.5f, 0.14f, 0, 0.1f);
            for (int i = 0; i < 4; i++) {
                float turn = (float) Math.PI * i / 4;
                piece(at, open -> box(place(0, 0), new Quaternionf(TILT).rotateZ(turn), new Vector3f(0.3f * open, 0.125f * open, 0.22f)));
            }
            for (float out : RINGS) {
                int pieces = Math.max(24, Math.round(out * 18));
                for (int i = 0; i < pieces; i++) {
                    double from = Math.PI * 2 * i / pieces, to = Math.PI * 2 * (i + 1) / pieces;
                    float x = (float) Math.cos(from) * out, y = (float) Math.sin(from) * out, x2 = (float) Math.cos(to) * out, y2 = (float) Math.sin(to) * out;
                    boolean starts = inside(x, y), ends = inside(x2, y2);
                    if (!starts && !ends) continue;
                    // the lids cut it off
                    float share = starts && ends ? 1 : cut(starts ? x : x2, starts ? y : y2, starts ? x2 : x, starts ? y2 : y);
                    if (starts) line(at, x, y, x + (x2 - x) * share, y + (y2 - y) * share, 0.05f, 0.14f);
                    else line(at, x2, y2, x2 + (x - x2) * share, y2 + (y - y2) * share, 0.05f, 0.14f);
                }
            }
            // the lids, the upper one heavier, and lashes at the outer corner
            int pieces = 26;
            for (int i = 0; i < pieces; i++) {
                float x = -WIDE + 2 * WIDE * i / pieces, x2 = -WIDE + 2 * WIDE * (i + 1) / pieces;
                line(at, x, upper(x), x2, upper(x2), 0.2f + 0.12f * i / pieces, 0.18f);
                line(at, x, lower(x), x2, lower(x2), 0.1f, 0.18f);
            }
            line(at, WIDE - 0.3f, 0.02f, WIDE + 0.3f, 0.3f, 0.34f, 0.18f);
            line(at, WIDE + 0.2f, 0.28f, WIDE + 0.75f, 0.68f, 0.18f, 0.18f);
            line(at, WIDE - 0.25f, 0.3f, WIDE + 0.3f, 0.72f, 0.16f, 0.18f);
            line(at, WIDE - 0.55f, 0.55f, WIDE - 0.15f, 0.9f, 0.12f, 0.18f);
            later(() -> open(1), 1);
        }

        void open(float share) {
            for (Part each : eye) glide(each.display, each.shape.apply(share), OPENS);
        }

        /** a spot on the eye */
        static Vector3f place(float x, float y) {
            return TILT.transform(new Vector3f(x, y, 0)).add(MIDDLE);
        }

        void line(Location at, float x, float y, float x2, float y2, float wide, float deep) {
            piece(at, open -> {
                float tall = (y2 - y) * open, across = x2 - x;
                return box(place((x + x2) / 2, (y + y2) / 2 * open), new Quaternionf(TILT).rotateZ((float) Math.atan2(tall, across)), new Vector3f((float) Math.hypot(across, tall) + wide * 0.35f, wide, deep));
            });
        }

        void piece(Location at, Function<Float, Transformation> shape) {
            eye.add(new Part(display(at, DARK, shape.apply(0.02f), true), shape));
        }

        /** a flat piece in any color, on both sides of the eye */
        void fill(Location at, Color color, float x, float y, float wide, float high, float turn, float off) {
            for (int side = 0; side < 2; side++) {
                boolean back = side == 1;
                Function<Float, Transformation> shape = open -> {
                    Quaternionf turned = new Quaternionf(TILT).rotateZ(turn);
                    Vector3f middle = TILT.transform(new Vector3f(x, y * open, back ? -off : off)).add(MIDDLE);
                    if (back) turned.rotateY((float) Math.PI);
                    return flat(middle, turned, wide, high * open);
                };
                eye.add(new Part(sheet(at, color, shape.apply(0.02f)), shape));
            }
        }

        /** the first ground below there */
        Location under(Location from) {
            Block block = from.getBlock();
            // through what it's going to tear down
            while (block.getY() >= bottom - 1 && block.getY() > world.getMinHeight() && (block.isPassable() || PlanetaryDevastation.takeable(block))) block = block.getRelative(0, -1, 0);
            if (block.getY() < bottom - 1 || block.isPassable()) return null;
            return new Location(world, from.getX(), block.getY() + 1, from.getZ());
        }

        // ---------- running ----------

        @Override
        public boolean tick() {
            age++;
            if (age < charge) {
                if (!owner.isOnline() || owner.isDead() || owner.getWorld() != world || Bounds.in(owner.getLocation(), Bounds.SPAWN)) return true;
                gather();
            } else {
                int time = age - charge;
                if (time == 0) push();
                if (time <= FALL) fall(time);
                if (time == FALL) land();
                if (time > FALL && time <= FALL + ROLL) roll(time - FALL);
                walls();
                // back down without a scratch, unless they fly off
                if (owner.isOnline() && owner.getWorld() == world) owner.setFallDistance(0);
                if (time == FALL + ROLL + 1) for (BlockDisplay each : dome) thin(each, 8);
                if (time == FALL + ROLL + 14) dome.forEach(Entity::remove);
                if (time == 8) open(0.02f);
                if (time == 8 + OPENS) eye.forEach(each -> each.display.remove());
            }
            return age >= charge + AFTER;
        }

        /** they rise and hang there, and the stones under them lift */
        void gather() {
            Location feet = feet();
            // what keeps them from gliding is gone once they're up there
            if (owner.getCooldown(Material.ELYTRA) > 0) owner.setCooldown(Material.ELYTRA, 0);
            Vector to = top.toVector().subtract(feet.toVector()).multiply(0.2);
            if (to.length() > 1) to.normalize();
            owner.setVelocity(to.add(new Vector(0, 0.08, 0)));
            owner.setFallDistance(0);
            float share = age / (float) charge;
            for (int i = 0; i < 8; i++) {
                double angle = random.nextDouble(Math.PI * 2), out = radius * 0.7 * (1 - share) + 1.5;
                Location from = feet.clone().add(Math.cos(angle) * out, random.nextDouble(0.2, 2.5), Math.sin(angle) * out);
                world.spawnParticle(Particle.DUST, from, 1, 0.1, 0.1, 0.1, 0, EYE);
                world.spawnParticle(Particle.END_ROD, from, 0, -Math.cos(angle), 0, -Math.sin(angle), 0.18);
            }
            if (floor != null && age % 2 == 0 && age < charge - 6) {
                double angle = random.nextDouble(Math.PI * 2);
                stone(floor, Math.cos(angle) * random.nextDouble(1.5, 5), Math.sin(angle) * random.nextDouble(1.5, 5), charge - age);
            }
            if (age % 6 == 0) sound("minecraft:block.beacon.ambient", 2, 0.5 + share, feet, owner);
        }

        void stone(Location feet, double x, double z, int ticks) {
            Block ground = ground(feet, x, z);
            if (ground == null) return;
            float size = random.nextFloat(0.15f, 0.45f);
            Location from = ground.getLocation().add(0.5, 0.9, 0.5);
            BlockDisplay made = display(from, ground.getType(), box(new Vector3f(), new Quaternionf(), new Vector3f(size)), false);
            all.add(made);
            Vector3f up = new Vector3f(0, random.nextFloat(0.8f, 2.4f), 0), away = new Vector3f((float) x, 0, (float) z).normalize().mul((float) radius * 0.8f).add(0, 3, 0);
            later(() -> glide(made, box(up, spun(), new Vector3f(size)), ticks), 1);
            later(() -> glide(made, box(away, spun(), new Vector3f(0.05f)), ROLL + 2), ticks + 1);
        }

        Quaternionf spun() {
            return new Quaternionf().rotateXYZ(random.nextFloat(3), random.nextFloat(3), random.nextFloat(3));
        }

        /** the solid block they'd stand on there, null if there's none close */
        Block ground(Location from, double x, double z) {
            Block block = world.getBlockAt(from.clone().add(x, 1.5, z));
            for (int down = 0; down < 6; down++, block = block.getRelative(0, -1, 0)) if (block.getType().isOccluding()) return block.getRelative(0, 1, 0).isPassable() ? block : null;
            return null;
        }

        static Transformation panel(int row, int i, float out) {
            double up = row * 0.42 + 0.2, angle = Math.PI * 2 * (i + (row % 2) * 0.5) / SIDES;
            float flat = (float) Math.cos(up) * out, high = (float) Math.sin(up) * out;
            Quaternionf turned = new Quaternionf().rotateY((float) angle).rotateX((float) -up);
            return box(new Vector3f((float) Math.sin(angle) * flat, high, (float) Math.cos(angle) * flat), turned, new Vector3f((float) (2 * flat * Math.tan(Math.PI / SIDES)) + 0.02f, out * 0.42f, 0.04f));
        }

        void push() {
            at = owner.isOnline() && owner.getWorld() == world ? owner.getLocation() : top;
            at.setYaw(0);
            at.setPitch(0);
            floor = under(at);
            // rings that come down on the ground, wider and wider. drawn from down there, so both ends see them
            double deep = Math.min(SEEN, at.getY() - (floor == null ? bottom : floor.getY()));
            if (deep > 0) {
                Location low = at.clone().subtract(0, deep, 0);
                for (int each = 0; each < 3; each++) for (int i = 0; i < SIDES; i++) {
                    float out = (float) radius * (each + 1) / 3, from = (float) deep + 0.5f - each * 0.4f;
                    BlockDisplay made = display(low, (i + each) % 4 == 0 ? Material.LIGHT_GRAY_STAINED_GLASS : Material.WHITE_STAINED_GLASS, plate(i, 0.6f + each * 0.5f, from), true);
                    all.add(made);
                    dome.add(made);
                    Transformation down = plate(i, out, 0.4f);
                    later(() -> glide(made, down, FALL), 1);
                }
                for (double down = 0; down < deep; down += 1.5) {
                    double wide = 0.4 + down * 0.05;
                    world.spawnParticle(Particle.CLOUD, at.clone().subtract(0, down, 0), 4, wide, 0.3, wide, 0.02);
                    world.spawnParticle(Particle.DUST, at.clone().subtract(0, down, 0), 3, wide, 0.3, wide, 0, EYE);
                }
            }
            world.spawnParticle(Particle.FLASH, at, 1, Color.WHITE);
            world.spawnParticle(Particle.GUST_EMITTER_LARGE, at, 1);
            sound("minecraft:entity.warden.sonic_boom", 4, 0.5, at, owner);
            sound("minecraft:entity.breeze.wind_burst", 4, 0.5, at, owner);
        }

        /** a piece of a flat ring */
        static Transformation plate(int i, float out, float up) {
            double angle = Math.PI * 2 * i / SIDES;
            return box(new Vector3f((float) Math.sin(angle) * out, up, (float) Math.cos(angle) * out), new Quaternionf().rotateY((float) angle), new Vector3f((float) (2 * out * Math.tan(Math.PI / SIDES)) + 0.02f, 0.05f, out * 0.3f));
        }

        /** it reaches the ground and goes out over it */
        void land() {
            if (floor == null) return;
            Location at = floor;
            for (int row = 0; row < 3; row++) for (int i = 0; i < SIDES; i++) {
                BlockDisplay made = display(at, (i + row) % 4 == 0 ? Material.LIGHT_GRAY_STAINED_GLASS : Material.WHITE_STAINED_GLASS, panel(row, i, 0.6f), true);
                all.add(made);
                dome.add(made);
                Transformation full = panel(row, i, (float) radius);
                later(() -> glide(made, full, ROLL), 1);
            }
            Location middle = at.clone().add(0, 1, 0);
            world.spawnParticle(Particle.FLASH, middle, 1, Color.WHITE);
            world.spawnParticle(Particle.GUST_EMITTER_LARGE, middle, 1);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, middle, 1);
            for (int i = 0; i < 72; i++) {
                double angle = Math.PI * 2 * i / 72;
                world.spawnParticle(Particle.CLOUD, at.clone().add(0, 0.3, 0), 0, Math.cos(angle), 0.05, Math.sin(angle), radius * 0.11);
                if (i % 2 == 0) world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, at.clone().add(0, 0.3, 0), 0, Math.cos(angle), 0.08, Math.sin(angle), radius * 0.045);
            }
            sound("minecraft:entity.generic.explode", 4, 0.5, at, owner);
            sound("minecraft:item.mace.smash_ground_heavy", 4, 0.5, at, owner);
        }

        /** on its way down: whoever's in the air under them */
        void fall(int time) {
            double end = floor == null ? bottom : floor.getY();
            crush(at.getY() - (at.getY() - end) * time / FALL + 0.5, radius);
        }

        /** out over the ground, and through it to the bottom */
        void roll(int time) {
            double reach = radius * time / ROLL;
            tear(radius * (time - 1) / ROLL, reach);
            if (floor != null) for (; 1.8 + ring * 2.4 <= reach; ring++) lift(1.8 + ring * 2.4);
            crush(bottom, reach);
        }

        /** what's built in that ring goes, down to the bottom. some of it is seen flying off */
        void tear(double from, double to) {
            int around = (int) Math.ceil(to), x = at.getBlockX(), z = at.getBlockZ();
            for (int dx = -around; dx <= around; dx++) for (int dz = -around; dz <= around; dz++) {
                double out = Math.hypot(dx, dz);
                // a ragged edge
                if (out < from && from > 0 || out >= to || out > radius - 1.5 && random.nextInt(3) == 0) continue;
                int top = Math.min(at.getBlockY(), world.getHighestBlockYAt(x + dx, z + dz));
                for (int y = top; y >= bottom; y--) {
                    Block block = world.getBlockAt(x + dx, y, z + dz);
                    if (block.getType().isAir() || !PlanetaryDevastation.takeable(block)) continue;
                    if (debris < DEBRIS && block.getType().isOccluding() && random.nextInt(6) == 0) fling(block, dx, dz, Math.max(out, 0.5));
                    PlanetaryDevastation.take(block);
                }
            }
        }

        void fling(Block block, double x, double z, double out) {
            debris++;
            float size = random.nextFloat(0.5f, 1), far = random.nextFloat(5, 12);
            Vector3f way = new Vector3f((float) (x / out), 0, (float) (z / out)).mul(far);
            BlockDisplay made = loose(block);
            all.add(made);
            float high = random.nextFloat(1.5f, 5), low = (float) (bottom - block.getY() - 0.5);
            Transformation over = box(new Vector3f(way).mul(0.55f).add(0, high, 0), spun(), new Vector3f(size));
            Transformation down = box(new Vector3f(way).add(0, floor == null ? low : (float) (floor.getY() - block.getY() - 0.3), 0), spun(), new Vector3f(size * 0.7f));
            later(() -> glide(made, over, 7), 1);
            later(() -> glide(made, down, 10), 8);
            later(() -> vanish(made, 6), 20);
            if (debris % 6 == 0) world.spawnParticle(Particle.BLOCK, made.getLocation(), 12, 0.5, 0.5, 0.5, 0, block.getBlockData());
        }

        /** every enemy between them and that y, no further to the side than reach */
        void crush(double low, double reach) {
            for (Entity entity : world.getNearbyEntities(new BoundingBox(at.getX() - reach - 1, low, at.getZ() - reach - 1, at.getX() + reach + 1, at.getY() + 2, at.getZ() + reach + 1))) {
                Vector middle = entity.getBoundingBox().getCenter();
                double far = Math.hypot(middle.getX() - at.getX(), middle.getZ() - at.getZ());
                if (far > reach + 0.5 || entity.getLocation().getY() < bottom || same(entity) || !hit.add(entity.getUniqueId())) continue;
                Vector way = entity.getBoundingBox().getCenter().subtract(at.toVector()).setY(0);
                if (way.lengthSquared() < 0.01) way = new Vector(random.nextDouble(-1, 1), 0, random.nextDouble(-1, 1));
                if (way.lengthSquared() < 1e-6) way = new Vector(1, 0, 0);
                way.normalize();
                if (entity instanceof Projectile projectile) {
                    if (projectile.getShooter() instanceof Entity shooter && Enchants.enemy(owner, shooter)) projectile.setVelocity(way.multiply(1.5).setY(-1));
                    continue;
                }
                if (!(entity instanceof LivingEntity living) || !Enchants.enemy(owner, living) || Shots.shielded(at.clone().add(0, 1, 0), living, owner)) continue;
                if (living instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                living.setGliding(false);
                SkriptBridge.call("almightyPushHit", living, owner, level, false);
                if (living.isDead()) continue;
                double strength = force * (1 - 0.45 * Math.min(1, far / radius));
                boolean flies = world.rayTraceBlocks(living.getLocation().add(0, 0.1, 0), new Vector(0, -1, 0), 1.6, FluidCollisionMode.NEVER, true) == null;
                if (flies) {
                    way.multiply(0.35).setY(-1).normalize();
                    living.setVelocity(way.clone().multiply(strength));
                } else living.setVelocity(way.clone().multiply(strength).setY(0.55));
                thrown.put(living, new Thrown(way, age + (flies ? DROPPED : THROWN)));
            }
        }

        boolean same(Entity entity) {
            return entity.getUniqueId().equals(owner.getUniqueId());
        }

        /** a ring of the ground tips up and drops again */
        void lift(double out) {
            int pieces = (int) (Math.PI * 2 * out / 2.6);
            for (int i = 0; i < pieces; i++) {
                double angle = Math.PI * 2 * (i + random.nextDouble(-0.25, 0.25)) / pieces;
                Block ground = ground(floor, Math.sin(angle) * out, Math.cos(angle) * out);
                if (ground == null) continue;
                Location from = ground.getLocation().add(0.5, 0.7, 0.5);
                Vector3f size = new Vector3f(random.nextFloat(1, 1.7f), 0.55f, random.nextFloat(0.8f, 1.3f));
                Quaternionf rest = new Quaternionf().rotateY((float) angle), tipped = new Quaternionf(rest).rotateX(random.nextFloat(-1.1f, -0.5f));
                BlockDisplay made = display(from, ground.getType(), box(new Vector3f(), rest, size), false);
                all.add(made);
                float up = random.nextFloat(0.5f, 1.5f);
                later(() -> glide(made, box(new Vector3f(0, up, 0), tipped, size), 3), 1);
                later(() -> glide(made, box(new Vector3f(0, -0.6f, 0), rest, size), 8), 8);
                world.spawnParticle(Particle.BLOCK, from.add(0, 0.5, 0), 6, 0.5, 0.2, 0.5, 0, ground.getBlockData());
            }
        }

        /** thrown into something: that hurts too */
        void walls() {
            thrown.entrySet().removeIf(each -> {
                LivingEntity entity = each.getKey();
                if (age > each.getValue().until || !entity.isValid() || entity.isDead() || entity.getWorld() != world) return true;
                Location middle = entity.getBoundingBox().getCenter().toLocation(world);
                RayTraceResult wall = world.rayTraceBlocks(middle, each.getValue().way, (each.getValue().way.getY() < 0 ? entity.getHeight() : entity.getWidth()) / 2 + 0.7, FluidCollisionMode.NEVER, true);
                if (wall == null || wall.getHitBlock() == null) return false;
                SkriptBridge.call("almightyPushHit", entity, owner, level, true);
                Location where = wall.getHitPosition().toLocation(world);
                world.spawnParticle(Particle.BLOCK, where, 40, 0.5, 0.5, 0.5, 0, wall.getHitBlock().getBlockData());
                world.spawnParticle(Particle.EXPLOSION, where, 1);
                sound("minecraft:item.mace.smash_ground", 1.5, 0.7, where, owner);
                return true;
            });
        }

        /** thinner and thinner where it is */
        static void thin(BlockDisplay display, int ticks) {
            Transformation now = display.getTransformation();
            Vector3f size = now.getScale(), middle = now.getLeftRotation().transform(new Vector3f(size).mul(0.5f)).add(now.getTranslation());
            glide(display, box(middle, now.getLeftRotation(), new Vector3f(size.x, 0.001f, 0.001f)), ticks);
        }

        @Override
        public void remove() {
            eye.forEach(each -> each.display.remove());
            all.forEach(Entity::remove);
        }
    }
}
