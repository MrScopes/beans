package me.mrscopes.beans.enchantments;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What the atomic enchantment looks and sounds like. While it charges: a halo and ribbons of light around where it was
 * set off, threads of light rising, cracks running out along the ground and a ring that shows how far it reaches. Then
 * it all falls into one point and a pillar of light opens up from there to the ring.
 * <p>
 * Only the looks: who it hits and for how much is in atomic.sk, which counts the same ticks. Nothing here changes
 * blocks. Main thread only.
 */
public final class Atomic {
    private static final Color PINK = Color.fromRGB(255, 120, 255);
    private static final Particle.DustOptions VIOLET = new Particle.DustOptions(Color.fromRGB(150, 60, 255), 1.6f), ROSE = new Particle.DustOptions(PINK, 1.2f);
    private static final Material CORE = Material.WHITE_CONCRETE, ROSY = Material.MAGENTA_STAINED_GLASS, DEEP = Material.PURPLE_STAINED_GLASS, SKY = Material.LIGHT_BLUE_STAINED_GLASS;
    /** ticks: how long before the blast it falls together, and how long the pillar takes to close after it */
    private static final int COLLAPSE = 8, FADE = 22;

    private Atomic() {}

    /** from, radius: how far it reaches at first and in the end. charge, blast: ticks. false: theirs is still going */
    static boolean start(Player owner, Location at, double from, double radius, int charge, int blast) {
        if (of(owner) != null) return false;
        Scenes.add(new Field(owner, at, (float) from, (float) radius, Math.max(charge, 20), Math.max(blast, 4)));
        return true;
    }

    /** ends it early, without the blast */
    static boolean stop(Player owner) {
        Field field = of(owner);
        if (field != null) field.stopped = true;
        return field != null;
    }

    private static Field of(Player owner) {
        for (Scene scene : running()) if (scene instanceof Field field && field.owner.getUniqueId().equals(owner.getUniqueId()) && !field.stopped) return field;
        return null;
    }

    private static final class Field implements Scene {
        private static final int RING = 48, CRACKS = 9, PIECES = 6, HALO = 28, RIBBONS = 3, RIBBON = 13, SIDES = 16, PETALS = 18;
        private static final float HALO_UP = 4.2f, HALO_OUT = 2.6f;
        final Player owner;
        final Location at;
        final World world;
        final float from, radius;
        final int charge, blast;
        final List<BlockDisplay> all = new ArrayList<>(), ring = new ArrayList<>(), wall = new ArrayList<>(), halo = new ArrayList<>(), ribbons = new ArrayList<>(),
                cracks = new ArrayList<>(), rocks = new ArrayList<>(), core = new ArrayList<>(), petals = new ArrayList<>();
        final List<List<BlockDisplay>> shells = new ArrayList<>();
        final List<Rubble> rubble = new ArrayList<>();
        final Vector3f[] tips = new Vector3f[CRACKS];
        final double[] ways = new double[CRACKS];
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        int age;
        boolean stopped;

        Field(Player owner, Location at, float from, float radius, int charge, int blast) {
            this.owner = owner;
            this.at = at.clone();
            this.at.setYaw(0);
            this.at.setPitch(0);
            world = at.getWorld();
            this.from = from;
            this.radius = radius;
            this.charge = charge;
            this.blast = blast;
            // set off in the air: it still opens on the ground, if that's near
            this.at.setY(at.getY() + floor(0, 0));
            for (int i = 0; i < CRACKS; i++) {
                ways[i] = Math.PI * 2 * (i + random.nextDouble(-0.3, 0.3)) / CRACKS;
                tips[i] = new Vector3f(0, 0.08f, 0);
            }
            sound("minecraft:block.beacon.activate", 2, 0.5, this.at, owner);
            sound("minecraft:block.end_portal.spawn", 0.5, 1.7, this.at, owner);
        }

