package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The dunk: a basketball on an arrow. On an enemy it puts up a hoop and dunks on them, anywhere else the hoop waits for
 * the first enemy on its court. The shooter is brought in for it, unless they're in spawn or there's no room.
 * The numbers and what it does to them are in dunk.sk (dunkHit). Main thread only.
 */
public final class Dunk {
    private static final Color ORANGE = Color.fromRGB(255, 130, 20);
    private static final Particle.DustOptions GLOW = new Particle.DustOptions(ORANGE, 1.3f);
    /** the rim over the ground, and how far in front of the pole */
    private static final float RIM = 3.55f, OUT = 0.75f, WIDE = 0.48f;
    /** how far the middle of the court is from the pole */
    private static final double COURT = 1.9;

    private Dunk() {}

    /** whoever's in the air for one can't be hurt */
    static final class Safe implements Listener {
        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent event) {
            for (Scene scene : running()) if (scene instanceof Hoop hoop && hoop.safe(event.getEntity())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    // ---------- the ball ----------

    private static final class Ball {
        final List<BlockDisplay> parts = new ArrayList<>();
        final float size;

        Ball(Location at, float size) {
            this.size = size;
            Location from = level(at);
            for (int i = 0; i < 5; i++) {
                BlockDisplay made = display(from, i < 3 ? Material.ORANGE_CONCRETE : Material.BLACK_CONCRETE, part(i, new Quaternionf(), 1), true);
                made.setTeleportDuration(1);
                parts.add(made);
            }
        }

        static Location level(Location at) {
            Location from = at.clone();
            from.setYaw(0);
            from.setPitch(0);
            return from;
        }

        /** three flat boxes across each other are nearly round, and two thin ones a bit bigger are the lines around it */
        Transformation part(int i, Quaternionf turned, float share) {
            float wide = size * share, flat = wide * 0.62f, line = wide * 1.03f, thin = wide * 0.06f;
            Vector3f shape = switch (i) {
                case 0 -> new Vector3f(flat, wide, wide);
                case 1 -> new Vector3f(wide, flat, wide);
                case 2 -> new Vector3f(wide, wide, flat);
                case 3 -> new Vector3f(thin, line, line);
                default -> new Vector3f(line, thin, line);
            };
            return box(new Vector3f(), turned, shape);
        }

        void move(Location to) {
            Location at = level(to);
            for (BlockDisplay each : parts) each.teleport(at);
        }

        void spin(Vector3f around, float angle, int ticks) {
            Quaternionf turned = new Quaternionf().rotateAxis(angle, around);
            for (int i = 0; i < parts.size(); i++) glide(parts.get(i), part(i, turned, 1), ticks);
        }

        void remove() {
            parts.forEach(Entity::remove);
        }
    }

    /** bounces next to them until they shoot it */
    static void hold(Player player, int ticks) {
        drop(player);
        Scenes.add(new Dribble(player, ticks));
    }

    static void drop(Player player) {
        for (Scene scene : running()) if (scene instanceof Dribble dribble && dribble.player.getUniqueId().equals(player.getUniqueId())) dribble.over = true;
    }

    private static final class Dribble implements Scene {
        final Player player;
        final int ticks;
        final Ball ball;
        boolean over;
        int age;

        Dribble(Player player, int ticks) {
            this.player = player;
            this.ticks = ticks;
            ball = new Ball(spot(), 0.42f);
        }

        Location spot() {
            Location at = player.getLocation();
            double yaw = Math.toRadians(at.getYaw()), high = Math.abs(Math.cos(age * Math.PI / 14)) * 0.95;
            Vector forward = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
            return at.add(forward.clone().multiply(0.7)).add(new Vector(-forward.getZ(), 0, forward.getX()).multiply(0.75)).add(0, 0.25 + high, 0);
        }

        @Override
        public boolean tick() {
            age++;
            if (over || age > ticks || !player.isOnline() || player.isDead()) return true;
            if (player.getWorld() != ball.parts.getFirst().getWorld()) return true;
            ball.move(spot());
            if (age % 3 == 0) ball.spin(new Vector3f(1, 0, 0), age * 0.2f, 3);
            if (age % 14 == 7) sound("minecraft:block.wool.fall", 0.8, 0.6, player.getLocation(), player);
            return false;
        }

        @Override
        public void remove() {
            ball.remove();
        }
    }

    /** the ball flies along on an arrow */
    static void carry(AbstractArrow arrow) {
        Scenes.add(new Flight(arrow));
    }

    private static final class Flight implements Scene {
        final AbstractArrow arrow;
        final Ball ball;
        int age;

        Flight(AbstractArrow arrow) {
            this.arrow = arrow;
            ball = new Ball(arrow.getLocation(), 0.6f);
        }

        @Override
        public boolean tick() {
            age++;
            if (!arrow.isValid() || arrow.isInBlock() || age > 200) return true;
            Location at = arrow.getLocation();
            ball.move(at);
            Vector way = arrow.getVelocity();
            Vector3f around = new Vector3f((float) way.getZ(), 0, (float) -way.getX());
            if (around.lengthSquared() < 1e-4f) around.set(1, 0, 0);
            if (age % 2 == 0) ball.spin(around.normalize(), age * 0.45f, 2);
            at.getWorld().spawnParticle(Particle.DUST, at, 3, 0.15, 0.15, 0.15, 0, GLOW);
            at.getWorld().spawnParticle(Particle.FLAME, at, 2, 0.1, 0.1, 0.1, 0.01);
            return false;
        }

        @Override
        public void remove() {
            ball.remove();
        }
    }

    // ---------- the hoop ----------

    /** a hoop facing whoever shot it. victim: dunked on right away, null: it waits ticks for one within radius. false: in spawn */
    static boolean hoop(Entity owner, long level, Location at, LivingEntity victim, double radius, int ticks) {
        Location middle = victim != null ? victim.getLocation() : at.clone();
        if (Bounds.in(middle, Bounds.SPAWN)) return false;
        Vector way = owner.getWorld() == middle.getWorld() ? owner.getLocation().toVector().subtract(middle.toVector()).setY(0) : new Vector(0, 0, 1);
        if (way.lengthSquared() < 0.01) way = new Vector(0, 0, 1);
        way.normalize();
        // in a wall it comes out of it
        if (victim == null && !middle.getBlock().getRelative(0, 1, 0).isPassable()) middle.add(way.clone().multiply(1.2));
        else if (victim == null && !middle.clone().subtract(way.clone().multiply(1.2)).add(0, 1.5, 0).getBlock().isPassable()) middle.add(way.clone().multiply(1.6));
        middle.setY(floor(middle, victim != null ? 4 : 12));
        Scenes.add(new Hoop(owner, level, middle, way, victim, radius, ticks));
        return true;
    }

    /** the ground under it. without any close, it hangs where it is */
    private static double floor(Location at, int most) {
        Block block = at.clone().add(0, 0.3, 0).getBlock();
        if (!block.isPassable()) return block.getY() + 1;
        for (int down = 0; down < most; down++) {
            block = block.getRelative(0, -1, 0);
            if (!block.isPassable()) return block.getY() + 1;
        }
        return at.getY() - 0.8;
    }

    private static final class Hoop implements Scene {
        /** ticks: the way up to the rim, the ball through it, and what's left after */
        private static final int JUMP = 12, SLAM = 3, AFTER = 34;
        final Entity owner;
        final long level;
        /** the middle of the court, the foot of the pole, and the way it faces */
        final Location court, pole;
        final Vector way;
        final World world;
        final Quaternionf turned;
        final double radius;
        final int waits;
        final List<BlockDisplay> all = new ArrayList<>(), net = new ArrayList<>();
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        BlockDisplay glass;
        LivingEntity victim;
        Player dunker;
        Ball ball;
        Rubble rubble;
        /** when it started dunking, less than 0 while it waits */
        int age, dunks = -1;

        Hoop(Entity owner, long level, Location court, Vector way, LivingEntity victim, double radius, int waits) {
            this.owner = owner;
            this.level = level;
            this.court = court;
            this.way = way;
            this.radius = radius;
            this.waits = waits;
            world = court.getWorld();
            court.setYaw(0);
            court.setPitch(0);
            pole = court.clone().subtract(way.clone().multiply(COURT));
            turned = new Quaternionf().rotateY((float) Math.atan2(way.getX(), way.getZ()));
            build();
            sound("minecraft:block.piston.extend", 1.5, 0.7, pole, owner);
            sound("minecraft:block.chain.place", 1.5, 0.8, pole, owner);
            if (victim != null) dunk(victim);
        }

        // ---------- putting it up ----------

        BlockDisplay add(Material material, Vector3f middle, Vector3f size, boolean light) {
            return add(material, box(turned.transform(new Vector3f(middle)), turned, size), light);
        }

        BlockDisplay line(Material material, Vector3f from, Vector3f to, float thick) {
            return add(material, bar(turned.transform(new Vector3f(from)), turned.transform(new Vector3f(to)), thick, thick), true);
        }

        /** all of it grows up out of the ground */
        BlockDisplay add(Material material, Transformation shown, boolean light) {
            Vector3f low = new Vector3f(shown.getTranslation());
            low.y = 0;
            BlockDisplay made = display(pole, material, new Transformation(low, shown.getLeftRotation(), new Vector3f(0.001f), new Quaternionf()), light);
            all.add(made);
            later(() -> glide(made, shown, 6), 1);
            return made;
        }

        void build() {
            Material white = Material.WHITE_CONCRETE, red = Material.RED_CONCRETE, orange = Material.ORANGE_CONCRETE;
            add(Material.BLACK_CONCRETE, new Vector3f(0, 1.9f, -0.75f), new Vector3f(0.22f, 3.8f, 0.22f), false);
            add(Material.BLACK_CONCRETE, new Vector3f(0, 0.12f, -0.75f), new Vector3f(0.9f, 0.24f, 0.9f), false);
            line(Material.BLACK_CONCRETE, new Vector3f(0, 3.7f, -0.75f), new Vector3f(0, 4.1f, 0), 0.16f);
            glass = add(Material.WHITE_STAINED_GLASS, new Vector3f(0, 4.25f, 0), new Vector3f(2.5f, 1.6f, 0.06f), true);
            frame(white, 4.25f, 2.5f, 1.6f, 0.1f);
            frame(red, 4.05f, 0.85f, 0.65f, 0.07f);
            for (int i = 0; i < 14; i++) line(orange, rim(i, WIDE, RIM), rim(i + 1.05, WIDE, RIM), 0.07f);
            line(orange, new Vector3f(0, RIM, 0), new Vector3f(0, RIM, OUT - WIDE), 0.09f);
            for (int i = 0; i < 24; i++) net.add(add(white, thread(i, 0.62f, 0.27f), true));
            // the court
            for (int i = 0; i < 28; i++) {
                double from = Math.PI * 2 * i / 28, to = Math.PI * 2 * (i + 1.04) / 28;
                Vector3f middle = new Vector3f(0, 0.06f, (float) COURT);
                float out = (float) radius;
                BlockDisplay made = line(i % 7 < 4 ? orange : white, new Vector3f((float) Math.cos(from) * out, 0, (float) Math.sin(from) * out).add(middle),
                        new Vector3f((float) Math.cos(to) * out, 0, (float) Math.sin(to) * out).add(middle), 0.08f);
                made.setGlowing(true);
                made.setGlowColorOverride(ORANGE);

            }
        }

        void frame(Material material, float middle, float wide, float high, float thick) {
            for (int side = -1; side <= 1; side += 2) {
                add(material, new Vector3f(side * wide / 2, middle, 0.05f), new Vector3f(thick, high + thick, 0.09f), true);
                add(material, new Vector3f(0, middle + side * high / 2, 0.05f), new Vector3f(wide, thick, 0.09f), true);
            }
        }

        static Vector3f rim(double i, float out, float up) {
            double angle = Math.PI * 2 * i / 14;
            return new Vector3f((float) Math.cos(angle) * out, up, (float) Math.sin(angle) * out + OUT);
        }

        /** the net: threads that cross on their way down. deep: how far it hangs, end: how narrow it gets */
        Transformation thread(int i, float deep, float end) {
            double place = (i / 2) * 14 / 12d, lean = i % 2 == 0 ? 1.5 : -1.5;
            return bar(turned.transform(rim(place, WIDE, RIM)), turned.transform(rim(place + lean, end, RIM - deep)), 0.022f, 0.022f);
        }

        // ---------- running ----------

        boolean safe(Entity entity) {
            return dunker != null && dunker.getUniqueId().equals(entity.getUniqueId()) && dunks >= 0 && age - dunks <= JUMP + SLAM + 14;
        }

        @Override
        public boolean tick() {
            age++;
            if (dunks < 0) return waiting();
            int time = age - dunks;
            if (rubble != null) rubble.tick(time - JUMP - SLAM);
            if (time <= JUMP) fly(time);
            if (time == JUMP) slam();
            if (time > JUMP && time < JUMP + SLAM && here(victim)) victim.setVelocity(new Vector(0, -1.6, 0));
            if (time == JUMP + SLAM) land();
            if (dunker != null && time <= JUMP + SLAM + 14) dunker.setFallDistance(0);
            if (time == JUMP + SLAM + AFTER - 9) for (BlockDisplay each : all) vanish(each, 8);
            return time >= JUMP + SLAM + AFTER;
        }

        boolean here(LivingEntity entity) {
            return entity != null && entity.isValid() && !entity.isDead() && entity.getWorld() == world;
        }

        boolean waiting() {
            if (age >= waits) {
                if (age == waits) for (BlockDisplay each : all) vanish(each, 8);
                return age >= waits + 9;
            }
            if (age % 3 == 0) {
                double angle = random.nextDouble(Math.PI * 2);
                world.spawnParticle(Particle.DUST, court.clone().add(Math.cos(angle) * radius, 0.2, Math.sin(angle) * radius), 1, 0.05, 0.2, 0.05, 0, GLOW);
            }
            if (age % 20 == 0) sound("minecraft:block.note_block.hat", 0.6, 1.2, court, owner);
            if (age < 8) return false;
            for (LivingEntity each : world.getNearbyLivingEntities(court, radius + 1, 4)) {
                Vector off = each.getLocation().toVector().subtract(court.toVector());
                if (off.getY() < -1.5 || off.getY() > 3.5 || off.setY(0).length() > radius + 0.3 || !Enchants.enemy(owner, each)) continue;
                if (each instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                dunk(each);
                break;
            }
            return false;
        }

        // ---------- the dunk ----------

        Location along(double out, double up) {
            return pole.clone().add(way.clone().multiply(out)).add(0, up, 0);
        }

        static boolean room(Location at) {
            return at.getBlock().isPassable() && at.clone().add(0, 1, 0).getBlock().isPassable();
        }

        void dunk(LivingEntity target) {
            victim = target;
            dunks = age;

            victim.setGliding(false);
            victim.leaveVehicle();
            Location under = along(COURT - 0.2, 0.1);
            if (room(under)) {
                under.setYaw(victim.getLocation().getYaw());
                under.setPitch(victim.getLocation().getPitch());
                victim.teleport(under);
            }
            victim.setVelocity(new Vector(0, 0.6, 0));

            // the shooter comes in from as far out as there's room
            if (owner instanceof Player player && player.isOnline() && !player.isDead() && player.getWorld() == world && !Bounds.in(player.getLocation(), Bounds.SPAWN)
                    && player.getGameMode() != GameMode.SPECTATOR && room(along(1.3, 2.3))) {
                for (double out = 6; out >= 3 && dunker == null; out -= 1) {
                    Location from = along(out, 0.3);
                    if (!room(from) || world.rayTraceBlocks(from.clone().add(0, 1, 0), way.clone().multiply(-1), out - 1.4, org.bukkit.FluidCollisionMode.NEVER, true) != null) continue;
                    from.setDirection(way.clone().multiply(-1).setY(0.25));
                    player.leaveVehicle();
                    player.setGliding(false);
                    puff(player.getLocation());
                    player.teleport(from);
                    puff(from);
                    dunker = player;
                }
            }
            ball = new Ball(carried(0), 0.55f);
            sound("minecraft:entity.breeze.jump", 2, 0.8, court, owner);
            sound("minecraft:entity.firework_rocket.launch", 1.5, 0.8, court, owner);
        }

        void puff(Location at) {
            world.spawnParticle(Particle.CLOUD, at.clone().add(0, 1, 0), 14, 0.3, 0.5, 0.3, 0.03);
            world.spawnParticle(Particle.DUST, at.clone().add(0, 1, 0), 14, 0.3, 0.6, 0.3, 0, GLOW);
        }

        /** over their raised hand. nobody there: it comes in by itself */
        Location carried(int time) {
            if (dunker != null && dunker.isOnline() && dunker.getWorld() == world) return dunker.getEyeLocation().add(way.clone().multiply(-0.45)).add(0, 0.75, 0);
            double share = time / (double) JUMP;
            return along(6 - (6 - OUT) * share, 1 + (RIM - 0.4) * share + Math.sin(share * Math.PI) * 1.4);
        }

        void fly(int time) {
            if (dunker != null && dunker.isOnline() && !dunker.isDead() && dunker.getWorld() == world) {
                double share = time / (double) JUMP;
                Vector to = along(1.3, 2.3).toVector().subtract(dunker.getLocation().toVector());
                // never all of what's left at once: they're further than the server knows
                to.multiply(1.0 / Math.max(3, JUMP + 1 - time));
                if (to.length() > 0.8) to.normalize().multiply(0.8);
                dunker.setVelocity(to.add(new Vector(0, 0.16 * (1 - share * 1.6), 0)));
            }
            if (here(victim)) {
                Vector hang = along(COURT - 0.2, 1.1).toVector().subtract(victim.getLocation().toVector());
                victim.setVelocity(hang.multiply(0.25));
            }
            Location at = carried(time);
            ball.move(at);
            if (time % 2 == 0) ball.spin(new Vector3f(1, 0, 0), time * 0.3f, 2);
            world.spawnParticle(Particle.FLAME, at, 8, 0.15, 0.15, 0.15, 0.03);
            world.spawnParticle(Particle.DUST, at, 8, 0.25, 0.25, 0.25, 0, GLOW);
        }

        /** through the rim: the net whips and the glass goes */
        void slam() {
            Location rim = along(OUT, RIM);
            for (BlockDisplay each : ball.parts) each.setTeleportDuration(SLAM);
            ball.move(along(COURT - 0.2, 0.4));
            for (int i = 0; i < net.size(); i++) {
                BlockDisplay each = net.get(i);
                Transformation down = thread(i, 1.05f, 0.2f), back = thread(i, 0.62f, 0.27f);
                glide(each, down, 2);
                later(() -> glide(each, back, 5), 4);
            }
            glass.remove();
            for (int i = 0; i < 18; i++) {
                Vector3f from = turned.transform(new Vector3f(random.nextFloat(-1.1f, 1.1f), random.nextFloat(3.6f, 4.9f), 0));
                Vector3f size = new Vector3f(random.nextFloat(0.15f, 0.5f), random.nextFloat(0.15f, 0.5f), 0.05f);
                Vector3f to = turned.transform(new Vector3f(random.nextFloat(-3, 3), 0.1f, random.nextFloat(-1.5f, 4))).add(from.x, 0, from.z);
                BlockDisplay made = display(pole, Material.WHITE_STAINED_GLASS, box(from, new Quaternionf(turned), size), true);
                all.add(made);
                Quaternionf spun = new Quaternionf().rotateXYZ(random.nextFloat(3), random.nextFloat(3), random.nextFloat(3));
                later(() -> glide(made, box(to, spun, size), 9), 1);
            }
            if (dunker != null && dunker.isOnline() && !dunker.isDead() && dunker.getWorld() == world) dunker.setVelocity(way.clone().multiply(0.25).setY(0.15));
            world.spawnParticle(Particle.FIREWORK, rim, 40, 0.2, 0.2, 0.2, 0.2);
            sound("minecraft:block.glass.break", 2.5, 0.7, rim, owner);
            sound("minecraft:block.anvil.land", 1, 1.4, rim, owner);
        }

        void land() {
            Location spot = along(COURT - 0.2, 0.2);
            if (here(victim) && Enchants.enemy(owner, victim)) SkriptBridge.call("dunkHit", victim, owner, level);
            rubble = new Rubble(spot, 3.2);
            List<BlockDisplay> wave = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                BlockDisplay made = display(spot, i % 2 == 0 ? Material.ORANGE_CONCRETE : Material.WHITE_CONCRETE, wave(i, 0.4f, 0.3f), true);
                wave.add(made);
                int index = i;
                later(() -> glide(made, wave(index, (float) radius + 1.4f, 0.02f), 8), 1);
            }
            removeLater(wave, 10);
            for (BlockDisplay each : ball.parts) each.setTeleportDuration(8);
            ball.move(along(COURT + 1.6, 1.4));
            later(() -> ball.move(along(COURT + 2.8, 0.3)), 8);
            world.spawnParticle(Particle.FLASH, spot, 1, ORANGE);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, spot, 1);
            world.spawnParticle(Particle.FLAME, spot, 60, 0.3, 0.2, 0.3, 0.18);
            world.spawnParticle(Particle.FIREWORK, spot.clone().add(0, 0.6, 0), 60, 0.2, 0.2, 0.2, 0.25);
            sound("minecraft:item.mace.smash_ground_heavy", 2.5, 0.8, spot, owner);
            sound("minecraft:entity.firework_rocket.large_blast", 2.5, 0.9, spot, owner);
            sound("minecraft:entity.firework_rocket.twinkle", 2.5, 1, spot, owner);
            sound("minecraft:block.bell.use", 2.5, 1.3, spot, owner);
        }

        static Transformation wave(int i, float out, float thick) {
            double from = Math.PI * 2 * i / 20, to = Math.PI * 2 * (i + 1.04) / 20;
            return bar(new Vector3f((float) Math.cos(from) * out, 0, (float) Math.sin(from) * out), new Vector3f((float) Math.cos(to) * out, 0, (float) Math.sin(to) * out), thick, thick);
        }

        @Override
        public void remove() {
            all.forEach(Entity::remove);
            if (ball != null) ball.remove();
            if (rubble != null) rubble.remove();
        }
    }
}
