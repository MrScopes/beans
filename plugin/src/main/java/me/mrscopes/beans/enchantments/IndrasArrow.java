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

import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The indra's arrow ultimate. A titan with wings of lightning rises behind the shooter and draws a bow of lightning
 * over them, then lets go: the arrow is a shot like any other (Shots: guards stop it or send it back) and where it
 * ends it bursts, with lightning striking there for a while after.
 * <p>
 * All of it is block displays. The titan's entities sit at the shooter and turn with them, their transformations put
 * them where they belong (Titan). Nothing here changes blocks.
 * The numbers are in indras arrow.sk. Main thread only.
 */
public final class IndrasArrow {
    static final String ID = "indras_arrow";
    /** how far over and in front of the shooter's feet it holds the bow: high enough to see under */
    private static final float BOW_UP = 4.5f, BOW_OUT = 1.8f, BACK = -2.6f;
    private static final float ARROW = 7;
    private static final Color CYAN = Color.fromRGB(90, 235, 255);
    private static final Particle.DustOptions SPARK = new Particle.DustOptions(CYAN, 1.4f), CHAKRA = new Particle.DustOptions(Color.fromRGB(150, 80, 255), 1.6f);
    private static final Material CORE = Material.WHITE_CONCRETE, SHELL = Material.LIGHT_BLUE_STAINED_GLASS;

    private IndrasArrow() {}

    // ---------- for the script ----------

    /** charge: ticks, speed: blocks a tick. false in spawn, or while they're drawing one already */
    static boolean cast(Player shooter, long level, int charge, double speed, double range) {
        if (Bounds.in(shooter.getLocation(), Bounds.SPAWN)) return false;
        if (Titan.busy(shooter)) return false;
        Scenes.add(new Susanoo(shooter, level, charge, speed, range));
        return true;
    }

    /** what happens where it ends. damage and strike: hearts, strikes: one a second */
    static void burst(Entity owner, long level, Location at, double radius, double damage, double strike, int strikes) {
        Scenes.add(new Storm(owner, level, at.clone(), radius, damage, strike, strikes));
    }