        /** how far over (or under) the middle the ground is there */
        float floor(double x, double z) {
            Location point = at.clone().add(x, 0.5, z);
            Block block = world.getBlockAt(point);
            if (!block.isPassable()) {
                for (int up = 0; up < 6; up++) if ((block = block.getRelative(0, 1, 0)).isPassable()) return (float) (block.getY() - at.getY());
                return 0;
            }
            for (int down = 0; down < 8; down++) if (!(block = block.getRelative(0, -1, 0)).isPassable()) return (float) (block.getY() + 1 - at.getY());
            return 0;
        }

        BlockDisplay add(List<BlockDisplay> to, Material material, Transformation shown, boolean light) {
            BlockDisplay made = display(at, material, shown, light);
            all.add(made);
            if (to != null) to.add(made);
            return made;
        }

        /** grows out of its first point. a new display has to be seen once before it can glide */
        BlockDisplay grow(List<BlockDisplay> to, Material material, Vector3f start, Transformation full, int ticks) {
            BlockDisplay made = add(to, material, new Transformation(new Vector3f(start), full.getLeftRotation(), new Vector3f(0.001f), new Quaternionf()), true);
            later(() -> glide(made, full, ticks), 1);
            return made;
        }

        void gone(BlockDisplay display, int ticks) {
            later(() -> {
                display.remove();
                all.remove(display);
            }, ticks);
        }

        static void pink(BlockDisplay display) {
            display.setGlowing(true);
            display.setGlowColorOverride(PINK);
        }

        static Vector3f around(double angle, float out, float up) {
            return new Vector3f((float) Math.sin(angle) * out, up, (float) Math.cos(angle) * out);
        }

        /** one of the flat sides around a circle */
        static Transformation side(int i, int sides, float out, float up, float tall, float thick) {
            double angle = Math.PI * 2 * i / sides;
            return box(around(angle, out, up + tall / 2), new Quaternionf().rotateY((float) angle), new Vector3f((float) (2 * out * Math.tan(Math.PI / sides)) * 1.02f + 0.01f, tall, thick));
        }

        float reach() {
            return from + (radius - from) * Math.min(1, age / (float) charge);
        }

        @Override
        public boolean tick() {
            if (stopped) return true;
            age++;
            if (age < charge) gather();
            else if (age == charge) burst();
            else if (age <= charge + blast) open(age - charge);
            else fade(age - charge - blast);
            for (Rubble each : rubble) each.tick(age - charge);
            return age > charge + blast + FADE;
        }

        // ---------- charging ----------

        void gather() {
            if (age == 1) {
                for (int i = 0; i < RING; i++) pink(add(ring, CORE, side(i, RING, from, 0.1f, 0.1f, 0.1f), true));
                for (int i = 0; i < SIDES * 2; i++) add(wall, i % 2 == 0 ? DEEP : ROSY, side(i, SIDES * 2, from, 0, 0.5f, 0.03f), true);
            }
            if (age == 2) {
                for (int i = 0; i < RING; i++) glide(ring.get(i), side(i, RING, radius, 0.1f, 0.2f, 0.2f), charge - 2);
                for (int i = 0; i < wall.size(); i++) glide(wall.get(i), side(i, wall.size(), radius, -1, 5, 0.03f), charge - 2);
            }
            boolean falling = age >= charge - COLLAPSE;
            if (!falling) {
                crack();
                halo();
                threads();
                rocks();
            }
            if (age == 4) for (int i = 0; i < RIBBONS * RIBBON; i++) {
                BlockDisplay made = add(ribbons, i % RIBBON < RIBBON / 3 ? ROSY : CORE, ribbon(i, 0), true);
                pink(made);
            }
            if (!falling && age > 4 && age % 4 == 0) for (int i = 0; i < ribbons.size(); i++) glide(ribbons.get(i), ribbon(i, age + 4), 4);
            if (age == charge - COLLAPSE) fall();
            motes(falling);

            if (age == charge / 4) sound("minecraft:block.respawn_anchor.charge", 1.5, 0.7, at, owner);
            if (age == charge / 2) sound("minecraft:block.respawn_anchor.charge", 2, 0.9, at, owner);
            if (age == charge * 3 / 4) sound("minecraft:block.beacon.power_select", 2, 0.6, at, owner);
            if (age == charge - 34) sound("minecraft:entity.warden.sonic_charge", 3, 0.9, at, owner);
            if (age % 10 == 0) sound("minecraft:block.beacon.ambient", 2, 0.6 + 1.2 * age / charge, at, owner);
        }

