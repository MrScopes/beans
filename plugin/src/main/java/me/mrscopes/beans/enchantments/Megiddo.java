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
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static me.mrscopes.beans.enchantments.Scenes.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The megiddo ultimate. Water flies up from the caster and spreads into lenses over them. They gather the sunlight, and
 * every volley each enemy around gets a beam: from a lens to a drop of water close to them, and from there through
 * their head. The drop is there a moment before, and it has to see them: cover on all sides, a guard or getting far
 * from it saves them.
 * <p>
 * All of it is block displays, nothing here changes blocks. The numbers are in megiddo.sk. Main thread only.
 */
public final class Megiddo {

    /** how high the lenses are over the caster, and the least room that's enough */
    private static final int HIGH = 15, LEAST = 7;
    /** ticks: how long a drop is there before its beam, and how long it all takes to go away */
    private static final int WARNING = 7, FADE = 16;
    /** how far a beam still goes from its drop */
    private static final double REACH = 9;
    private static final Color SUN = Color.fromRGB(255, 244, 190), WATER = Color.fromRGB(150, 220, 255);
    private static final Particle.DustOptions GOLD = new Particle.DustOptions(Color.fromRGB(255, 170, 70), 1.1f), LIGHT = new Particle.DustOptions(SUN, 0.9f), MIST = new Particle.DustOptions(WATER, 1.3f);
    private static final Material CORE = Material.WHITE_CONCRETE, PALE = Material.WHITE_STAINED_GLASS, BLUE = Material.LIGHT_BLUE_STAINED_GLASS;

    private Megiddo() {}

    /** charge, gap: ticks. what a beam does to them is megiddoHit in the script. false: in spawn, no room overhead, or theirs is still up */
    static boolean cast(Player owner, long level, double radius, int charge, int beams, int gap) {
        Location at = owner.getLocation();
        if (Bounds.in(at, Bounds.SPAWN)) return false;
        for (Scene scene : running()) if (scene instanceof Sky sky && sky.owner.getUniqueId().equals(owner.getUniqueId())) return false;
        Location eye = owner.getEyeLocation();
        RayTraceResult roof = at.getWorld().rayTraceBlocks(eye, new Vector(0, 1, 0), HIGH, FluidCollisionMode.NEVER, true);
        double high = roof == null ? HIGH : roof.getHitPosition().getY() - at.getY() - 1;
        if (high < LEAST) return false;
        Scenes.add(new Sky(owner, level, at, (float) high, radius, Math.max(charge, 30), beams, Math.max(gap, WARNING + 1)));
        return true;
    }

    /** a flat round piece of water: middle, how far out from it */
    private static final class Lens {
        final Vector3f middle;
        final float size;
        final int opens;
        final List<BlockDisplay> parts = new ArrayList<>();

        Lens(Vector3f middle, float size, int opens) {
            this.middle = middle;
            this.size = size;
            this.opens = opens;
        }
    }

    /** water by an enemy, about to send a beam through them. target null: only at the ground */
    private record Drop(Lens lens, Location at, LivingEntity target, Location ground, BlockDisplay display) {}

    private static final class Sky implements Scene {
        private static final int RIM = 12;
        final Player owner;
        final Location at;
        final World world;
        final long level;
        final double radius;
        final int charge, gap, fires;
        final List<BlockDisplay> all = new ArrayList<>(), sun = new ArrayList<>();
        final List<Lens> lenses = new ArrayList<>();
        final List<Drop> drops = new ArrayList<>();
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        int age;

        Sky(Player owner, long level, Location at, float high, double radius, int charge, int beams, int gap) {
            this.owner = owner;
            this.level = level;
            this.at = at.clone();
            this.at.setYaw(0);
            this.at.setPitch(0);
            world = at.getWorld();
            this.radius = radius;
            this.charge = charge;
            this.gap = gap;
            fires = charge + beams * gap;
            // a big one overhead, and two rounds of smaller ones that hang lower the further out they are
            lenses.add(new Lens(new Vector3f(0, high, 0), 3.4f, 6));
            for (int i = 0; i < 5; i++) hang(Math.PI * 2 * i / 5 + 0.3, 7.5, high - 1.6f, 1.9f, 10 + i);
            for (int i = 0; i < 8; i++) hang(Math.PI * 2 * i / 8, 13, high - 4, 1.35f, 14 + i);
            splash();
        }

