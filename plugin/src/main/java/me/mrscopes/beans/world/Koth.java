package me.mrscopes.beans.world;

import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * King of the hill: an arena on a random free spot of the surface, and who holds the middle of it. When it runs,
 * how long everything takes, what it says and what it pays are events/koth.sk's (kothName, kothUpdate, kothTaken,
 * kothProtected, kothWon, kothNobody).
 * <ul>
 * <li>a side is a clan, or a player without one</li>
 * <li>the only side in the zone takes the hill after a few seconds, which puts a short timer back up</li>
 * <li>whoever holds it and is in the zone when time runs out wins. While sides still fight over it (or one is about
 * to take it) it goes on, up to a limit</li>
 * </ul>
 * Nothing can change blocks in or around it. What was there comes back afterwards. Main thread only.
 */
public final class Koth {
    /** the arena, what's kept free around it, the zone (and the height it reaches), and how high the arena goes */
    private static final double ARENA = 14.5, GUARDED = 18, ZONE = 5.6, ZONE_TOP = 7;
    private static final int TOP = 14;
    /** the middle stays this far inside the map and away from spawn's corner */
    private static final int REACH = 80, SPAWN_REACH = 50;
    /** ticks it takes to go up or down, and how long it stays after the end */
    private static final int BUILD = 40, STAY = 160;
    private static final int TURN = 20;

    private static Plugin plugin;
    private static Koth running;

    /** everything koth.sk decides, in ticks */
    public record Times(int length, int claim, int extend, int most) {}

    private enum Look {
        FREE(Material.LIGHT_BLUE_STAINED_GLASS, Color.fromRGB(90, 200, 255)),
        HELD(Material.YELLOW_STAINED_GLASS, Color.fromRGB(255, 205, 70)),
        CONTESTED(Material.RED_STAINED_GLASS, Color.fromRGB(255, 70, 70));

        final Material glass;
        final Particle.DustOptions dust;

        Look(Material glass, Color color) {
            this.glass = glass;
            dust = new Particle.DustOptions(color, 1.3f);
        }
    }

    private record Placed(Block block, BlockData data, double order) {}

    private final World world;
    private final int x, z;
    private final Times times;
    private final List<BlockState> before = new ArrayList<>();
    private final List<Placed> arena = new ArrayList<>();
    /** the blocks that show who has it */
    private final List<Block> lights = new ArrayList<>();
    private final List<BlockDisplay> crown = new ArrayList<>(), beam = new ArrayList<>();
    private TextDisplay text;

    private int age, left, built, ending = -1;
    private String holder, holderName = "", claimer, claimerName = "";
    private int claimed, gone;
    private Look look = Look.FREE;
    private String state = "free";