    /** a jagged line of lightning that's gone again in a moment. it isn't saved, so a stop in between leaves nothing */
    private static void bolt(Location from, Location to, float thick) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Vector3f end = to.toVector().subtract(from.toVector()).toVector3f(), last = new Vector3f();
        int pieces = Math.clamp(Math.round(end.length() / 1.4f), 2, 9);
        float off = Math.min(0.9f, end.length() * 0.12f);
        List<BlockDisplay> made = new ArrayList<>(pieces);
        for (int i = 1; i <= pieces; i++) {
            Vector3f next = new Vector3f(end).mul(i / (float) pieces);
            if (i < pieces) next.add(random.nextFloat(-off, off), random.nextFloat(-off, off), random.nextFloat(-off, off));
            BlockDisplay piece = display(from, CORE, bar(last, next, thick, thick), true);
            piece.setGlowing(true);
            piece.setGlowColorOverride(CYAN);
            made.add(piece);
            from.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, from.clone().add(next.x, next.y, next.z), 2, 0.1, 0.1, 0.1, 0.02);
            last = next;
        }
        removeLater(made, random.nextInt(3, 6));
    }

    // ---------- the titan ----------

    private static final class Susanoo extends Titan {
        final double speed, range;
        final List<BlockDisplay> feathers = new ArrayList<>(), arrow = new ArrayList<>();
        BlockDisplay drawing, forearm, string, stringBelow;

        Susanoo(Player shooter, long level, int charge, double speed, double range) {
            super(shooter, level, charge, BACK);
            this.speed = speed;
            this.range = range;
            raise();
            hold();
            sound("minecraft:block.beacon.power_select", 2, 0.6, shooter.getLocation(), shooter);
            sound("minecraft:entity.warden.emerge", 1.2, 1.6, shooter.getLocation(), shooter);
        }

        @Override
        Location grip() {
            return shooter.getLocation().add(feet().getDirection().multiply(BOW_OUT)).add(0, BOW_UP, 0);
        }

        void raise() {
            Material skin = Material.AMETHYST_BLOCK, cloth = Material.PURPLE_WOOL, plate = Material.PURPLE_CONCRETE;
            // the skirt's pleats and the belt
            for (int i = -2; i <= 2; i++) piece(cloth, i * 0.72f, 1.25f, 0, 0.85f, 2.6f, 1.2f - Math.abs(i) * 0.12f, i * 0.13f);
            piece(plate, 0, 2.6f, 0, 2.5f, 0.45f, 1.5f, 0);
            piece(skin, 0, 3.5f, 0, 2.1f, 1.6f, 1.2f, 0);
            piece(skin, 0, 4.9f, 0, 3, 1.5f, 1.45f, 0);
            for (int side = -1; side <= 1; side += 2) {
                // the robe's collar, shoulders and their plates
                piece(plate, side * 0.55f, 4.6f, 0.72f, 0.45f, 2.3f, 0.16f, -side * 0.42f);
                piece(skin, side * 1.95f, 5.2f, 0, 1.3f, 1.25f, 1.4f, -side * 0.35f);
                piece(plate, side * 2.05f, 5.85f, 0, 1.6f, 0.3f, 1.7f, -side * 0.35f);
                // eyes, and the horns around its head
                piece(Material.SEA_LANTERN, side * 0.3f, 6.95f, 0.66f, 0.34f, 0.15f, 0.08f, side * 0.25f);
                piece(plate, side * 0.6f, 7.7f, 0, 0.24f, 0.95f, 0.3f, -side * 0.45f);
                piece(plate, side * 0.24f, 7.85f, 0.35f, 0.2f, 0.8f, 0.24f, -side * 0.15f);
                piece(plate, side * 0.62f, 6.4f, 0.1f, 0.2f, 1.3f, 1, side * 0.1f);
            }
            piece(skin, 0, 6.8f, 0, 1.25f, 1.4f, 1.25f, 0);
            piece(plate, 0, 6.3f, 0.6f, 0.75f, 0.45f, 0.2f, 0);

            // the arm that holds the bow, and the one that draws it
            part(body, feet(), skin, bar(new Vector3f(2, 5.1f, BACK), new Vector3f(0.1f, BOW_UP, BOW_OUT - 0.2f), 0.75f, 0.75f), true);
            drawing = part(body, feet(), skin, upper(0), true);
            forearm = part(body, feet(), skin, fore(0), true);

            // wings: a white feather in a blue one, five on each side
            for (int side = -1; side <= 1; side += 2) for (int i = 0; i < 5; i++) {
                feathers.add(part(body, feet(), CORE, feather(side, i, 1, 0.5f), true));
                feathers.add(part(body, feet(), SHELL, feather(side, i, 1.12f, 1), true));
            }
        }

        static Transformation feather(int side, int index, float longer, float wide) {
            double angle = Math.toRadians(-12 + index * 21);
            float length = (3.4f + index * 0.65f) * longer;
            Vector3f from = new Vector3f(side * 0.7f, 5.1f, BACK - 0.9f);
            Vector3f to = new Vector3f(from).add((float) (side * Math.cos(angle) * length), (float) (Math.sin(angle) * length), -0.9f - index * 0.15f);
            return bar(from, to, 0.6f * wide, 0.45f * wide);
        }

        /** the hand on the string, from the grip back past its chest */
        static Vector3f hand(float drawn) {
            return new Vector3f(-0.15f, BOW_UP, BOW_OUT - 0.4f - 2.6f * drawn);
        }

        static Vector3f elbow(float drawn) {
            return new Vector3f(-2.4f, 4.9f, BACK + 1.6f * (1 - drawn) - 0.4f);
        }

        static Transformation upper(float drawn) {
            return bar(new Vector3f(-2, 5.1f, BACK), elbow(drawn), 0.75f, 0.75f);
        }

        static Transformation fore(float drawn) {
            return bar(elbow(drawn), hand(drawn), 0.6f, 0.6f);
        }

        /** the bow: two long blades of light bent back, a string, and the arrow through the middle */
        void hold() {
            for (int side = -1; side <= 1; side += 2) for (int i = 0; i < 4; i++) {
                Vector3f from = curve(side, i), to = curve(side, i + 1);
                float wide = 0.34f - i * 0.07f;
                BlockDisplay core = part(held, grip(), CORE, bar(from, to, wide * 0.6f, wide), true);
                core.setGlowing(true);
                core.setGlowColorOverride(CYAN);
                part(held, grip(), SHELL, bar(from, to, wide * 1.4f, wide * 1.9f), true);
            }
            string = part(held, grip(), CORE, string(1, 0), true);
            stringBelow = part(held, grip(), CORE, string(-1, 0), true);
            for (int i = 0; i < 4; i++) arrow.add(part(held, grip(), i % 2 == 0 ? CORE : SHELL, arrow(i, 0.25f), true));
        }

        static Vector3f curve(int side, int i) {
            return new Vector3f(0, side * i * 0.85f, 0.3f - i * i * 0.13f);
        }

        static Transformation string(int side, float drawn) {
            return bar(curve(side, 4), new Vector3f(0, 0, -0.4f - 2.6f * drawn), 0.05f, 0.05f);
        }

        /** shaft and head, each white in blue. it grows forward as it's drawn */
        static Transformation arrow(int part, float drawn) {
            float back = -0.4f - 2.6f * drawn, tip = back + 1.5f + (ARROW - 1.5f) * drawn;
            float shell = part % 2 == 0 ? 1 : 1.9f;
            return part < 2 ? bar(new Vector3f(0, 0, back), new Vector3f(0, 0, tip), 0.17f * shell, 0.17f * shell) : head(new Vector3f(0, 0, tip), 0.55f * shell);
        }

        static Transformation head(Vector3f tip, float size) {
            return box(tip, new Quaternionf().rotateX(0.7854f), new Vector3f(0.14f + size * 0.12f, size, size));
        }

        @Override
        void draw(float drawn) {
            if (age > 10 && age % 5 == 0) {
                glide(drawing, upper(drawn), 5);
                glide(forearm, fore(drawn), 5);
                glide(string, string(1, drawn), 5);
                glide(stringBelow, string(-1, drawn), 5);
                for (int i = 0; i < arrow.size(); i++) glide(arrow.get(i), arrow(i, Math.max(0.25f, drawn)), 5);
                flap();
            }
            crackle(drawn);
        }

        /** the feathers flicker */
        void flap() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < feathers.size(); i += 2) {
                float longer = random.nextFloat(0.85f, 1.25f);
                int side = i < feathers.size() / 2 ? -1 : 1, index = i / 2 % 5;
                glide(feathers.get(i), feather(side, index, longer, 0.5f), 4);
                glide(feathers.get(i + 1), feather(side, index, longer * 1.12f, 1), 4);
            }
        }

        void crackle(float drawn) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            Location grip = grip();
            if (age % 3 == 0) {
                Location from = random.nextBoolean() ? grip : feet().add(random.nextDouble(-2, 2), random.nextDouble(3, 7), random.nextDouble(-2, 2));
                double far = 3 + 4 * drawn;
                bolt(from, from.clone().add(random.nextDouble(-far, far), random.nextDouble(-far * 0.4, far), random.nextDouble(-far, far)), 0.06f + 0.05f * drawn);
            }
            // chakra running in to the bow
            for (int i = 0; i < 3; i++) {
                Vector way = new Vector(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
                Location from = grip.clone().add(way.clone().multiply(3));
                grip.getWorld().spawnParticle(Particle.END_ROD, from, 0, -way.getX(), -way.getY(), -way.getZ(), 0.22);
            }
            grip.getWorld().spawnParticle(Particle.DUST, feet().add(0, 3, 0).subtract(feet().getDirection().multiply(2.6)), 4, 1.4, 2.2, 0.8, 0, CHAKRA);
            if (age % 8 == 0) {
                sound("minecraft:entity.bee.loop_aggressive", 0.5, 0.8 + drawn, grip, shooter);
                sound("minecraft:block.beacon.ambient", 1.5, 0.8 + drawn, grip, shooter);
            }
            if (age % 16 == 0) sound("minecraft:entity.lightning_bolt.impact", 0.5, 1.4 + drawn * 0.5, grip, shooter);
        }

        /** the shot leaves from their eyes, so it goes right where they look. it's only drawn from the bow */
        @Override
        void release() {
            Location eye = shooter.getEyeLocation(), from = grip();
            World world = eye.getWorld();
            Shots.Shot shot = new Shots.Shot(ID, shooter, level, eye);
            shot.range = range;
            shot.size = 0.6;
            Shots.shoot(shot, eye.getDirection(), speed);
            Scenes.add(new Flight(shot, from.toVector().subtract(eye.toVector())));

            for (BlockDisplay each : arrow) each.remove();
            held.removeAll(arrow);
            for (BlockDisplay each : held) vanish(each, 5);
            world.spawnParticle(Particle.FLASH, from, 1, Color.WHITE);
            world.spawnParticle(Particle.ELECTRIC_SPARK, from, 60, 0.6, 0.6, 0.6, 0.6);
            sound("minecraft:entity.lightning_bolt.thunder", 2.5, 1.5, from, shooter);
            sound("minecraft:item.trident.thunder", 2, 1.3, from, shooter);
            sound("minecraft:entity.warden.sonic_boom", 1.5, 1.5, from, shooter);
        }
    }

    // ---------- the arrow ----------

    private static final class Flight implements Scenes.Scene {
        final Shots.Shot shot;
        final List<BlockDisplay> arrow = new ArrayList<>();
        /** from the shot to where it's drawn, less and less over the first blocks */
        private static final double JOIN = 16;
        final Entity shooter;
        final Vector off;
        Location last;

        Flight(Shots.Shot shot, Vector off) {
            this.shot = shot;
            this.off = off;
            shooter = shot.owner;
            last = drawn();
            for (int i = 0; i < 4; i++) {
                float shell = i % 2 == 0 ? 1 : 1.9f;
                Transformation shown = i < 2 ? bar(new Vector3f(0, 0, -ARROW), new Vector3f(), 0.2f * shell, 0.2f * shell) : Susanoo.head(new Vector3f(), 0.7f * shell);
                BlockDisplay made = display(last, i % 2 == 0 ? CORE : SHELL, shown, true);
                made.setTeleportDuration(1);
                if (i % 2 == 0) {
                    made.setGlowing(true);
                    made.setGlowColorOverride(CYAN);
                }
                arrow.add(made);
            }
        }

        Location drawn() {
            Location at = shot.location();
            // sent back it isn't from the bow anymore
            return shot.owner != shooter ? at : at.add(off.clone().multiply(Math.max(0, 1 - shot.travelled / JOIN)));
        }

        @Override
        public boolean tick() {
            if (shot.over) return true;
            Location at = drawn();
            for (BlockDisplay each : arrow) each.teleport(at);
            double far = last.distance(at);
            // a counter puts it somewhere else
            if (far > 0.01 && far < shot.velocity.length() * 2) {
                World world = at.getWorld();
                BlockDisplay trail = display(last, SHELL, bar(new Vector3f(), new Vector3f(0, 0, (float) far), 0.32f, 0.32f), true);
                Scenes.later(() -> glide(trail, bar(new Vector3f(), new Vector3f(0, 0, (float) far), 0.001f, 0.001f), 9), 2);
                removeLater(List.of(trail), 13);
                for (double done = 0; done < far; done += 0.7) {
                    Location point = last.clone().add(at.toVector().subtract(last.toVector()).multiply(done / far));
                    world.spawnParticle(Particle.DUST, point, 1, 0.12, 0.12, 0.12, 0, SPARK);
                    world.spawnParticle(Particle.ELECTRIC_SPARK, point, 1, 0.2, 0.2, 0.2, 0.05);
                }
                ThreadLocalRandom random = ThreadLocalRandom.current();
                if (shot.age % 2 == 0) bolt(at, last.clone().add(random.nextDouble(-3, 3), random.nextDouble(-3, 3), random.nextDouble(-3, 3)), 0.08f);
                sound("minecraft:item.trident.return", 1.2, 0.6, at, shot.owner);
            }
            last = at;
            return false;
        }

        @Override
        public void remove() {
            arrow.forEach(Entity::remove);
        }
    }

    // ---------- where it lands ----------

    private static final class Storm implements Scenes.Scene {
        /** ticks: the burst opening up, and closing again */
        private static final int OPEN = 4, CLOSE = 12;
        final Entity owner;
        final Location at;
        final World world;
        final long level;
        final double radius, strike;
        final int lasts;
        final List<BlockDisplay> spikes = new ArrayList<>(), light = new ArrayList<>();
        final Rubble rubble;
        int age;

        Storm(Entity owner, long level, Location at, double radius, double damage, double strike, int strikes) {
            this.owner = owner;
            this.level = level;
            at.setYaw(0);
            at.setPitch(0);
            this.at = at;
            world = at.getWorld();
            this.radius = radius;
            this.strike = strike;
            lasts = strikes * 20 + 1;
            for (LivingEntity entity : enemies()) {
                hurt(entity, damage, true);
                Vector away = entity.getLocation().toVector().subtract(at.toVector()).setY(0);
                if (away.lengthSquared() > 0.01) away.normalize();
                entity.setVelocity(away.multiply(0.8).setY(0.5));
            }
            rubble = new Rubble(at, radius);
            open();
        }

        List<LivingEntity> enemies() {
            List<LivingEntity> found = new ArrayList<>();
            for (LivingEntity entity : world.getNearbyLivingEntities(at, radius + 1)) {
                if (entity.getBoundingBox().getCenter().distance(at.toVector()) > radius + 0.5) continue;
                if (entity instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                if (Enchants.enemy(owner, entity) && !Shots.shielded(at, entity, owner)) found.add(entity);
            }
            return found;
        }

        /** burst: the arrow itself, not a strike after it. what else that does is in the script */
        void hurt(LivingEntity entity, double damage, boolean burst) {
            SkriptBridge.call("damage", entity, owner, damage, ID, true, false);
            if (!entity.isDead()) SkriptBridge.call("indrasArrowHit", entity, level, burst);
        }

        /** spikes of light out of one point, a ball of it, and the ground thrown up (only copies: nothing's broken) */
        void open() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < 26; i++) {
                Vector3f way = new Vector3f((float) random.nextGaussian(), (float) Math.abs(random.nextGaussian()) * 0.9f, (float) random.nextGaussian()).normalize();
                float length = (float) radius * random.nextFloat(0.7f, 1.35f), wide = random.nextFloat(0.16f, 0.42f);
                for (int shell = 0; shell < 2; shell++) {
                    BlockDisplay spike = display(at, shell == 0 ? CORE : SHELL, bar(new Vector3f(), new Vector3f(way).mul(0.1f), 0.01f, 0.01f), true);
                    spikes.add(spike);
                    Transformation full = bar(new Vector3f(), new Vector3f(way).mul(length * (1 + shell * 0.08f)), wide * (1 + shell), wide * (1 + shell));
                    Scenes.later(() -> glide(spike, full, OPEN), 1);
                }
            }
            for (int i = 0; i < 3; i++) light.add(display(at, i == 0 ? Material.WHITE_STAINED_GLASS : SHELL, ball(i, 0.2f), true));

            world.spawnParticle(Particle.FLASH, at, 2, Color.WHITE);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 2, radius * 0.3, 0.5, radius * 0.3);
            world.spawnParticle(Particle.ELECTRIC_SPARK, at, 250, radius * 0.4, radius * 0.3, radius * 0.4, 1);
            world.spawnParticle(Particle.END_ROD, at, 90, 0.3, 0.3, 0.3, radius * 0.06);
            sound("minecraft:entity.lightning_bolt.thunder", 5, 0.8, at, owner);
            sound("minecraft:entity.lightning_bolt.impact", 4, 0.6, at, owner);
            sound("minecraft:entity.generic.explode", 4, 0.7, at, owner);
            sound("minecraft:entity.warden.sonic_boom", 3, 0.7, at, owner);
        }

        Transformation ball(int i, float size) {
            return box(new Vector3f(), new Quaternionf().rotateXYZ(i * 0.8f, i * 0.6f, i * 0.4f), new Vector3f(size * (1 + i * 0.15f)));
        }

        void strikeDown(Location to) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            bolt(to.clone().add(random.nextDouble(-3, 3), 13, random.nextDouble(-3, 3)), to, 0.16f);
            world.spawnParticle(Particle.ELECTRIC_SPARK, to, 14, 0.3, 0.3, 0.3, 0.3);
        }

        @Override
        public boolean tick() {
            age++;
            ThreadLocalRandom random = ThreadLocalRandom.current();
            if (age == 1) for (int i = 0; i < light.size(); i++) glide(light.get(i), ball(i, (float) radius * 0.9f), OPEN);
            rubble.tick(age);
            if (age == 2 + OPEN) {
                for (BlockDisplay each : spikes) {
                    // thinner and thinner, but as long as it was
                    Transformation now = each.getTransformation();
                    Vector3f size = now.getScale(), middle = now.getLeftRotation().transform(new Vector3f(size).mul(0.5f)).add(now.getTranslation());
                    glide(each, box(middle, now.getLeftRotation(), new Vector3f(0.001f, 0.001f, size.z)), CLOSE);
                }
                for (BlockDisplay each : light) vanish(each, 6);
            }
            if (age == 3 + OPEN + CLOSE) {
                spikes.forEach(Entity::remove);
                light.forEach(Entity::remove);
            }

            // how far it reaches
            if (age % 2 == 0) for (int i = 0; i < 24; i++) {
                double angle = Math.PI * 2 * i / 24 + age * 0.05, out = radius * Math.min(1, age / 5d);
                world.spawnParticle(Particle.DUST, at.getX() + Math.cos(angle) * out, at.getY() + 0.2, at.getZ() + Math.sin(angle) * out, 1, 0.05, 0.1, 0.05, 0, SPARK);
            }
            if (age % 4 == 0) {
                double angle = random.nextDouble(Math.PI * 2), out = radius * Math.sqrt(random.nextDouble());
                Location to = at.clone().add(Math.cos(angle) * out, 0, Math.sin(angle) * out);
                if (age % 8 == 0) strikeDown(to);
                else bolt(at, to.add(0, random.nextDouble(0.2, 2), 0), 0.08f);
            }
            if (age % 20 == 0) {
                sound("minecraft:entity.lightning_bolt.impact", 2, random.nextDouble(0.9, 1.3), at, owner);
                if (owner.isValid()) for (LivingEntity entity : enemies()) {
                    strikeDown(entity.getLocation());
                    hurt(entity, strike, false);
                }
            }
            return age >= Math.max(lasts, 24);
        }

        @Override
        public void remove() {
            spikes.forEach(Entity::remove);
            rubble.remove();
            light.forEach(Entity::remove);
        }
    }
}
