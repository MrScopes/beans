package me.mrscopes.beans.mine;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import me.mrscopes.beans.mine.FastBlocks.MaterialAmount;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Mine block clearing with as little as possible on the main thread, FAWE-style but without its
 * section swap (a swap would undo anything the main thread changed in between, like a mine reset).
 * <p>
 * Off the main thread: which blocks to touch, grouped by chunk section, and afterwards the counts,
 * the relight and the result. On the main thread: one writer that runs every tick for at most
 * {@link #budgetNanos} and writes straight into chunk sections (no per-block heightmap, POI,
 * light or neighbour work, unlike level.setBlock), breaking a block only if it's still a mine
 * block, then sends each changed section to its viewers as one packet. Jobs that don't fit in a
 * tick carry on next tick, so mining can never take more than the budget out of any tick.
 * <p>
 * Lighting goes to the light engine's own threads (starlight relight of the touched chunks).
 * Heightmaps aren't updated: the mine has a roof, so its columns' tops never change.
 */
public final class AsyncBlocks {

    private AsyncBlocks() {}

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** Main-thread time the writer may use each tick. */
    public static volatile long budgetNanos = 2_000_000;

    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "beans-async-blocks");
        thread.setDaemon(true);
        return thread;
    });

    private static final ConcurrentLinkedQueue<Job> INCOMING = new ConcurrentLinkedQueue<>();
    private static final ArrayDeque<Job> RUNNING = new ArrayDeque<>(); // main thread only
    private static BukkitTask writer;

    // ------------------------------------------------------------------ stats

    /** Main-thread nanoseconds spent writing, blocks broken and jobs finished since the last read. */
    private static final AtomicLong MAIN_NANOS = new AtomicLong();
    private static final AtomicLong MAIN_MAX_TICK_NANOS = new AtomicLong();
    private static final AtomicLong BLOCKS = new AtomicLong();
    private static final AtomicLong JOBS = new AtomicLong();

    /** "jobs=.. blocks=.. mainMs=.. maxTickMs=.. queued=..", resetting the counters. */
    public static String stats() {
        return String.format("jobs=%d blocks=%d mainMs=%.3f maxTickMs=%.3f queued=%d",
                JOBS.getAndSet(0), BLOCKS.getAndSet(0), MAIN_NANOS.getAndSet(0) / 1e6,
                MAIN_MAX_TICK_NANOS.getAndSet(0) / 1e6, RUNNING.size() + INCOMING.size());
    }

    // ------------------------------------------------------------- lifecycle

    public static void enable(Plugin plugin) {
        writer = Bukkit.getScheduler().runTaskTimer(plugin, AsyncBlocks::write, 1, 1);
    }

    /** Finishes whatever is queued right away (the plugin is going down), then stops. */
    public static void disable() {
        if (writer != null) writer.cancel();
        writer = null;
        budgetNanos = Long.MAX_VALUE;
        write();
    }

    // ------------------------------------------------------------------- api

    /**
     * Only blocks inside these bounds are ever touched (the "mine" bound, set from mine.sk), so an
     * edit near the edge can't eat into spawn or the walls. Unset: no limit.
     */
    private static volatile int[] bounds;

    public static void setBounds(int x1, int y1, int z1, int x2, int y2, int z2) {
        bounds = new int[]{Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2), Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2)};
    }

    /** Whether a block is in the mine. False until the bounds are set. */
    public static boolean inBounds(int x, int y, int z) {
        int[] box = bounds;
        return box != null && x >= box[0] && y >= box[1] && z >= box[2] && x <= box[3] && y <= box[4] && z <= box[5];
    }

    /**
     * Clears every mine block (stone, ores, obsidian) within radius of center, like
     * {@link FastBlocks#nuke}. Completes off the main thread once the blocks are gone, with what
     * was broken (obsidian is broken but not counted, as before).
     */
    public static CompletableFuture<List<MaterialAmount>> nuke(Location center, double radius) {
        return sphere(center, radius, true);
    }

    /** Every mine block within radius of center's block, offsets measured block to block like nuke. */
    public static CompletableFuture<List<MaterialAmount>> sphere(Location center, double radius, boolean breakObsidian) {
        if (center == null || center.getWorld() == null) return CompletableFuture.completedFuture(new ArrayList<>());
        int cx = center.getBlockX(), cy = center.getBlockY(), cz = center.getBlockZ();
        return submit(center.getWorld(), breakObsidian, job -> {
            int max = (int) Math.ceil(radius);
            double squared = radius * radius;
            for (int x = -max; x <= max; x++)
                for (int y = -max; y <= max; y++)
                    for (int z = -max; z <= max; z++)
                        if (x * x + y * y + z * z <= squared) job.add(cx + x, cy + y, cz + z);
        });
    }

    /** Every mine block in the box, corners included (jackhammer's layers). Obsidian stays. */
    public static CompletableFuture<List<MaterialAmount>> box(org.bukkit.World world, int x1, int y1, int z1, int x2, int y2, int z2) {
        return submit(world, false, job -> {
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                    for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++)
                        job.add(x, y, z);
        });
    }

    /**
     * Every mine block whose center is within radius of a point along the ray: origin + direction
     * * stepLength * i for i in 1..steps (beam). Obsidian stays.
     */
    public static CompletableFuture<List<MaterialAmount>> beam(Location origin, org.bukkit.util.Vector direction, int steps, double stepLength, double radius) {
        if (origin == null || origin.getWorld() == null) return CompletableFuture.completedFuture(new ArrayList<>());
        double ox = origin.getX(), oy = origin.getY(), oz = origin.getZ();
        org.bukkit.util.Vector unit = direction.clone().normalize();
        double dx = unit.getX(), dy = unit.getY(), dz = unit.getZ();
        return submit(origin.getWorld(), false, job -> {
            double squared = radius * radius;
            int max = (int) Math.ceil(radius);
            java.util.Set<Long> seen = new java.util.HashSet<>();
            for (int i = 1; i <= steps; i++) {
                double px = ox + dx * stepLength * i, py = oy + dy * stepLength * i, pz = oz + dz * stepLength * i;
                int bx = (int) Math.floor(px), by = (int) Math.floor(py), bz = (int) Math.floor(pz);
                for (int x = bx - max; x <= bx + max; x++)
                    for (int y = by - max; y <= by + max; y++)
                        for (int z = bz - max; z <= bz + max; z++) {
                            double ex = x + 0.5 - px, ey = y + 0.5 - py, ez = z + 0.5 - pz;
                            if (ex * ex + ey * ey + ez * ez > squared) continue;
                            if (seen.add(net.minecraft.core.BlockPos.asLong(x, y, z))) job.add(x, y, z);
                        }
            }
        });
    }

    /** Plans the job on a worker (which blocks, grouped by section), then queues it for the writer. */
    private static CompletableFuture<List<MaterialAmount>> submit(org.bukkit.World world, boolean breakObsidian, java.util.function.Consumer<Job> planner) {
        Job job = new Job(((CraftWorld) world).getHandle(), breakObsidian, bounds);
        CompletableFuture.runAsync(() -> {
            planner.accept(job);
            job.order.addAll(job.sections.keySet());
            INCOMING.add(job);
        }, WORKERS).exceptionally(error -> {
            job.result.completeExceptionally(error);
            return null;
        });
        return job.result;
    }

    // --------------------------------------------------------------- writing

    /** Main thread, every tick: write queued sections until the budget runs out. */
    private static void write() {
        long start = System.nanoTime();
        long budget = budgetNanos;
        for (Job incoming; (incoming = INCOMING.poll()) != null; ) RUNNING.add(incoming);
        if (RUNNING.isEmpty()) return;

        // every job finishing this tick relights in one call at the end, not one call each
        Map<ServerLevel, Set<ChunkPos>> relight = new java.util.HashMap<>();
        while (!RUNNING.isEmpty() && System.nanoTime() - start < budget) {
            Job job = RUNNING.peek();
            if (job.next < job.order.size()) {
                writeSection(job, job.order.getLong(job.next++));
                continue;
            }
            RUNNING.poll();
            relight.computeIfAbsent(job.level, ignored -> new HashSet<>()).addAll(job.relight);
            finish(job);
        }
        relight.forEach((level, chunks) ->
                level.getChunkSource().getLightEngine().starlight$serverRelightChunks(chunks, ignored -> {}, ignored -> {}));

        long took = System.nanoTime() - start;
        MAIN_NANOS.addAndGet(took);
        MAIN_MAX_TICK_NANOS.accumulateAndGet(took, Math::max);
    }

    private static void writeSection(Job job, long sectionKey) {
        int sx = SectionPos.x(sectionKey), sy = SectionPos.y(sectionKey), sz = SectionPos.z(sectionKey);
        LevelChunk chunk = job.level.getChunkIfLoaded(sx, sz);
        if (chunk == null) return; // unloaded since: nothing to break there
        LevelChunkSection section = chunk.getSection(job.level.getSectionIndexFromSectionY(sy));
        if (section.hasOnlyAir()) return;

        ShortArrayList positions = job.sections.get(sectionKey);
        ShortOpenHashSet changed = new ShortOpenHashSet(positions.size());
        for (int i = 0; i < positions.size(); i++) {
            short packed = positions.getShort(i);
            int lx = SectionPos.sectionRelativeX(packed);
            int ly = SectionPos.sectionRelativeY(packed);
            int lz = SectionPos.sectionRelativeZ(packed);
            BlockState state = section.getBlockState(lx, ly, lz);
            Block block = state.getBlock();
            if (block == Blocks.STONE) job.stone++;
            else if (block == Blocks.COAL_ORE) job.coal++;
            else if (block == Blocks.IRON_ORE) job.iron++;
            else if (block == Blocks.DIAMOND_ORE) job.diamond++;
            else if (block == Blocks.EMERALD_ORE) job.emerald++;
            else if (block != Blocks.OBSIDIAN || !job.breakObsidian) continue;
            section.setBlockState(lx, ly, lz, AIR, false);
            changed.add(packed);
        }
        if (changed.isEmpty()) return;

        chunk.markUnsaved();
        boolean empty = section.hasOnlyAir();
        SectionPos sectionPos = SectionPos.of(sx, sy, sz);
        ClientboundSectionBlocksUpdatePacket packet = new ClientboundSectionBlocksUpdatePacket(sectionPos, changed, section);
        for (ServerPlayer player : job.level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false)) {
            player.connection.send(packet);
        }
        ThreadedLevelLightEngine light = job.level.getChunkSource().getLightEngine();
        if (empty) light.updateSectionStatus(sectionPos, true);
        job.relight.add(chunk.getPos());
        BLOCKS.addAndGet(changed.size());
    }

    /** Hands the counts over off the main thread (the writer has queued its relight). */
    private static void finish(Job job) {
        JOBS.incrementAndGet();
        List<MaterialAmount> result = new ArrayList<>(5);
        if (job.stone != 0) result.add(new MaterialAmount(Material.STONE, job.stone));
        if (job.coal != 0) result.add(new MaterialAmount(Material.COAL_ORE, job.coal));
        if (job.iron != 0) result.add(new MaterialAmount(Material.IRON_ORE, job.iron));
        if (job.diamond != 0) result.add(new MaterialAmount(Material.DIAMOND_ORE, job.diamond));
        if (job.emerald != 0) result.add(new MaterialAmount(Material.EMERALD_ORE, job.emerald));
        WORKERS.execute(() -> job.result.complete(result));
    }

    private static final class Job {
        final ServerLevel level;
        final boolean breakObsidian;
        final int[] bounds;
        final int minY, maxY;
        final Long2ObjectLinkedOpenHashMap<ShortArrayList> sections = new Long2ObjectLinkedOpenHashMap<>();
        final LongArrayList order = new LongArrayList();
        final Set<ChunkPos> relight = new HashSet<>();
        final CompletableFuture<List<MaterialAmount>> result = new CompletableFuture<>();
        int next;
        int stone, coal, iron, diamond, emerald;

        Job(ServerLevel level, boolean breakObsidian, int[] bounds) {
            this.level = level;
            this.breakObsidian = breakObsidian;
            this.bounds = bounds;
            this.minY = level.getMinY();
            this.maxY = level.getMaxY();
        }

        /** Worker thread, while planning: one block to try, if it's inside the world and the bounds. */
        void add(int x, int y, int z) {
            if (y < minY || y >= maxY) return;
            if (bounds != null && (x < bounds[0] || y < bounds[1] || z < bounds[2] || x > bounds[3] || y > bounds[4] || z > bounds[5])) return;
            long section = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            // SectionPos.sectionRelativePos's packing: x << 8 | z << 4 | y, all within the section
            short packed = (short) ((x & 15) << 8 | (z & 15) << 4 | (y & 15));
            sections.computeIfAbsent(section, (long ignored) -> new ShortArrayList()).add(packed);
        }
    }
}