        void hang(double angle, double out, float up, float size, int opens) {
            out += random.nextDouble(-0.8, 0.8);
            lenses.add(new Lens(new Vector3f((float) (Math.sin(angle) * out), up + random.nextFloat(-0.7f, 0.7f), (float) (Math.cos(angle) * out)), size * random.nextFloat(0.85f, 1.15f), opens));
        }

        BlockDisplay add(Material material, Transformation shown) {
            BlockDisplay made = display(at, material, shown, true);
            all.add(made);
            return made;
        }

        void gone(BlockDisplay display, int ticks) {
            later(() -> {
                display.remove();
                all.remove(display);
            }, ticks);
        }

        Location spot(Vector3f local) {
            return at.clone().add(local.x, local.y, local.z);
        }

        Quaternionf spun() {
            return new Quaternionf().rotateXYZ(random.nextFloat(3), random.nextFloat(3), random.nextFloat(3));
        }

        /** water out of their raised hand, a few drops to where each lens will be */
        void splash() {
            Vector3f hand = new Vector3f(0, 2.4f, 0);
            for (Lens lens : lenses) for (int i = 0; i < 3; i++) {
                float size = random.nextFloat(0.12f, 0.3f);
                BlockDisplay drop = add(i == 0 ? PALE : BLUE, box(hand, spun(), new Vector3f(size)));
                Vector3f to = new Vector3f(lens.middle).add(random.nextFloat(-0.6f, 0.6f), random.nextFloat(-0.3f, 0.3f), random.nextFloat(-0.6f, 0.6f));
                later(() -> glide(drop, box(to, spun(), new Vector3f(size)), lens.opens), 1);
                gone(drop, lens.opens + 4);
            }
            Location from = spot(hand);
            world.spawnParticle(Particle.SPLASH, from, 60, 0.4, 0.3, 0.4, 0.2);
            world.spawnParticle(Particle.DUST, from, 25, 0.5, 0.5, 0.5, 0, MIST);
            sound("minecraft:entity.player.splash.high_speed", 1.2, 1.5, at, owner);
            sound("minecraft:block.amethyst_block.resonate", 2, 0.7, at, owner);
        }

        @Override
        public boolean tick() {
            age++;
            if (!owner.isOnline() || owner.isDead() || owner.getWorld() != world) return true;
            for (Lens lens : lenses) if (age == lens.opens) open(lens);
            if (age < charge) gather();
            else if (age < fires) fire(age - charge);
            else if (age == fires) close();
            if (age < fires && age > 30 && age % 20 == 0) bob();
            if (age < fires && age % 3 == 0) {
                Lens lens = lenses.get(random.nextInt(lenses.size()));
                world.spawnParticle(Particle.DUST, spot(lens.middle), 3, lens.size * 0.5, 0.1, lens.size * 0.5, 0, random.nextBoolean() ? MIST : LIGHT);
            }
            return age >= fires + FADE;
        }

        // ---------- the lenses ----------

        /** water in the middle, a bright edge around it. index: which part. wide: 0-1, how far it's open, up: how much it bobs */
        Transformation part(Lens lens, int index, float wide, float up) {
            Vector3f middle = new Vector3f(lens.middle).add(0, up, 0);
            float out = Math.max(0.01f, lens.size * wide);
            if (index < 3) return box(middle, new Quaternionf().rotateY((float) Math.PI / 6 * index), new Vector3f(out * 1.9f, 0.1f + 0.02f * index, out * 1.9f * 0.5f + out * 0.45f));
            if (index < 5) return box(middle, new Quaternionf().rotateY((float) Math.PI / 4 * (index - 3)), new Vector3f(out * 0.85f, 0.26f + 0.03f * index, out * 0.85f));
            double angle = Math.PI * 2 * (index - 5) / RIM;
            Vector3f edge = new Vector3f((float) Math.sin(angle) * out, 0, (float) Math.cos(angle) * out).add(middle);
            return box(edge, new Quaternionf().rotateY((float) angle), new Vector3f((float) (2 * out * Math.tan(Math.PI / RIM)) * 1.03f, 0.1f, 0.06f + 0.03f * lens.size * wide));
        }