        /** light running out through the ground, up and down with it, just as far as the ring */
        void crack() {
            int each = Math.max(1, (charge - COLLAPSE) / PIECES);
            if (age % each != 1 || age / each >= PIECES) return;
            float out = from + (radius - from) * (age / each + 1) / PIECES;
            for (int i = 0; i < CRACKS; i++) {
                double angle = ways[i] + random.nextDouble(-0.16, 0.16);
                Vector3f to = around(angle, out * 0.97f, 0);
                to.y = floor(to.x, to.z) + 0.08f;
                float wide = 0.34f - 0.045f * (age / each);
                grow(cracks, CORE, tips[i], bar(tips[i], to, wide * 0.45f, 0.07f), each);
                grow(cracks, ROSY, tips[i], bar(tips[i], to, wide * 1.7f, 0.05f), each);
                // a thin one off to the side
                Vector3f off = around(angle + (random.nextBoolean() ? 0.5 : -0.5), out * 0.85f, 0);
                off.y = floor(off.x, off.z) + 0.07f;
                grow(cracks, ROSY, tips[i], bar(tips[i], off, wide * 0.5f, 0.05f), each);
                tips[i] = to;
            }
            sound("minecraft:block.amethyst_block.resonate", 2, 0.6 + 0.12 * (age / each), at, owner);
        }

        /** drawn in one stroke, like a sword going round overhead */
        void halo() {
            int done = age - 10;
            if (done < 0) return;
            if (done < HALO) {
                BlockDisplay made = add(halo, CORE, side(done, HALO, HALO_OUT, HALO_UP, 0.1f, 0.1f), true);
                pink(made);
                Vector3f tip = around(Math.PI * 2 * done / HALO, HALO_OUT, HALO_UP);
                world.spawnParticle(Particle.END_ROD, at.clone().add(tip.x, tip.y, tip.z), 2, 0.05, 0.05, 0.05, 0.02);
                if (done % 7 == 0) sound("minecraft:item.trident.riptide_1", 0.8, 1.6, at, owner);
            } else if (done == HALO + 2) {
                for (int i = 0; i < halo.size(); i++) glide(halo.get(i), side(i, HALO, HALO_OUT * 1.5f, HALO_UP + 1, 0.16f, 0.16f), 10);
            }
        }

        Transformation ribbon(int index, int time) {
            int which = index / RIBBON, part = index % RIBBON;
            float out = 1.9f + which * 0.75f;
            Quaternionf tilt = new Quaternionf().rotateY(which * 2.1f + time * 0.01f).rotateX(0.45f + which * 0.25f);
            double start = which * 2.2 + time * (0.16 - which * 0.03), step = 0.32;
            Vector3f a = tilt.transform(around(start + part * step, out, 0)).add(0, 1.5f, 0), b = tilt.transform(around(start + (part + 1) * step, out, 0)).add(0, 1.5f, 0);
            float thick = 0.015f + 0.05f * part / RIBBON;
            return bar(a, b, thick, thick);
        }

        /** straight lines of light that shoot up out of the ground, more and more of them */
        void threads() {
            if (age < 10 || age % (age > charge / 2 ? 1 : 3) != 0) return;
            float out = 2.5f + (reach() - 2.5f) * (float) Math.sqrt(random.nextDouble());
            Vector3f foot = around(random.nextDouble(Math.PI * 2), out, 0);
            foot.y = floor(foot.x, foot.z);
            float tall = random.nextFloat(5, 10) + 12f * age / charge, wide = random.nextFloat(0.05f, 0.16f);
            Material material = switch (random.nextInt(4)) {
                case 0 -> CORE;
                case 1 -> DEEP;
                default -> ROSY;
            };
            Vector3f top = new Vector3f(foot).add(0, tall, 0);
            BlockDisplay made = grow(null, material, foot, box(new Vector3f(foot).add(0, tall / 2, 0), new Quaternionf(), new Vector3f(wide, tall, wide)), 7);
            later(() -> glide(made, box(top, new Quaternionf(), new Vector3f(0.001f, 0.4f, 0.001f)), 8), 14);
            gone(made, 23);
        }

