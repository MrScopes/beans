package me.mrscopes.beans.puppet;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * A small A* over blocks for puppets: walk, step up one block, drop up to three. It reads block
 * states straight off loaded chunks (never loads one) and gives up after a node budget, returning
 * the way to wherever it got closest. Paths are short (a puppet only chases what's near), so this
 * runs on the main thread in well under a millisecond.
 */
final class PuppetPath {

    private PuppetPath() {}

    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final int MAX_DROP = 3;

    private static final class Node {
        final int x, y, z;
        double cost, estimate;
        Node parent;
        boolean closed;

        Node(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /** Waypoints (block centers, at the feet) from start to goal, not including start. Empty if there's nowhere to go. */
    static List<Vec3> find(ServerLevel level, BlockPos start, BlockPos goal, int budget) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Map<Long, Node> nodes = new HashMap<>();
        PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost + a.estimate, b.cost + b.estimate));

        Node first = new Node(start.getX(), start.getY(), start.getZ());
        first.estimate = estimate(first.x, first.y, first.z, goal);
        nodes.put(BlockPos.asLong(first.x, first.y, first.z), first);
        open.add(first);
        Node closest = first;

        int expanded = 0;
        while (!open.isEmpty() && expanded < budget) {
            Node node = open.poll();
            if (node.closed) continue;
            node.closed = true;
            expanded++;

            if (node.estimate < closest.estimate) closest = node;
            if (Math.abs(node.x - goal.getX()) <= 1 && Math.abs(node.z - goal.getZ()) <= 1 && Math.abs(node.y - goal.getY()) <= 1) {
                closest = node;
                break;
            }

            for (int[] direction : DIRECTIONS) {
                int dx = direction[0], dz = direction[1];
                boolean diagonal = dx != 0 && dz != 0;
                // no cutting corners: both sides of a diagonal have to be open
                if (diagonal && !(open(level, cursor, node.x + dx, node.y, node.z) && open(level, cursor, node.x, node.y, node.z + dz))) {
                    continue;
                }

                int nx = node.x + dx, nz = node.z + dz, ny;
                double step = diagonal ? 1.414 : 1;
                if (standable(level, cursor, nx, node.y, nz)) {
                    ny = node.y;
                } else if (!diagonal && clear(level, cursor, node.x, node.y + 2, node.z) && standable(level, cursor, nx, node.y + 1, nz)) {
                    ny = node.y + 1;
                    step += 0.6;
                } else if (!diagonal && open(level, cursor, nx, node.y, nz)) {
                    ny = Integer.MIN_VALUE;
                    for (int drop = 1; drop <= MAX_DROP; drop++) {
                        if (standable(level, cursor, nx, node.y - drop, nz)) {
                            ny = node.y - drop;
                            step += 0.3 * drop;
                            break;
                        }
                        if (!clear(level, cursor, nx, node.y - drop, nz)) break;
                    }
                    if (ny == Integer.MIN_VALUE) continue;
                } else {
                    continue;
                }

                long key = BlockPos.asLong(nx, ny, nz);
                Node next = nodes.get(key);
                double cost = node.cost + step;
                if (next == null) {
                    next = new Node(nx, ny, nz);
                    next.estimate = estimate(nx, ny, nz, goal);
                    nodes.put(key, next);
                } else if (next.closed || cost >= next.cost) {
                    continue;
                }
                next.cost = cost;
                next.parent = node;
                open.add(next);
            }
        }

        List<Vec3> path = new ArrayList<>();
        for (Node node = closest; node != null && node != first; node = node.parent) {
            path.add(new Vec3(node.x + 0.5, node.y, node.z + 0.5));
        }
        Collections.reverse(path);
        return path;
    }

    /** Whether a straight walk from {@code from} to {@code to} on the same level has no wall or hole in the way. */
    static boolean straight(ServerLevel level, double fromX, double fromY, double fromZ, double toX, double toZ, double maxDistance) {
        double dx = toX - fromX, dz = toZ - fromZ;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance > maxDistance) return false;
        if (distance < 1) return true;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int y = (int) Math.floor(fromY + 0.01);
        double stepX = dx / distance * 0.5, stepZ = dz / distance * 0.5;
        double x = fromX, z = fromZ;
        for (double walked = 0.5; walked < distance; walked += 0.5) {
            x += stepX;
            z += stepZ;
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            if (!open(level, cursor, bx, y, bz)) return false;
            // a short drop is fine, a pit isn't
            if (!solid(level, cursor, bx, y - 1, bz) && !solid(level, cursor, bx, y - 2, bz)) return false;
        }
        return true;
    }

    /** The block someone in the air would land on: their feet position, lowered up to four blocks onto ground. */
    static BlockPos ground(ServerLevel level, double x, double y, double z) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int bx = (int) Math.floor(x), by = (int) Math.floor(y + 0.01), bz = (int) Math.floor(z);
        for (int down = 0; down < 4 && !solid(level, cursor, bx, by - 1, bz); down++) by--;
        return new BlockPos(bx, by, bz);
    }

    private static double estimate(int x, int y, int z, BlockPos goal) {
        int dx = Math.abs(x - goal.getX()), dz = Math.abs(z - goal.getZ());
        return Math.max(dx, dz) + 0.414 * Math.min(dx, dz) + Math.abs(y - goal.getY());
    }

    private static boolean standable(ServerLevel level, BlockPos.MutableBlockPos cursor, int x, int y, int z) {
        return solid(level, cursor, x, y - 1, z) && open(level, cursor, x, y, z);
    }

    /** Room for a body: feet and head. */
    private static boolean open(ServerLevel level, BlockPos.MutableBlockPos cursor, int x, int y, int z) {
        return clear(level, cursor, x, y, z) && clear(level, cursor, x, y + 1, z);
    }

    private static boolean clear(ServerLevel level, BlockPos.MutableBlockPos cursor, int x, int y, int z) {
        BlockState state = level.getBlockStateIfLoaded(cursor.set(x, y, z));
        return state != null && !hazard(state) && state.getCollisionShape(level, cursor).isEmpty();
    }

    private static boolean solid(ServerLevel level, BlockPos.MutableBlockPos cursor, int x, int y, int z) {
        BlockState state = level.getBlockStateIfLoaded(cursor.set(x, y, z));
        return state != null && !hazard(state) && !state.getCollisionShape(level, cursor).isEmpty();
    }

    private static boolean hazard(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA)
                || state.is(BlockTags.FIRE)
                || state.is(BlockTags.CAMPFIRES)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.WITHER_ROSE);
    }
}