    // ---------- from outside ----------

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getScheduler().runTaskTimer(owner, () -> {
            Koth koth = running;
            if (koth == null) return;
            boolean over = true;
            try {
                over = koth.tick();
            } finally {
                if (over) koth.remove();
            }
        }, 1, 1);
        Bukkit.getPluginManager().registerEvents(new Guard(), owner);
    }

    public static void disable() {
        if (running != null) running.remove();
    }

    /** where it is, null if there's none */
    public static Location location() {
        return running == null ? null : new Location(running.world, running.x + 0.5, 2, running.z + 0.5);
    }

    /** whether it can still be won */
    public static boolean open() {
        return running != null && running.ending < 0;
    }

    /** whether nothing may change this block */
    public static boolean protects(Location at) {
        return running != null && at.getWorld() == running.world && at.getBlockY() >= -1
                && Math.hypot(at.getBlockX() - running.x, at.getBlockZ() - running.z) <= GUARDED;
    }

    public static boolean protects(Block block) {
        return running != null && protects(block.getLocation());
    }

    /** false if one is up already or there's no room anywhere */
    public static boolean start(World world, Times times) {
        if (running != null) return false;
        int[] spot = spot(world);
        if (spot == null) return false;
        running = new Koth(world, spot[0], spot[1], times);
        return true;
    }

    /** takes it down right away, nobody wins */
    public static boolean stop() {
        if (running == null) return false;
        running.remove();
        return true;
    }

    // ---------- the spot ----------

    /** the emptiest of a few random ones, so it's rarely on top of someone's base */
    private static int[] spot(World world) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int[] best = null;
        int least = Integer.MAX_VALUE;
        for (int tries = 0, checked = 0; tries < 200 && checked < 12 && least > 0; tries++) {
            int x = random.nextInt(-REACH, REACH + 1), z = random.nextInt(-REACH, REACH + 1);
            if (x > SPAWN_REACH && z > SPAWN_REACH || !flat(world, x, z)) continue;
            checked++;
            int blocks = 0;
            for (int dx = -14; dx <= 14; dx += 2) for (int dz = -14; dz <= 14; dz += 2) for (int y = 0; y <= TOP; y++) {
                if (!world.getBlockAt(x + dx, y, z + dz).getType().isAir()) blocks++;
            }
            if (blocks < least) {
                least = blocks;
                best = new int[]{x, z};
            }
        }
        return best;
    }

    /** the map's own floor is under all of it: not the mine, a wall or spawn, and nothing (mud) is about to change back */
    private static boolean flat(World world, int x, int z) {
        for (int dx = -15; dx <= 15; dx++) for (int dz = -15; dz <= 15; dz++) {
            if (Math.hypot(dx, dz) <= 15 && world.getBlockAt(x + dx, -1, z + dz).getType() != Material.GRAY_CONCRETE) return false;
        }
        return !Bounds.in(new Location(world, x, 1, z), Bounds.SPAWN);
    }

    // ---------- the arena ----------

    private Koth(World world, int x, int z, Times times) {
        this.world = world;
        this.x = x;
        this.z = z;
        this.times = times;
        left = times.length;
        forChunks(chunk -> chunk.addPluginChunkTicket(plugin));
        design();
        clear();
    }

    private void forChunks(java.util.function.Consumer<org.bukkit.Chunk> run) {
        for (int cx = x - 16 >> 4; cx <= x + 16 >> 4; cx++) for (int cz = z - 16 >> 4; cz <= z + 16 >> 4; cz++) run.accept(world.getChunkAt(cx, cz));
    }

    private Block block(int dx, int y, int dz) {
        return world.getBlockAt(x + dx, y, z + dz);
    }

    /** remembers what's there (chests with what's in them) and takes it away */
    private void clear() {
        for (int dx = -15; dx <= 15; dx++) for (int dz = -15; dz <= 15; dz++) for (int y = 0; y <= TOP; y++) {
            Block block = block(dx, y, dz);
            if (Math.hypot(dx, dz) <= ARENA && !block.getType().isAir()) before.add(block.getState());
        }
        for (BlockState was : before) {
            // or it drops what's inside
            if (was.getBlock().getState(false) instanceof Container container) {
                (container instanceof Chest chest ? chest.getBlockInventory() : container.getInventory()).clear();
            }
        }
        for (BlockState was : before) was.getBlock().setType(Material.AIR, false);
    }

    private static BlockData pick(Material... materials) {
        return materials[ThreadLocalRandom.current().nextInt(materials.length)].createBlockData();
    }

    /** a round stone floor, a raised zone with a ring of light, three low walls and six claws bent over it */
    private void design() {
        Map<Block, BlockData> blocks = new LinkedHashMap<>();
        Set<Block> glass = new HashSet<>();
        for (int dx = -14; dx <= 14; dx++) for (int dz = -14; dz <= 14; dz++) {
            double out = Math.hypot(dx, dz);
            boolean line = dx == 0 || dz == 0 || Math.abs(dx) == Math.abs(dz);
            boolean ring = out > 4.5 && out <= 5.5, middle = dx == 0 && dz == 0;
            if (out > 13.5) continue;
            Block floor = block(dx, 0, dz), top = block(dx, 1, dz);
            if (out > 12.5) blocks.put(floor, Material.POLISHED_DEEPSLATE_SLAB.createBlockData());
            else if (ring || middle) blocks.put(floor, Material.SEA_LANTERN.createBlockData());
            else if (out > 11.5) blocks.put(floor, Material.POLISHED_BLACKSTONE_BRICKS.createBlockData());
            else if (line) blocks.put(floor, Material.POLISHED_DEEPSLATE.createBlockData());
            else blocks.put(floor, pick(Material.DEEPSLATE_TILES, Material.DEEPSLATE_TILES, Material.DEEPSLATE_TILES, Material.CRACKED_DEEPSLATE_TILES));

            if (ring || middle) {
                blocks.put(top, Look.FREE.glass.createBlockData());
                glass.add(top);
            } else if (out <= 4.5) {
                blocks.put(top, (line ? Material.CHISELED_POLISHED_BLACKSTONE : Material.POLISHED_BLACKSTONE).createBlockData());
            } else if (out <= 6.5) blocks.put(top, Material.POLISHED_BLACKSTONE_SLAB.createBlockData());

            // the walls, between every other pair of claws
            double angle = Math.toDegrees(Math.atan2(dz, dx)) + 360;
            double off = Math.abs((angle + 60) % 120 - 60);
            if (out > 8.5 && out <= 9.5 && off < 14) {
                blocks.put(top, pick(Material.DEEPSLATE_BRICKS, Material.DEEPSLATE_BRICKS, Material.CRACKED_DEEPSLATE_BRICKS));
                blocks.put(block(dx, 2, dz), Material.DEEPSLATE_BRICK_SLAB.createBlockData());
            }
        }
        for (int claw = 0; claw < 6; claw++) {
            double angle = Math.toRadians(30 + claw * 60);
            for (double up = 0; up <= 10; up += 0.25) {
                double out = 11 - 4.5 * up * up / 100, thick = 1.45 - 0.08 * up;
                double cx = Math.cos(angle) * out, cz = Math.sin(angle) * out;
                for (int dx = (int) Math.floor(cx - 2); dx <= cx + 2; dx++) for (int dz = (int) Math.floor(cz - 2); dz <= cz + 2; dz++) {
                    int y = 1 + (int) up;
                    if (Math.hypot(dx - cx, dz - cz) > thick) continue;
                    blocks.put(block(dx, y, dz), up < 4 ? pick(Material.POLISHED_BLACKSTONE_BRICKS, Material.POLISHED_BLACKSTONE_BRICKS, Material.CRACKED_POLISHED_BLACKSTONE_BRICKS)
                            : Material.DEEPSLATE_TILES.createBlockData());
                }
            }
            int tipX = (int) Math.round(Math.cos(angle) * 6.5), tipZ = (int) Math.round(Math.sin(angle) * 6.5);
            blocks.put(block(tipX, 12, tipZ), Material.SEA_LANTERN.createBlockData());
        }
        blocks.forEach((block, data) -> arena.add(new Placed(block, data, Math.hypot(block.getX() - x, block.getZ() - z) + block.getY() * 1.5 + ThreadLocalRandom.current().nextDouble(1.5))));
        arena.sort(Comparator.comparingDouble(Placed::order));
        lights.addAll(glass);
    }

    /** it goes up from the middle outwards */
    private void build() {
        int until = Math.min(arena.size(), (int) Math.ceil(arena.size() * (age / (double) BUILD)));
        while (built < until) {
            Placed next = arena.get(built++);
            next.block.setBlockData(next.data, false);
            if (built % 12 == 0) world.spawnParticle(Particle.BLOCK, next.block.getLocation().add(0.5, 0.5, 0.5), 6, 0.4, 0.4, 0.4, next.data);
        }
        if (age % 4 == 0) sound("minecraft:block.deepslate_tiles.place", 2, 0.6f);
        free();
    }

    /** and comes down the other way around, then what was there before is back */
    private void unbuild() {
        int until = Math.max(0, (int) (arena.size() * ((STAY + BUILD - ending) / (double) BUILD)));
        while (built > until) arena.get(--built).block.setType(Material.AIR, false);
        if (ending % 4 == 0) sound("minecraft:block.deepslate_tiles.break", 2, 0.6f);
    }

    /** nobody gets stuck in it: up to where there's room */
    private void free() {
        for (Player player : world.getPlayers()) {
            Location at = player.getLocation();
            if (Math.hypot(at.getX() - x - 0.5, at.getZ() - z - 0.5) > ARENA + 1 || at.getY() > TOP + 2 || at.getY() < -1 || player.getGameMode() == GameMode.SPECTATOR) continue;
            if (!world.hasCollisionsIn(player.getBoundingBox().expand(-0.05))) continue;
            Location to = at.clone();
            to.setY(Math.floor(at.getY()));
            for (int up = 0; up < 40; up++) {
                to.add(0, 0.5, 0);
                if (!world.hasCollisionsIn(player.getBoundingBox().shift(to.clone().subtract(at)).expand(-0.05))) break;
            }
            player.teleport(to);
        }
    }

    // ---------- what floats over it ----------

    private static Transformation placed(Vector3f middle, Quaternionf turned, Vector3f size) {
        return new Transformation(turned.transform(new Vector3f(size).mul(-0.5f)).add(middle), new Quaternionf(turned), size, new Quaternionf());
    }

    private BlockDisplay display(double y, Material material, Transformation at) {
        return world.spawn(new Location(world, x + 0.5, y, z + 0.5), BlockDisplay.class, made -> {
            made.setPersistent(false);
            made.setBlock(material.createBlockData());
            made.setBrightness(new Display.Brightness(15, 15));
            made.setViewRange(6);
            made.setTransformation(at);
        });
    }

    private void displays() {
        beam.add(display(2, look.glass, placed(new Vector3f(0, 45, 0), new Quaternionf(), new Vector3f(0.7f, 90, 0.7f))));
        beam.add(display(2, Material.WHITE_STAINED_GLASS, placed(new Vector3f(0, 45, 0), new Quaternionf(), new Vector3f(0.3f, 90, 0.3f))));
        for (int i = 0; i < 16; i++) crown.add(display(9.5, i % 2 == 0 ? Material.GOLD_BLOCK : Material.RAW_GOLD_BLOCK, crownPart(i, 0)));
        text = world.spawn(new Location(world, x + 0.5, 7, z + 0.5), TextDisplay.class, made -> {
            made.setPersistent(false);
            made.setBillboard(Display.Billboard.CENTER);
            made.setBrightness(new Display.Brightness(15, 15));
            made.setBackgroundColor(Color.fromARGB(150, 10, 10, 16));
            made.setViewRange(2);
            made.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(1.6f), new Quaternionf()));
        });
    }

    /** eight pieces of band and eight points, turned that far */
    private static Transformation crownPart(int part, float turn) {
        Quaternionf turned = new Quaternionf().rotateY(turn + (part % 8) * (float) Math.PI / 4);
        boolean band = part < 8;
        Vector3f middle = turned.transform(new Vector3f(0, band ? 0 : part % 2 == 0 ? 0.65f : 0.5f, 1.15f));
        return placed(middle, turned, band ? new Vector3f(1, 0.5f, 0.2f) : new Vector3f(0.28f, part % 2 == 0 ? 0.9f : 0.6f, 0.22f));
    }

    private void turnCrown() {
        for (int i = 0; i < crown.size(); i++) {
            crown.get(i).setInterpolationDelay(0);
            crown.get(i).setInterpolationDuration(TURN);
            crown.get(i).setTransformation(crownPart(i, (age + TURN) * 0.025f));
        }
    }

    private void look(Look now) {
        if (now == look) return;
        look = now;
        for (Block light : lights) light.setType(now.glass, false);
        if (!beam.isEmpty()) beam.getFirst().setBlock(now.glass.createBlockData());
    }

    private void ring() {
        for (int i = 0; i < 24; i++) {
            double angle = Math.PI * 2 * i / 24 + age * 0.02;
            world.spawnParticle(Particle.DUST, x + 0.5 + Math.cos(angle) * ZONE, 2.2, z + 0.5 + Math.sin(angle) * ZONE, 1, 0, 0.1, 0, 0, look.dust);
        }
    }

    private void sound(String sound, float volume, float pitch) {
        world.playSound(new Location(world, x + 0.5, 3, z + 0.5), sound, volume, pitch);
    }

    // ---------- who has it ----------

    private static String side(Player player) {
        Object clan = SkriptBridge.get("clan::" + SkriptBridge.key(player));
        return clan == null ? "player " + player.getUniqueId() : "clan " + clan;
    }

    /** everyone in the zone who counts, by side */
    private Map<String, List<Player>> inside() {
        Map<String, List<Player>> sides = new LinkedHashMap<>();
        for (Player player : world.getPlayers()) {
            if (player.isDead() || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) continue;
            Location at = player.getLocation();
            if (at.getY() < 1.4 || at.getY() > ZONE_TOP || Math.hypot(at.getX() - x - 0.5, at.getZ() - z - 0.5) > ZONE) continue;
            String key = SkriptBridge.key(player);
            if (SkriptBridge.get("-vanish::" + key) != null) continue;
            // nobody could get them out
            if (SkriptBridge.get("pvp protection::" + key) != null) {
                if (age % 20 == 0) SkriptBridge.call("kothProtected", player);
                continue;
            }
            sides.computeIfAbsent(side(player), side -> new ArrayList<>()).add(player);
        }
        return sides;
    }

    private static String name(Player player) {
        String name = SkriptBridge.callText("kothName", player);
        return name == null ? player.getName() : name;
    }

    private void fight() {
        Map<String, List<Player>> sides = inside();
        String only = sides.size() == 1 ? sides.keySet().iterator().next() : null;

        if (only == null || only.equals(holder)) {
            claimer = null;
            claimed = 0;
        } else {
            if (!only.equals(claimer)) {
                claimer = only;
                claimerName = name(sides.get(only).getFirst());
                claimed = 0;
            }
            if (claimed++ % 20 == 0) sound("minecraft:block.note_block.hat", 1.5f, 0.8f + claimed * 0.01f);
        }
        if (claimer != null && claimed >= times.claim) {
            holder = claimer;
            holderName = claimerName;
            claimer = null;
            claimed = 0;
            gone = 0;
            left = Math.max(left, Math.min(times.extend, times.most - age));
            sound("minecraft:block.beacon.power_select", 3, 1.2f);
            SkriptBridge.call("kothTaken", sides.get(holder).getFirst());
        } else if (holder != null) {
            // stepping out for a moment doesn't lose it
            gone = sides.containsKey(holder) ? 0 : gone + 1;
            if (gone >= times.claim) {
                holder = null;
                holderName = "";
            }
        }

        look(sides.size() > 1 ? Look.CONTESTED : holder != null ? Look.HELD : Look.FREE);
        String now = sides.size() > 1 ? "contested" : claimer != null ? "claiming" : holder != null ? "held" : "free";
        if (left > 0) left--;
        if (!now.equals(state) || age % 20 == 0) {
            state = now;
            say();
        }

        if (left > 0) return;
        List<Player> winners = holder == null ? null : sides.get(holder);
        // nobody in it, only the holder in it, or it's gone on long enough
        if (sides.isEmpty() || winners != null && sides.size() == 1 || age >= times.most) end(winners == null ? null : winners.getFirst());
    }

    /** the bar and the text over the zone, both koth.sk's */
    private void say() {
        String name = state.equals("claiming") ? claimerName : holderName;
        String shown = SkriptBridge.callText("kothUpdate", state, name, (long) Math.ceil(left / 20d), (long) times.length / 20);
        if (text != null && shown != null) text.text(Texts.parse(shown));
    }

    // ---------- its life ----------

    /** true once it's all gone */
    private boolean tick() {
        age++;
        if (age <= BUILD) {
            build();
            if (age == BUILD) {
                displays();
                say();
                sound("minecraft:block.end_portal.spawn", 1.5f, 1.4f);
            }
            return false;
        }
        if (age % TURN == 0) turnCrown();
        if (ending < 0) {
            if (age % 5 == 0) ring();
            fight();
            return false;
        }
        ending++;
        if (ending == STAY) dropDisplays();
        if (ending > STAY) unbuild();
        return ending >= STAY + BUILD;
    }

    /** winner: one of the winning side, null for nobody */
    private void end(Player winner) {
        ending = 0;
        look(winner == null ? Look.FREE : Look.HELD);
        if (text != null) text.remove();
        text = null;
        if (winner == null) {
            sound("minecraft:block.beacon.deactivate", 3, 0.8f);
            SkriptBridge.call("kothNobody");
            return;
        }
        Location middle = new Location(world, x + 0.5, 4, z + 0.5);
        world.strikeLightningEffect(middle);
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, middle, 250, 3, 2, 3, 0.6);
        world.spawnParticle(Particle.FIREWORK, middle, 200, 1, 1, 1, 0.35);
        SkriptBridge.call("kothWon", winner);
    }

    private void dropDisplays() {
        crown.forEach(BlockDisplay::remove);
        beam.forEach(BlockDisplay::remove);
        if (text != null) text.remove();
        crown.clear();
        beam.clear();
        text = null;
    }

    /** everything as it was */
    private void remove() {
        running = null;
        dropDisplays();
        while (built > 0) arena.get(--built).block.setType(Material.AIR, false);
        for (BlockState was : before) was.update(true, false);
        free();
        forChunks(chunk -> chunk.removePluginChunkTicket(plugin));
        SkriptBridge.call("kothGone");
    }

    // ---------- nothing changes it ----------

    private static final class Guard implements Listener {
        private static void keep(Cancellable event, Block block) {
            if (protects(block)) event.setCancelled(true);
        }

        @EventHandler(ignoreCancelled = true, priority = EventPriority.LOW)
        public void onBreak(BlockBreakEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true, priority = EventPriority.LOW)
        public void onPlace(BlockPlaceEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onEmpty(PlayerBucketEmptyEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onFill(PlayerBucketFillEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onFlow(BlockFromToEvent event) {
            keep(event, event.getToBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onIgnite(BlockIgniteEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onBurn(BlockBurnEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onChange(EntityChangeBlockEvent event) {
            keep(event, event.getBlock());
        }

        @EventHandler(ignoreCancelled = true)
        public void onExplode(EntityExplodeEvent event) {
            event.blockList().removeIf(Koth::protects);
        }

        @EventHandler(ignoreCancelled = true)
        public void onExplode(BlockExplodeEvent event) {
            event.blockList().removeIf(Koth::protects);
        }

        @EventHandler(ignoreCancelled = true)
        public void onPush(BlockPistonExtendEvent event) {
            keep(event, event.getBlock().getRelative(event.getDirection()));
            for (Block block : event.getBlocks()) keep(event, block.getRelative(event.getDirection()));
        }

        @EventHandler(ignoreCancelled = true)
        public void onPull(BlockPistonRetractEvent event) {
            for (Block block : event.getBlocks()) keep(event, block);
        }
    }
}