        /** pieces of the ground come loose and float */
        void rocks() {
            if (age < 14 || age % 3 != 0 || rocks.size() >= 20) return;
            Vector3f foot = around(random.nextDouble(Math.PI * 2), random.nextFloat(2.5f, Math.max(4, reach() * 0.7f)), 0);
            foot.y = floor(foot.x, foot.z);
            Block ground = world.getBlockAt(at.clone().add(foot.x, foot.y - 0.5, foot.z));
            if (!ground.getType().isOccluding()) return;
            Vector3f size = new Vector3f(random.nextFloat(0.3f, 1.1f), random.nextFloat(0.3f, 0.9f), random.nextFloat(0.3f, 1.1f));
            BlockDisplay made = add(rocks, ground.getType(), box(new Vector3f(foot).sub(0, 0.4f, 0), new Quaternionf(), size), false);
            Transformation up = box(new Vector3f(foot).add(0, random.nextFloat(1.5f, 6), 0), spun(), size);
            later(() -> glide(made, up, Math.max(10, charge - age)), 1);
        }

        Quaternionf spun() {
            return new Quaternionf().rotateXYZ(random.nextFloat(3), random.nextFloat(3), random.nextFloat(3));
        }

        /** light and violet dust running in to the middle */
        void motes(boolean falling) {
            Location middle = at.clone().add(0, 1.4, 0);
            float reach = reach();
            for (int i = 0; i < (falling ? 14 : 5); i++) {
                double angle = random.nextDouble(Math.PI * 2), out = random.nextDouble(3, Math.max(4, Math.min(reach, 11))), up = random.nextDouble(0, 6);
                Location start = middle.clone().add(Math.sin(angle) * out, up, Math.cos(angle) * out);
                world.spawnParticle(Particle.END_ROD, start, 0, middle.getX() - start.getX(), middle.getY() - start.getY(), middle.getZ() - start.getZ(), falling ? 0.12 : 0.05);
            }
            world.spawnParticle(Particle.DUST, middle, falling ? 20 : 8, reach * 0.35, 2, reach * 0.35, 0, VIOLET);
            world.spawnParticle(Particle.REVERSE_PORTAL, middle, 10, reach * 0.3, 1, reach * 0.3, 0.05);
            // the ring, on the ground wherever that is
            for (int i = 0; i < 10; i++) {
                Vector3f edge = around(random.nextDouble(Math.PI * 2), reach, 0);
                world.spawnParticle(Particle.DUST, at.clone().add(edge.x, floor(edge.x, edge.z) + 0.3, edge.z), 1, 0.1, 0.3, 0.1, 0, ROSE);
            }
        }

        /** everything around the middle drops into one point */
        void fall() {
            Transformation point = box(new Vector3f(0, 1.4f, 0), new Quaternionf(), new Vector3f(0.02f));
            for (List<BlockDisplay> each : List.of(halo, ribbons)) for (BlockDisplay display : each) glide(display, point, COLLAPSE - 1);
            for (int i = 0; i < 2; i++) {
                BlockDisplay orb = add(null, i == 0 ? CORE : ROSY, box(new Vector3f(0, 1.4f, 0), spun(), new Vector3f(0.05f)), true);
                float size = i == 0 ? 0.5f : 0.9f;
                later(() -> glide(orb, box(new Vector3f(0, 1.4f, 0), spun(), new Vector3f(size)), COLLAPSE - 2), 1);
                gone(orb, COLLAPSE + 1);
            }
            sound("minecraft:block.beacon.deactivate", 3, 1.6, at, owner);
        }

        // ---------- the blast ----------

        /** the pillar's layers, from the inside: how wide of the whole and how tall */
        private static final float[] WIDE = {0.46f, 0.7f, 0.95f}, TALL = {66, 13, 5};

