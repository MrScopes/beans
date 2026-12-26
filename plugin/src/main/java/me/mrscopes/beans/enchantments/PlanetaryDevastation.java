package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import me.mrscopes.beans.world.Koth;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The planetary devastation ultimate's moon. A core is thrown up over a spot, tears the blocks under it out of the ground into a
 * turning moon with a ring of debris, holds the owner's enemies against it, then comes down and shatters.
 * <p>
 * The moon is block displays, each one drawn as a block that was there. What's built above the ground is really gone
 * after; the ground itself (below y 0), spawn, bedrock and black concrete stay, and are only copied when there's
 * nothing else to take. A piece's entity sits in the middle of the moon and its transformation puts it on the
 * surface: the client does all the moving in between, so a piece costs a packet every {@link #TURN} ticks.
 * The numbers are in planetary devastation.sk. Main thread only.
 */
public final class PlanetaryDevastation {
    /** ticks: the core flying up, a piece leaving the ground, a piece reaching the moon, between turns, coming down */
    private static final int LAUNCH = 10, TEAR = 12, FLY = 16, TURN = 8, SLOW_FALL = 6, FALL = 11;
    /** radians a tick */
    private static final float SPIN = 0.018f;
    /** how high its middle is over the ground, and the most blocks one cast takes */
    private static final int HEIGHT = 15, MOST_BLOCKS = 3000;
    private static final int RING = 26;
    /** the ground, and the walls (Protection) */
    private static final int GROUND = 0, EDGE = 101;
    private static final Particle.DustOptions EMBER = new Particle.DustOptions(Color.fromRGB(255, 150, 60), 1.6f);

    private static Plugin plugin;
    private static final List<Moon> MOONS = new ArrayList<>();

    private PlanetaryDevastation() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getScheduler().runTaskTimer(owner, () -> {
            for (Moon moon : List.copyOf(MOONS)) {
                boolean over = true;
                try {
                    over = moon.tick();
                } finally {
                    if (over) {
                        moon.remove();
                        MOONS.remove(moon);
                    }
                }
            }
        }, 1, 1);
    }

    public static void disable() {
        MOONS.forEach(Moon::remove);
        MOONS.clear();
    }

    /** everything planetary devastation.sk decides. radius: what it tears up and pulls in, size: the moon's own radius */
    public record Settings(double radius, double size, int gather, int hold, double pull, double crush, double impact) {}

    /** false if there's no room for one there (spawn, the mine, past the walls) */
    public static boolean cast(Player owner, Location aimed, Settings settings) {
        World world = aimed.getWorld();
        int x = aimed.getBlockX(), z = aimed.getBlockZ(), y = aimed.getBlockY();
        if (Math.abs(x) > EDGE || Math.abs(z) > EDGE) return false;
        // down through what it'll take: it comes down on what's left, not where a roof was
        while (y >= GROUND && (world.getBlockAt(x, y, z).isPassable() || takeable(world.getBlockAt(x, y, z)))) y--;
        Location ground = new Location(world, x + 0.5, y + 1, z + 0.5);
        if (y < GROUND - 1 || Bounds.in(ground, Bounds.SPAWN) || Bounds.in(ground, Bounds.MINE)) return false;
        MOONS.add(new Moon(owner, ground, settings));
        return true;
    }

    /** what's built above the ground, outside spawn and the mine (almighty push goes by it too) */
    static boolean takeable(Block block) {
        if (block.getY() < GROUND || Math.abs(block.getX()) > EDGE || Math.abs(block.getZ()) > EDGE) return false;
        Material type = block.getType();
        if (type.isAir() || type == Material.BLACK_CONCRETE || type.getHardness() < 0) return false;
        Location middle = block.getLocation().add(0.5, 0.5, 0.5);
        return !Bounds.in(middle, Bounds.SPAWN) && !Bounds.in(middle, Bounds.MINE) && !Koth.protects(block);
    }

    /** really takes it out. what's in a chest drops */
    static void take(Block block) {
        if (block.getState(false) instanceof Container) block.breakNaturally();
        else block.setType(Material.AIR, false);
    }

    /** a block of the moon, or of its ring */
    private static final class Piece {
        final BlockDisplay display;
        final Vector3f slot;
        final Quaternionf turned;
        final float size;
        final boolean ring;
        /** when it does the next thing, and whether it's up there */
        int next;
        boolean flying, there;

        Piece(BlockDisplay display, Vector3f slot, Quaternionf turned, float size, boolean ring, int next) {
            this.display = display;
            this.slot = slot;
            this.turned = turned;
            this.size = size;
            this.ring = ring;
            this.next = next;
        }
    }

    private static final class Moon {
        final Player owner;
        final World world;
        final Location ground;
        final Settings settings;
        final Vector center;
        final List<Piece> pieces = new ArrayList<>();
        final List<BlockDisplay> core = new ArrayList<>();
        /** what it takes, the closest first */
        final List<Block> blocks = new ArrayList<>();
        final List<LivingEntity> held = new ArrayList<>();
        final List<Vector3f> slots = new ArrayList<>();
        final int perPiece, gathered, falls, lands;
        final Quaternionf ringTilt = new Quaternionf().rotateXYZ(0.42f, 0, 0.2f);
        int age, taken;

        Moon(Player owner, Location ground, Settings settings) {
            this.owner = owner;
            this.ground = ground;
            this.settings = settings;
            world = ground.getWorld();
            center = ground.toVector().add(new Vector(0, HEIGHT, 0));

            double size = settings.size;
            // evenly over a ball, then roughened: it's a torn up lump, not a marble
            int surface = (int) Math.round(9 * size * size);
            double golden = Math.PI * (3 - Math.sqrt(5));
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int i = 0; i < surface; i++) {
                double up = 1 - 2 * (i + 0.5) / surface, flat = Math.sqrt(1 - up * up);
                double lump = 0.93 + 0.12 * Math.sin(3 * up + 1.3) * Math.cos(2 * golden * i) + random.nextDouble(-0.05, 0.12);
                slots.add(new Vector3f((float) (Math.cos(golden * i) * flat), (float) up, (float) (Math.sin(golden * i) * flat)).mul((float) (size * lump)));
            }
            java.util.Collections.shuffle(slots);
            for (int i = 0; i < RING; i++) {
                double angle = Math.PI * 2 * i / RING, out = size * random.nextDouble(1.65, 2);
                slots.add(new Vector3f((float) (Math.cos(angle) * out), random.nextFloat(-0.15f, 0.15f), (float) (Math.sin(angle) * out)));
            }
            findBlocks();
            perPiece = Math.max(1, (int) Math.ceil(blocks.size() / (double) slots.size()));
            gathered = LAUNCH + settings.gather;
            falls = gathered + TEAR + FLY + settings.hold;
            lands = falls + FALL;

            Location hand = owner.getEyeLocation();
            hand.setYaw(0);
            hand.setPitch(0);
            for (Material material : new Material[]{Material.SHROOMLIGHT, Material.MAGMA_BLOCK}) {
                BlockDisplay display = display(hand, material.createBlockData(), 0.3f, new Quaternionf());
                display.setBrightness(new Display.Brightness(15, 15));
                core.add(display);
            }
            sound("minecraft:entity.breeze.shoot", 1.2, 0.5, hand);
            sound("minecraft:block.respawn_anchor.charge", 1.5, 0.6, hand);
        }

        private BlockDisplay display(Location at, BlockData data, float size, Quaternionf turned) {
            return world.spawn(at, BlockDisplay.class, made -> {
                made.setPersistent(false);
                made.setBlock(data);
                made.setViewRange(3);
                made.setTeleportDuration(0);
                made.setTransformation(placed(new Vector3f(), turned, size));
            });
        }

        /** a block of that size with its middle there (a block display is drawn from its corner) */
        private static Transformation placed(Vector3f middle, Quaternionf turned, float size) {
            Vector3f corner = turned.transform(new Vector3f(-size / 2)).add(middle);
            return new Transformation(corner, new Quaternionf(turned), new Vector3f(size), new Quaternionf());
        }

        private static void glide(Display display, Transformation to, int ticks) {
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(ticks);
            display.setTransformation(to);
        }

        private static void move(Display display, Vector to, int ticks) {
            display.setTeleportDuration(ticks);
            display.teleport(to.toLocation(display.getWorld()));
        }

        private void sound(String sound, double volume, double pitch, Location at) {
            EnchantSounds.playAll("combat", sound, volume, pitch, at, owner);
        }

        // ---------- the ground ----------


        private void findBlocks() {
            int reach = (int) Math.ceil(settings.radius), x = ground.getBlockX(), z = ground.getBlockZ();
            int top = Math.min(world.getMaxHeight() - 1, (int) (center.getY() + settings.size));
            for (int dx = -reach; dx <= reach; dx++) {
                for (int dz = -reach; dz <= reach; dz++) {
                    if (dx * dx + dz * dz > settings.radius * settings.radius) continue;
                    for (int y = GROUND; y <= top; y++) {
                        Block block = world.getBlockAt(x + dx, y, z + dz);
                        if (!block.getType().isAir() && takeable(block)) blocks.add(block);
                    }
                }
            }
            // outward in ragged rings, each from the top
            java.util.Map<Block, Double> order = new java.util.HashMap<>();
            for (Block block : blocks) {
                double out = Math.hypot(block.getX() - x, block.getZ() - z);
                order.put(block, out - block.getY() * 0.25 + ThreadLocalRandom.current().nextDouble(2.5));
            }
            blocks.sort(Comparator.comparingDouble(order::get));
            if (blocks.size() > MOST_BLOCKS) blocks.subList(MOST_BLOCKS, blocks.size()).clear();
        }


        /** the next piece: off the blocks it takes, or a copy of the ground when they've run out */
        private void tear() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            int index = pieces.size();
            boolean ring = index >= slots.size() - RING;
            Block from = null;
            BlockData data = null;
            for (int i = 0; i < perPiece && taken < blocks.size(); i++) {
                Block block = blocks.get(taken++);
                // it could be gone or something else by now
                if (!takeable(block)) continue;
                BlockData was = block.getBlockData();
                if (from == null || was.getMaterial().isOccluding() && !data.getMaterial().isOccluding()) {
                    from = block;
                    data = was;
                }
                take(block);
            }
            if (from == null) {
                double angle = random.nextDouble(Math.PI * 2);
                double out = settings.radius * Math.sqrt(random.nextDouble()) * Math.min(1, 0.35 + index / (double) slots.size());
                from = world.getBlockAt((int) Math.floor(ground.getX() + Math.cos(angle) * out), GROUND - 1, (int) Math.floor(ground.getZ() + Math.sin(angle) * out));
                data = from.getBlockData();
            }
            if (!data.getMaterial().isOccluding()) {
                data = world.getBlockAt(from.getX(), GROUND - 1, from.getZ()).getBlockData();
                if (!data.getMaterial().isOccluding()) data = Material.STONE.createBlockData();
            }

            Quaternionf turned = new Quaternionf().rotateXYZ(random.nextFloat(6.28f), random.nextFloat(6.28f), random.nextFloat(6.28f));
            float size = ring ? random.nextFloat(0.3f, 0.75f) : random.nextFloat(1.35f, 1.85f);
            Location at = from.getLocation().add(0.5, 0.55, 0.5);
            BlockDisplay display = display(at, data, 1, new Quaternionf());
            // the client has to have it before it can glide
            pieces.add(new Piece(display, slots.get(index), turned, size, ring, age + 2));
            world.spawnParticle(Particle.BLOCK, at.add(0, 0.5, 0), 10, 0.4, 0.2, 0.4, data);
            if (index % 4 == 0) {
                sound("minecraft:block.deepslate.break", 1.2, random.nextDouble(0.5, 0.8), at);
                sound("minecraft:entity.breeze.idle_ground", 0.7, 0.5, at);
            }
        }

        // ---------- the moon ----------

        /** where a piece is at that age, around the middle */
        private Transformation orbit(Piece piece, int at, float spread, float scale) {
            Quaternionf spin = new Quaternionf();
            if (piece.ring) spin.set(ringTilt).rotateY(at * SPIN * 2.4f);
            else spin.rotateY(at * SPIN);
            Vector3f middle = spin.transform(new Vector3f(piece.slot)).mul(spread);
            return placed(middle, spin.mul(piece.turned, new Quaternionf()), piece.size * scale);
        }

        private void movePieces() {
            for (Piece piece : pieces) {
                if (piece.next > age) continue;
                if (piece.there) {
                    glide(piece.display, orbit(piece, age + TURN, 1, 1), TURN);
                    piece.next = age + TURN;
                } else if (piece.flying) {
                    move(piece.display, center, FLY);
                    glide(piece.display, orbit(piece, age + FLY, 1, 1), FLY);
                    piece.there = true;
                    piece.next = age + FLY;
                } else {
                    // it tears loose first: up a bit, tumbling
                    Vector up = piece.display.getLocation().toVector().add(new Vector(0, ThreadLocalRandom.current().nextDouble(1.5, 4), 0));
                    move(piece.display, up, TEAR);
                    glide(piece.display, placed(new Vector3f(), new Quaternionf(piece.turned).conjugate(), (1 + piece.size) / 2), TEAR);
                    piece.flying = true;
                    piece.next = age + TEAR;
                }
            }
        }

        /** the light in the middle, showing through the gaps: two blocks turned against each other */
        private void turnCore() {
            double grown = Math.min(1, Math.max(0.2, (age - LAUNCH + 10) / (double) (settings.gather + TEAR)));
            float size = (float) (settings.size * 1.02 * grown);
            for (int i = 0; i < core.size(); i++) {
                Quaternionf turned = new Quaternionf().rotateY((age + 10) * SPIN + i * 0.785f).rotateX(i * 0.785f);
                glide(core.get(i), placed(new Vector3f(), turned, size), 10);
            }
        }

        // ---------- everyone near it ----------

        private boolean target(LivingEntity entity) {
            if (entity instanceof Player player && (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR)) return false;
            return Enchants.enemy(owner, entity);
        }

        /** the owner's enemies in the column from the ground to over the moon */
        private List<LivingEntity> enemies() {
            double radius = settings.radius;
            BoundingBox box = new BoundingBox(center.getX() - radius, ground.getY() - 1.5, center.getZ() - radius, center.getX() + radius, center.getY() + settings.size + 5, center.getZ() + radius);
            List<LivingEntity> found = new ArrayList<>();
            for (org.bukkit.entity.Entity entity : world.getNearbyEntities(box, each -> each instanceof LivingEntity)) {
                double dx = entity.getX() - center.getX(), dz = entity.getZ() - center.getZ();
                if (dx * dx + dz * dz <= radius * radius && target((LivingEntity) entity)) found.add((LivingEntity) entity);
            }
            return found;
        }

        private void hurt(LivingEntity entity, double damage) {
            SkriptBridge.call("damage", entity, owner, damage, "planetary_devastation", true, false);
        }

        private void pull() {
            Location middle = center.toLocation(world);
            // it starts weak: there's a moment to run
            double strength = settings.pull * Math.min(1, 0.45 + 0.55 * (age - LAUNCH) / Math.max(1, settings.gather));
            boolean crush = (age - LAUNCH) % 20 == 19;
            held.clear();
            for (LivingEntity entity : enemies()) {
                if (Shots.shielded(middle, entity, owner)) continue;
                Vector way = center.clone().subtract(entity.getBoundingBox().getCenter());
                double away = way.length();
                entity.setFallDistance(0);
                // or the server kicks them for flying
                if (entity instanceof CraftPlayer player) player.getHandle().connection.resetFlyingTicks();
                if (away < settings.size + 1.2) {
                    held.add(entity);
                    // against the surface, barely moving
                    entity.setVelocity(entity.getVelocity().multiply(0.3).add(way.multiply(0.06)).add(new Vector(0, 0.05, 0)));
                    if (crush) {
                        hurt(entity, settings.crush);
                        sound("minecraft:block.grindstone.use", 0.7, 0.5, entity.getLocation());
                    }
                } else {
                    entity.setVelocity(entity.getVelocity().multiply(0.55).add(way.multiply(strength * 0.45 / away)).add(new Vector(0, 0.04, 0)));
                }
            }
        }

        private void dust() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            // how far it reaches, and what it draws up
            for (int i = 0; i < 28; i++) {
                double angle = Math.PI * 2 * i / 28 + age * 0.02;
                world.spawnParticle(Particle.DUST, center.getX() + Math.cos(angle) * settings.radius, ground.getY() + 0.2, center.getZ() + Math.sin(angle) * settings.radius, 1, 0.1, 0.1, 0.1, 0, EMBER);
            }
            for (int i = 0; i < 8; i++) {
                double angle = random.nextDouble(Math.PI * 2), out = settings.radius * random.nextDouble(0.3, 1);
                // count 0: the offset is the way it goes
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, center.getX() + Math.cos(angle) * out, ground.getY() + 0.3, center.getZ() + Math.sin(angle) * out, 0, -Math.cos(angle) * 0.5, 1, -Math.sin(angle) * 0.5, 0.18);
            }
        }

        // ---------- its life ----------

        /** true once it's over */
        boolean tick() {
            if (!owner.isOnline()) return true;
            // the display that holds it can go when its chunk unloads: nobody's there then
            if (!core.getFirst().isValid()) return true;
            age++;
            if (age == 2) for (BlockDisplay display : core) move(display, center, LAUNCH);
            if (age == LAUNCH) {
                Location middle = center.toLocation(world);
                sound("minecraft:block.beacon.power_select", 3, 0.5, middle);
                sound("minecraft:entity.warden.roar", 2, 0.5, middle);
            }
            if (age > LAUNCH && age <= gathered) {
                int due = (int) Math.ceil(slots.size() * (age - LAUNCH) / (double) settings.gather);
                while (pieces.size() < due) tear();
            }
            if (age > LAUNCH && age < falls) {
                if (age % 10 == 0) turnCore();
                if (age % 3 == 0) dust();
                if (age % 24 == 0) sound("minecraft:block.beacon.ambient", 3, 0.5, center.toLocation(world));
                pull();
            }
            movePieces();
            if (age == falls) {
                Location middle = center.toLocation(world);
                sound("minecraft:entity.ender_dragon.growl", 2.5, 0.5, middle);
                sound("minecraft:item.mace.smash_air", 2.5, 0.5, middle);
                fallTo(0.2, SLOW_FALL);
            } else if (age == falls + SLOW_FALL) fallTo(1, FALL - SLOW_FALL);
            if (age > falls && age < lands) {
                // whoever it held rides down with it
                for (LivingEntity entity : held) {
                    if (!entity.isValid() || entity.isDead()) continue;
                    entity.setFallDistance(0);
                    entity.setVelocity(new Vector(0, -(center.getY() - ground.getY()) / FALL, 0));
                }
                world.spawnParticle(Particle.LAVA, center.toLocation(world).subtract(0, (center.getY() - ground.getY()) * (age - falls) / FALL, 0), 12, settings.size, settings.size, settings.size);
            }
            if (age == lands) land();
            return age >= lands + 22;
        }

        private void fallTo(double part, int ticks) {
            Vector to = center.clone().subtract(new Vector(0, (center.getY() - ground.getY() - settings.size * 0.4) * part, 0));
            for (Piece piece : pieces) move(piece.display, to, ticks);
            for (BlockDisplay display : core) move(display, to, ticks);
        }

        private void land() {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            Location at = ground.clone().add(0, 1, 0);
            for (LivingEntity entity : enemies()) {
                if (entity.getY() > ground.getY() + settings.size * 2 + 2 && !held.contains(entity)) continue;
                entity.setFallDistance(0);
                if (Shots.shielded(at, entity, owner)) continue;
                hurt(entity, settings.impact);
                Vector away = entity.getLocation().toVector().subtract(ground.toVector()).setY(0);
                if (away.lengthSquared() < 0.01) away = new Vector(random.nextDouble(-1, 1), 0, random.nextDouble(-1, 1));
                if (away.lengthSquared() > 0) away.normalize();
                entity.setVelocity(away.multiply(0.9).setY(0.65));
            }

            // the last of what's under it
            int reach = (int) Math.ceil(settings.size + 1);
            for (int x = -reach; x <= reach; x++) for (int y = 0; y <= reach; y++) for (int z = -reach; z <= reach; z++) {
                if (x * x + y * y + z * z > (settings.size + 1) * (settings.size + 1)) continue;
                Block block = world.getBlockAt(ground.getBlockX() + x, ground.getBlockY() + y, ground.getBlockZ() + z);
                if (takeable(block)) take(block);
            }

            // it bursts along the ground, the pieces shrinking away
            for (Piece piece : pieces) {
                piece.next = Integer.MAX_VALUE;
                Transformation out = orbit(piece, age + 30, 1, 0.02f);
                Vector3f way = out.getTranslation();
                float spread = random.nextFloat(1.8f, 3.6f);
                way.set(way.x * spread, Math.max(0.2f, way.y * 0.6f) + random.nextFloat(-1.5f, 2.5f), way.z * spread);
                glide(piece.display, out, random.nextInt(10, 20));
            }
            for (BlockDisplay display : core) glide(display, placed(new Vector3f(), new Quaternionf(), 0.01f), 4);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, at, 4, settings.size, 0.5, settings.size);
            world.spawnParticle(Particle.FLASH, at, 1, Color.fromRGB(255, 190, 120));
            BlockData debris = pieces.isEmpty() ? Material.STONE.createBlockData() : pieces.get(random.nextInt(pieces.size())).display.getBlock();
            world.spawnParticle(Particle.BLOCK, at, 250, settings.radius * 0.45, 0.6, settings.radius * 0.45, debris);
            for (int i = 0; i < 70; i++) {
                double angle = Math.PI * 2 * i / 70;
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, at, 0, Math.cos(angle), 0.06, Math.sin(angle), settings.radius * 0.045);
            }
            sound("minecraft:entity.generic.explode", 4, 0.5, at);
            sound("minecraft:item.mace.smash_ground_heavy", 4, 0.5, at);
            sound("minecraft:entity.lightning_bolt.impact", 3, 0.5, at);
        }

        void remove() {
            for (Piece piece : pieces) piece.display.remove();
            for (BlockDisplay display : core) display.remove();
        }
    }
}