        void open(Lens lens) {
            for (int i = 0; i < 5 + RIM; i++) {
                BlockDisplay made = add(i < 3 ? BLUE : i < 5 ? PALE : CORE, part(lens, i, 0.02f, 0));
                lens.parts.add(made);
                int index = i;
                later(() -> glide(made, part(lens, index, 1, 0), 9), 1);
            }
            world.spawnParticle(Particle.SPLASH, spot(lens.middle), 20, lens.size * 0.5, 0.1, lens.size * 0.5, 0.1);
            sound("minecraft:block.amethyst_block.chime", 1.5, 0.8 + random.nextDouble(0.8), spot(lens.middle), owner);
        }

        void bob() {
            for (int i = 0; i < lenses.size(); i++) {
                float up = 0.35f * (float) Math.sin(age * 0.08 + i * 1.7);
                Lens lens = lenses.get(i);
                for (int each = 0; each < lens.parts.size(); each++) glide(lens.parts.get(each), part(lens, each, 1, up), 20);
            }
        }

        /** sunlight coming down into them, brighter and brighter */
        void gather() {
            if (age == charge - 14) {
                for (Lens lens : lenses) {
                    Vector3f top = new Vector3f(lens.middle).add(lens.size * 1.5f, 16 + lens.size * 3, lens.size);
                    BlockDisplay ray = add(PALE, bar(top, new Vector3f(top).sub(0, 0.1f, 0), 0.05f, 0.05f));
                    sun.add(ray);
                    float wide = lens.size * 0.55f;
                    later(() -> glide(ray, bar(top, lens.middle, wide, wide), 11), 1);
                }
                sound("minecraft:block.beacon.power_select", 2, 1.4, at, owner);
                sound("minecraft:block.beacon.activate", 2, 1.7, at, owner);
            }
            if (age > charge - 14) for (Lens lens : lenses)
                world.spawnParticle(Particle.END_ROD, spot(lens.middle).add(random.nextDouble(-1, 1) * lens.size, 3, random.nextDouble(-1, 1) * lens.size), 0, 0, -1, 0, 0.25);
            if (age % 10 == 0) sound("minecraft:block.beacon.ambient", 1.5, 1 + age / (double) charge, at, owner);
        }

        void close() {
            for (Lens lens : lenses) for (int i = 0; i < lens.parts.size(); i++) glide(lens.parts.get(i), part(lens, i, 0.02f, -1.5f), 10);
            for (int i = 0; i < sun.size(); i++) {
                Vector3f middle = lenses.get(i).middle, top = new Vector3f(middle).add(lenses.get(i).size * 1.5f, 16 + lenses.get(i).size * 3, lenses.get(i).size);
                glide(sun.get(i), bar(top, middle, 0.001f, 0.001f), 9);
            }
            for (Lens lens : lenses) world.spawnParticle(Particle.FALLING_WATER, spot(lens.middle), 16, lens.size * 0.5, 0.1, lens.size * 0.5, 0);
            sound("minecraft:block.beacon.deactivate", 1.5, 1.6, at, owner);
        }

        // ---------- the beams ----------

        void fire(int time) {
            int step = time % gap;
            if (step == gap - 1 - WARNING) aim();
            if (step == gap - 1) shoot();
        }

        /** a drop by every enemy, and two over open ground */
        void aim() {
            for (LivingEntity entity : world.getNearbyLivingEntities(at, radius)) {
                if (entity.getLocation().distance(at) > radius || !Enchants.enemy(owner, entity)) continue;
                if (entity instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) continue;
                place(entity, head(entity));
            }
            for (int i = 0; i < 2; i++) {
                double angle = random.nextDouble(Math.PI * 2), out = radius * Math.sqrt(random.nextDouble(0.05, 1));
                place(null, at.clone().add(Math.sin(angle) * out, 0.3, Math.cos(angle) * out));
            }
        }

        void place(LivingEntity target, Location around) {
            Lens lens = lenses.get(random.nextInt(lenses.size()));
            Location best = null;
            // beside an open roof counts: it only has to see a lens, and them
            for (int i = 0; i < 10; i++) {
                double angle = random.nextDouble(Math.PI * 2), out = random.nextDouble(1.5, 4);
                Location spot = around.clone().add(Math.sin(angle) * out, random.nextDouble(1.5, 3.5), Math.cos(angle) * out);
                if (best == null) best = spot;
                Lens other = lenses.get(random.nextInt(lenses.size()));
                if (blocked(spot(other.middle), spot) || blocked(spot, around)) continue;
                lens = other;
                best = spot;
                break;
            }
            best.setYaw(0);
            best.setPitch(0);
            BlockDisplay water = display(best, BLUE, box(new Vector3f(), spun(), new Vector3f(0.04f)), true);
            all.add(water);
            later(() -> glide(water, box(new Vector3f(), spun(), new Vector3f(0.38f)), WARNING - 1), 1);
            gone(water, WARNING + 5);
            world.spawnParticle(Particle.SPLASH, best, 6, 0.1, 0.1, 0.1, 0.05);
            drops.add(new Drop(lens, best, target, around, water));
        }