        void burst() {
            for (List<BlockDisplay> each : List.of(halo, ribbons)) for (BlockDisplay display : each) display.remove();
            for (int i = 0; i < 4; i++) add(core, CORE, pillar(i, 0.4f, 1), true);
            for (int layer = 0; layer < WIDE.length; layer++) {
                List<BlockDisplay> shell = new ArrayList<>();
                for (int i = 0; i < SIDES; i++) add(shell, layer == 0 ? SKY : layer == 1 ? ROSY : DEEP, side(i, SIDES, 0.5f + layer * 0.2f, -1, 1, 0.05f), true);
                shells.add(shell);
            }
            later(() -> {
                for (int i = 0; i < core.size(); i++) glide(core.get(i), pillar(i, radius * 0.07f, 70), 3);
                for (int layer = 0; layer < shells.size(); layer++) shell(layer, 0.25f, 3);
            }, 1);
            petals();
            for (int i = 0; i < 3; i++) rubble.add(new Rubble(at, radius * (0.5 + 0.35 * i)));
            for (BlockDisplay rock : rocks) {
                Transformation now = rock.getTransformation();
                Vector3f way = new Vector3f(now.getTranslation());
                way.mul(1.7f).add(0, random.nextFloat(3, 12), 0);
                glide(rock, box(way, spun(), new Vector3f(now.getScale()).mul(0.7f)), 14);
                gone(rock, 15);
            }
            world.spawnParticle(Particle.FLASH, at.clone().add(0, 1.5, 0), 3, Color.WHITE);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 3, 2, 1, 2);
            world.spawnParticle(Particle.END_ROD, at.clone().add(0, 1, 0), 160, 0.5, 0.5, 0.5, 0.9);
            sound("minecraft:entity.warden.sonic_boom", 6, 0.6, at, owner);
            sound("minecraft:entity.lightning_bolt.thunder", 6, 0.6, at, owner);
            sound("minecraft:entity.generic.explode", 6, 0.5, at, owner);
            wave();
        }

        static Transformation pillar(int i, float out, float tall) {
            return box(new Vector3f(0, tall / 2 - 1, 0), new Quaternionf().rotateY((float) Math.PI / 8 * i), new Vector3f(out * 1.8f, tall, out * 1.8f));
        }

        void shell(int layer, float open, int ticks) {
            List<BlockDisplay> shell = shells.get(layer);
            for (int i = 0; i < shell.size(); i++) glide(shell.get(i), side(i, SIDES, Math.max(0.05f, radius * WIDE[layer] * open), -1, TALL[layer], 0.05f), ticks);
        }

        /** jagged blades of light around its foot, bent outward */
        void petals() {
            for (int i = 0; i < PETALS; i++) {
                double angle = Math.PI * 2 * (i + random.nextDouble(-0.3, 0.3)) / PETALS;
                float big = random.nextFloat(0.55f, 1.1f);
                Vector3f foot = around(angle, radius * 0.3f, -0.5f), knee = around(angle, radius * (0.3f + 0.28f * big), 6 * big), tip = around(angle, radius * (0.3f + 0.48f * big), 17 * big);
                Material material = i % 3 == 0 ? ROSY : CORE;
                Vector3f start = around(angle, 0.5f, 0);
                grow(petals, material, start, bar(foot, knee, 1.5f * big, 0.35f), blast / 2);
                grow(petals, material, start, bar(knee, tip, 0.8f * big, 0.2f), blast / 2);
            }
        }

        /** a low wall of light that runs out over the ground to the ring */
        void wave() {
            List<BlockDisplay> made = new ArrayList<>();
            for (int i = 0; i < 32; i++) made.add(add(null, i % 2 == 0 ? CORE : ROSY, side(i, 32, 1, 0, 1.6f, 0.25f), true));
            later(() -> {
                for (int i = 0; i < made.size(); i++) glide(made.get(i), side(i, 32, radius, 0, 0.3f, 0.03f), 9);
            }, 1);
            for (BlockDisplay each : made) gone(each, 11);
        }