        static Location head(LivingEntity entity) {
            return entity.getEyeLocation();
        }

        boolean blocked(Location from, Location to) {
            Vector way = to.toVector().subtract(from.toVector());
            double far = way.length();
            return far > 0.01 && world.rayTraceBlocks(from, way, far, FluidCollisionMode.NEVER, true) != null;
        }

        void shoot() {
            List<Drop> now = List.copyOf(drops);
            drops.clear();
            for (Drop drop : now) {
                Location from = spot(drop.lens.middle), end = drop.ground;
                LivingEntity target = drop.target;
                boolean there = target != null && target.isValid() && !target.isDead() && target.getWorld() == world;
                if (there && head(target).distance(drop.at) <= REACH) end = head(target);
                else there = false;

                // water inside a block, or a roof over it: it ends there
                RayTraceResult roof = trace(from, drop.at);
                if (roof != null) {
                    beam(from, roof.getHitPosition().toLocation(world));
                    burst(roof.getHitPosition().toLocation(world), false);
                    continue;
                }
                beam(from, drop.at);
                RayTraceResult wall = trace(drop.at, end);
                boolean shielded = there && Shots.shielded(drop.at, target, owner);
                if (wall != null || shielded) {
                    Location stop = wall != null ? wall.getHitPosition().toLocation(world) : drop.at.clone().add(end.toVector().subtract(drop.at.toVector()).multiply(0.6));
                    beam(drop.at, stop);
                    burst(stop, false);
                    continue;
                }
                // through them and into the ground
                Vector way = end.toVector().subtract(drop.at.toVector()).normalize();
                RayTraceResult behind = world.rayTraceBlocks(end, way, 6, FluidCollisionMode.NEVER, true);
                beam(drop.at, behind != null ? behind.getHitPosition().toLocation(world) : end.clone().add(way.multiply(6)));
                burst(end, there);
                if (there && Enchants.enemy(owner, target)) SkriptBridge.call("megiddoHit", target, owner, level);
            }
        }

        RayTraceResult trace(Location from, Location to) {
            Vector way = to.toVector().subtract(from.toVector());
            return way.lengthSquared() < 0.01 ? null : world.rayTraceBlocks(from, way, way.length(), FluidCollisionMode.NEVER, true);
        }

        /** a thin line of sunlight, white in gold */
        void beam(Location from, Location to) {
            Location start = from.clone();
            start.setYaw(0);
            start.setPitch(0);
            Vector3f way = to.toVector().subtract(from.toVector()).toVector3f();
            for (int shell = 0; shell < 2; shell++) {
                float wide = shell == 0 ? 0.07f : 0.2f;
                BlockDisplay made = display(start, shell == 0 ? CORE : PALE, bar(new Vector3f(), way, wide, wide), true);
                all.add(made);
                if (shell == 0) {
                    made.setGlowing(true);
                    made.setGlowColorOverride(SUN);
                }
                later(() -> glide(made, bar(new Vector3f(), way, 0.001f, 0.001f), 5), 3);
                gone(made, 9);
            }
        }

        void burst(Location to, boolean hit) {
            world.spawnParticle(Particle.DUST, to, hit ? 12 : 5, 0.12, 0.12, 0.12, 0, GOLD);
            world.spawnParticle(Particle.END_ROD, to, hit ? 8 : 3, 0.05, 0.05, 0.05, 0.12);
            if (hit) {
                world.spawnParticle(Particle.LAVA, to, 4);
                world.spawnParticle(Particle.FLAME, to, 18, 0.15, 0.2, 0.15, 0.06);
                sound("minecraft:item.firecharge.use", 0.7, 1.5, to, owner);
            }
            sound("minecraft:entity.firework_rocket.blast", hit ? 1.2 : 0.6, 1.8, to, owner);
            sound("minecraft:block.amethyst_cluster.break", hit ? 1.2 : 0.6, 1.6, to, owner);
        }

        @Override
        public void remove() {
            all.forEach(Entity::remove);
        }
    }
}