        void open(int time) {
            if (time == 4) {
                for (int i = 0; i < core.size(); i++) glide(core.get(i), pillar(i, radius * 0.38f, 70), blast - 4);
                for (int layer = 0; layer < shells.size(); layer++) shell(layer, 1, blast - 4);
                for (List<BlockDisplay> each : List.of(ring, wall)) for (BlockDisplay display : each) flat(display, blast);
            }
            float wide = radius * Math.min(1, 0.25f + 0.75f * time / blast);
            for (int i = 0; i < 4; i++) streak(wide);
            for (int i = 0; i < 6; i++) {
                Vector3f point = around(random.nextDouble(Math.PI * 2), wide * random.nextFloat(0.6f, 1), 0);
                world.spawnParticle(Particle.END_ROD, at.clone().add(point.x, floor(point.x, point.z) + 0.5, point.z), 0, point.x / wide * 0.4, 1, point.z / wide * 0.4, random.nextDouble(0.5, 1.3));
            }
            world.spawnParticle(Particle.DUST, at.clone().add(0, 4, 0), 30, wide * 0.5, 4, wide * 0.5, 0, VIOLET);
            if (time % 4 == 0) {
                Vector3f point = around(random.nextDouble(Math.PI * 2), wide * 0.7f, 1);
                world.spawnParticle(Particle.EXPLOSION_EMITTER, at.clone().add(point.x, point.y, point.z), 1);
                sound("minecraft:entity.generic.explode", 5, 0.6 + random.nextDouble(0.5), at, owner);
                if (time % 8 == 0 && time < blast) wave();
            }
        }

        /** a line of light shooting up through it */
        void streak(float wide) {
            Vector3f foot = around(random.nextDouble(Math.PI * 2), wide * (float) Math.sqrt(random.nextDouble(0.1, 1)), 0);
            float tall = random.nextFloat(4, 12), thick = random.nextFloat(0.08f, 0.3f);
            Vector3f size = new Vector3f(thick, tall, thick);
            BlockDisplay made = add(null, random.nextBoolean() ? CORE : ROSY, box(foot, new Quaternionf(), new Vector3f(thick, 0.1f, thick)), true);
            later(() -> glide(made, box(new Vector3f(foot).add(0, random.nextFloat(26, 42), 0), new Quaternionf(), size), 9), 1);
            gone(made, 11);
        }

        /** thinner and thinner until it's gone, but as long as it was */
        static void flat(BlockDisplay display, int ticks) {
            Transformation now = display.getTransformation();
            Vector3f size = now.getScale(), middle = now.getLeftRotation().transform(new Vector3f(size).mul(0.5f)).add(now.getTranslation());
            Vector3f thin = size.z > size.x ? new Vector3f(0.001f, 0.001f, size.z) : new Vector3f(size.x, 0.001f, 0.001f);
            glide(display, box(middle, now.getLeftRotation(), thin), ticks);
        }

        void fade(int time) {
            if (time == 1) {
                for (int i = 0; i < core.size(); i++) glide(core.get(i), pillar(i, 0.02f, 70), 12);
                for (int layer = 0; layer < shells.size(); layer++) shell(layer, 0, 9 + layer * 3);
                for (BlockDisplay each : petals) flat(each, 10);
                for (BlockDisplay each : cracks) flat(each, FADE - 3);
                sound("minecraft:block.beacon.deactivate", 3, 0.5, at, owner);
            }
            if (time == 17) for (List<BlockDisplay> each : shells) each.forEach(Entity::remove);
            if (time == 14) core.forEach(Entity::remove);
            world.spawnParticle(Particle.DUST, at.clone().add(0, 5, 0), 14, radius * 0.4, 4, radius * 0.4, 0, time % 2 == 0 ? VIOLET : ROSE);
            world.spawnParticle(Particle.WHITE_ASH, at.clone().add(0, 5, 0), 30, radius * 0.4, 4, radius * 0.4, 0);
        }

        @Override
        public void remove() {
            all.forEach(Entity::remove);
            rubble.forEach(Rubble::remove);
        }
    }
}
