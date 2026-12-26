package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What enchants throw, and what stops it. A shot isn't an entity (it can carry one): it's a point that moves once a
 * tick, checked along its whole path so a fast one can't skip a wall, a player or a guard. Its enchant's script gets
 * told what happens (onShotMove, onShotHit, onShotReturn, onShotEnd) and does the damage and the looks.
 * <ul>
 * <li>a shot flies on its own</li>
 * <li>a follower is somewhere its script (or a mob's own mind) put an entity: only guards matter to it</li>
 * <li>a beam is a line its script draws again whenever it likes: guards again</li>
 * </ul>
 * A guard is a ball enemy shots, beams and arrows can't get into: they end there, or (returns) become its owner's and
 * leave the way the owner looks. The scripts' side is explained in enchantments/projectiles.sk. Main thread only.
 */
public final class Shots implements Listener {
    /** a beam its script forgot about is gone after this many ticks */
    private static final int BEAM_IDLE = 200;
    /** nothing flies longer than this many ticks */
    private static final int MAX_AGE = 1200;

    private static Plugin plugin;
    private static long next = 1;
    private static final Map<Long, Shot> SHOTS = new LinkedHashMap<>();
    private static final Map<Long, Guard> GUARDS = new LinkedHashMap<>();
    /** arrows a guard sent back, until they're gone */
    private static final Set<UUID> RETURNED = new HashSet<>();

    private Shots() {}

    static final class Shot {
        final long id = next++;
        final String enchantment;
        final long level;
        Entity owner;
        World world;
        Vector at;
        /** blocks a tick */
        Vector velocity = new Vector();
        double gravity, range, travelled, size, step, sinceStep, power = 1;
        boolean walls = true, pierce, beam, over;
        /** moves with it, turned the way it flies */
        Entity display;
        /** it goes after this one, and nobody else */
        Entity target;
        /** it is wherever this is */
        Entity follow;
        int age, idle;
        final Set<UUID> struck = new HashSet<>();

        Shot(String enchantment, Entity owner, long level, Location at) {
            this.enchantment = enchantment;
            this.owner = owner;
            this.level = level;
            world = at.getWorld();
            this.at = at.toVector();
        }

        Location location() {
            Location location = this.at.toLocation(world);
            if (velocity.lengthSquared() > 1e-9) location.setDirection(velocity);
            return location;
        }
    }

    private static final class Guard {
        final long id = next++;
        final String enchantment;
        final Entity owner;
        final long level;
        final double radius, power;
        final boolean returns;
        final World world;
        final long until;
        Vector center;
        /** shots and arrows let off from inside: free to leave */
        final Set<Object> inside = new HashSet<>();

        Guard(String enchantment, Entity owner, long level, Location center, double radius, long millis, boolean returns, double power) {
            this.enchantment = enchantment;
            this.owner = owner;
            this.level = level;
            this.radius = radius;
            this.returns = returns;
            this.power = power;
            world = center.getWorld();
            this.center = center.toVector();
            until = System.currentTimeMillis() + millis;
        }

        /** one that returns moves with its owner, one that blocks stays where it was put */
        void follow() {
            if (returns) center = middle(owner);
        }

        boolean over() {
            return System.currentTimeMillis() >= until || !owner.isValid() || owner.isDead() || returns && owner.getWorld() != world;
        }

        boolean contains(Vector point) {
            return point.distanceSquared(center) <= radius * radius;
        }

        /** how far along the way from a to b it goes in (0 to 1), or -1. already inside is 0 */
        double enters(Vector a, Vector b) {
            if (contains(a)) return 0;
            Vector way = b.clone().subtract(a), from = a.clone().subtract(center);
            double length = way.lengthSquared();
            if (length < 1e-12) return -1;
            double half = from.dot(way), under = half * half - length * (from.lengthSquared() - radius * radius);
            if (under < 0) return -1;
            double t = (-half - Math.sqrt(under)) / length;
            return t >= 0 && t <= 1 ? t : -1;
        }
    }

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Shots(), owner);
        Bukkit.getScheduler().runTaskTimer(owner, Shots::tick, 1, 1);
    }

    public static void disable() {
        for (Shot shot : SHOTS.values()) if (shot.display != null) shot.display.remove();
        SHOTS.clear();
        GUARDS.clear();
    }

    // ---------- small things ----------

    private static Vector middle(Entity entity) {
        return entity.getBoundingBox().getCenter();
    }

    /** whether a guard of one works against the other: not their own, not an ally's */
    private static boolean hostile(Entity a, Entity b) {
        return a != null && b != null && !Enchants.same(a, b) && !Enchants.ally(a, b);
    }

    private static void run(Shot shot, Object hook, Object... more) {
        if (hook == null) return;
        Object[] arguments = new Object[3 + more.length];
        arguments[0] = shot.id;
        arguments[1] = shot.owner;
        arguments[2] = shot.level;
        System.arraycopy(more, 0, arguments, 3, more.length);
        SkriptBridge.run(hook, arguments);
    }

    private static Enchants.Definition definition(Shot shot) {
        return Enchants.definition(shot.enchantment);
    }

    // ---------- for the scripts ----------

    static Shot get(Object id) {
        return id instanceof Number number ? SHOTS.get(number.longValue()) : null;
    }

    private static long add(Shot shot) {
        SHOTS.put(shot.id, shot);
        for (Guard guard : GUARDS.values()) {
            // a guard that returns gets everything near it, even let off right in their face
            if (!guard.returns && guard.world == shot.world && guard.contains(shot.at)) guard.inside.add(shot.id);
        }
        return shot.id;
    }

    static long shoot(Shot shot, Vector direction, double speed) {
        if (direction.lengthSquared() < 1e-9) direction = new Vector(0, 0, 1);
        shot.velocity = direction.clone().normalize().multiply(speed);
        if (shot.display != null) shot.display.teleport(shot.location());
        return add(shot);
    }

    static long follow(String enchantment, Entity owner, long level, Entity entity) {
        Shot shot = new Shot(enchantment, owner, level, entity.getLocation());
        shot.follow = entity;
        return add(shot);
    }

    static long beam(String enchantment, Entity owner, long level) {
        Shot shot = new Shot(enchantment, owner, level, owner.getLocation());
        shot.beam = true;
        SHOTS.put(shot.id, shot);
        return shot.id;
    }

    /**
     * The beam goes from one point to another now. False: a guard stopped it (or it was over). Sent back by one it goes
     * on with another owner, so a script asks for its owner again after this.
     */
    static boolean beamTo(Shot shot, Location from, Location to) {
        if (shot == null || shot.over || from.getWorld() != to.getWorld()) return false;
        shot.idle = 0;
        shot.world = from.getWorld();
        shot.at = to.toVector();
        Vector a = from.toVector(), way = to.toVector().subtract(a);
        shot.velocity = way.clone();
        Guard first = null;
        double best = 2;
        for (Guard guard : GUARDS.values()) {
            if (guard.world != shot.world || guard.over() || !hostile(shot.owner, guard.owner)) continue;
            guard.follow();
            if (!guard.returns && guard.contains(a)) continue;
            double t = guard.enters(a, shot.at);
            if (t >= 0 && t < best) {
                best = t;
                first = guard;
            }
        }
        if (first == null) return true;
        shot.at = a.add(way.multiply(best));
        caught(shot, first);
        return !shot.over;
    }

    static void end(Shot shot, String reason) {
        if (shot == null || shot.over) return;
        shot.over = true;
        run(shot, definition(shot).onShotEnd, shot.location(), reason);
        SHOTS.remove(shot.id);
        for (Guard guard : GUARDS.values()) guard.inside.remove(shot.id);
        String data = "-shot::" + shot.id + "::*";
        if (!SkriptBridge.list(data).isEmpty()) SkriptBridge.delete(data);
        if (shot.display != null) shot.display.remove();
    }

    static long guard(String enchantment, Entity owner, long level, Location center, double radius, long millis, boolean returns, double power) {
        Guard guard = new Guard(enchantment, owner, level, center, radius, millis, returns, power);
        guard.follow();
        GUARDS.put(guard.id, guard);
        return guard.id;
    }

    static boolean guarding(Object id) {
        Guard guard = id instanceof Number number ? GUARDS.get(number.longValue()) : null;
        return guard != null && !guard.over();
    }

    static void endGuard(Object id) {
        if (id instanceof Number number) GUARDS.remove(number.longValue());
    }

    /** whether a guard is between what happened at from (a blast, say) and them */
    static boolean shielded(Location from, Entity victim, Entity attacker) {
        if (GUARDS.isEmpty() || from.getWorld() != victim.getWorld()) return false;
        Vector a = from.toVector(), b = middle(victim);
        for (Guard guard : GUARDS.values()) {
            if (guard.world != from.getWorld() || guard.over() || !hostile(attacker, guard.owner)) continue;
            guard.follow();
            if (!guard.contains(a) && guard.enters(a, b) >= 0) return true;
        }
        return false;
    }

    // ---------- every tick ----------

    private static void tick() {
        if (!GUARDS.isEmpty()) {
            GUARDS.values().removeIf(Guard::over);
            for (Guard guard : new ArrayList<>(GUARDS.values())) {
                guard.follow();
                arrows(guard);
            }
        }
        if (SHOTS.isEmpty()) return;
        // a copy: scripts start and end shots while this runs
        for (Shot shot : new ArrayList<>(SHOTS.values())) {
            if (shot.over) continue;
            if (shot.beam) {
                if (++shot.idle > BEAM_IDLE) end(shot, "removed");
            } else if (++shot.age > MAX_AGE) end(shot, "range");
            else if (shot.follow != null) followed(shot);
            else fly(shot);
        }
    }

    private static void followed(Shot shot) {
        Entity entity = shot.follow;
        if (!entity.isValid() || entity.getWorld() != shot.world) {
            end(shot, "removed");
            return;
        }
        // stolen in the air (usurper)
        Entity owner = Enchants.owner(entity);
        if (owner != null) shot.owner = owner;
        Vector before = shot.at;
        shot.at = middle(entity);
        shot.velocity = shot.at.clone().subtract(before);
        Guard guard = nearest(shot, before, shot.at, null);
        if (guard != null) caught(shot, guard);
    }

    /** the first guard in its way. at (if any) gets how far along */
    private static Guard nearest(Shot shot, Vector from, Vector to, double[] at) {
        Guard first = null;
        double best = 2;
        for (Guard guard : GUARDS.values()) {
            if (guard.world != shot.world || guard.inside.contains(shot.id)) continue;
            double t = guard.enters(from, to);
            if (t < 0 || t >= best || !hostile(shot.owner, guard.owner)) continue;
            best = t;
            first = guard;
        }
        if (at != null) at[0] = best;
        return first;
    }

    private record Hit(Entity entity, double at) {}

    private static void fly(Shot shot) {
        if (shot.target != null) {
            if (shot.target.isValid() && !shot.target.isDead() && shot.target.getWorld() == shot.world) {
                Vector to = middle(shot.target).subtract(shot.at);
                double far = to.length();
                if (far > 1e-6) shot.velocity = to.multiply(shot.velocity.length() / far);
            } else shot.target = null;
        }
        Vector from = shot.at.clone(), way = shot.velocity.clone();
        double length = way.length();
        boolean last = false;
        if (shot.travelled + length >= shot.range) {
            last = true;
            double left = Math.max(0, shot.range - shot.travelled);
            if (length > 1e-9) way.multiply(left / length);
            length = left;
        }

        // what's first on the way: a wall, a guard or someone
        double wall = 2;
        if (shot.walls && length > 1e-6) {
            // chunks that aren't there would be loaded for it
            Vector to = from.clone().add(way);
            if (!shot.world.isChunkLoaded(to.getBlockX() >> 4, to.getBlockZ() >> 4)) {
                end(shot, "range");
                return;
            }
            RayTraceResult block = shot.world.rayTraceBlocks(from.toLocation(shot.world), way, length, FluidCollisionMode.NEVER, true);
            if (block != null) wall = from.distance(block.getHitPosition()) / length;
        }
        double[] at = {2};
        Guard guard = GUARDS.isEmpty() ? null : nearest(shot, from, from.clone().add(way), at);
        if (at[0] > wall) guard = null;
        double stop = Math.min(1, Math.min(wall, guard == null ? 2 : at[0]));

        // caught right where it is: it doesn't get to hit anyone first
        for (Hit hit : guard != null && stop <= 0 ? List.<Hit>of() : hits(shot, from, way, length, stop)) {
            move(shot, from, way, length, hit.at);
            if (shot.over) return;
            shot.struck.add(hit.entity.getUniqueId());
            Entity owner = shot.owner;
            run(shot, definition(shot).onShotHit, shot.location(), hit.entity);
            if (shot.over || shot.owner != owner) return;
            if (!shot.pierce) {
                end(shot, "hit");
                return;
            }
        }
        move(shot, from, way, length, stop);
        if (shot.over) return;
        if (guard != null) {
            caught(shot, guard);
            return;
        }
        if (wall <= 1) {
            // a hair before the wall, so what happens there isn't inside it
            if (length > 1e-6) shot.at.subtract(way.clone().multiply(Math.min(wall, 0.05 / length)));
            end(shot, "landed");
            return;
        }
        shot.travelled += length;
        if (last || Bounds.in(shot.at.toLocation(shot.world), Bounds.SPAWN)) {
            end(shot, last ? "range" : "spawn");
            return;
        }
        shot.velocity.setY(shot.velocity.getY() - shot.gravity);
        if (shot.display != null) shot.display.teleport(shot.location());
    }

    /** to that point of this tick's way, with onShotMove every step blocks (or once a tick) */
    private static void move(Shot shot, Vector from, Vector way, double length, double to) {
        double done = length < 1e-9 ? to : from.distance(shot.at) / length;
        Object hook = definition(shot).onShotMove;
        if (hook != null && shot.step > 0 && length > 1e-9) {
            double step = shot.step / length;
            for (double t = done + (shot.step - shot.sinceStep) / length; t <= to; t += step) {
                shot.at = from.clone().add(way.clone().multiply(t));
                shot.sinceStep = 0;
                done = t;
                run(shot, hook, shot.location());
                if (shot.over) return;
            }
            shot.sinceStep += Math.max(0, to - done) * length;
        }
        shot.at = from.clone().add(way.clone().multiply(to));
        if (hook != null && shot.step <= 0) run(shot, hook, shot.location());
    }

    private static List<Hit> hits(Shot shot, Vector from, Vector way, double length, double stop) {
        if (definition(shot).onShotHit == null) return List.of();
        Vector to = from.clone().add(way.clone().multiply(stop));
        List<Hit> hits = new ArrayList<>(2);
        for (Entity entity : shot.world.getNearbyEntities(BoundingBox.of(from, to).expand(shot.size), entity -> entity instanceof LivingEntity)) {
            if (shot.target != null && entity != shot.target || shot.struck.contains(entity.getUniqueId())) continue;
            if (entity instanceof Player player && player.getGameMode() == GameMode.SPECTATOR) continue;
            BoundingBox body = entity.getBoundingBox().expand(shot.size);
            double at;
            if (body.contains(from)) at = 0;
            else {
                RayTraceResult hit = length < 1e-6 ? null : body.rayTrace(from, way, length * stop + 1e-6);
                if (hit == null) continue;
                at = Math.min(stop, from.distance(hit.getHitPosition()) / length);
            }
            if (!Enchants.enemy(shot.owner, entity)) continue;
            // a wide one reaches past a guard's edge before it gets there itself
            if (shielded(from.clone().add(way.clone().multiply(at)).toLocation(shot.world), entity, shot.owner)) continue;
            hits.add(new Hit(entity, at));
        }
        if (hits.size() > 1) hits.sort(Comparator.comparingDouble(Hit::at));
        return hits;
    }

    // ---------- caught ----------

    private static void told(Guard guard, Location at, String what, Entity thrower) {
        Object hook = Enchants.definition(guard.enchantment).onGuard;
        if (hook != null) SkriptBridge.run(hook, guard.id, guard.owner, guard.level, at, what, thrower);
    }

    private static Location eye(Entity entity) {
        return entity instanceof LivingEntity living ? living.getEyeLocation() : entity.getLocation();
    }

    private static void caught(Shot shot, Guard guard) {
        Entity thrower = shot.owner;
        told(guard, shot.location(), shot.enchantment, thrower);
        if (shot.over) return;
        if (!guard.returns) {
            Entity follow = shot.follow;
            end(shot, "blocked");
            if (follow != null) follow.remove();
            return;
        }
        // theirs now, from their eyes the way they look, with its whole range again
        Location eye = eye(guard.owner);
        Vector direction = eye.getDirection();
        shot.owner = guard.owner;
        shot.power *= guard.power;
        shot.target = null;
        shot.struck.clear();
        shot.travelled = 0;
        shot.sinceStep = 0;
        double speed = shot.velocity.length();
        shot.velocity = direction.clone().multiply(shot.follow != null ? Math.max(speed, 0.6) : speed);
        if (shot.follow != null) {
            SkriptBridge.set("-" + SkriptBridge.key(shot.follow) + "::owner", guard.owner);
            shot.follow.setRotation(eye.getYaw(), eye.getPitch());
            shot.follow.setVelocity(shot.velocity);
        } else if (!shot.beam) {
            shot.at = eye.toVector().add(direction.multiply(0.5));
            if (shot.display != null) shot.display.teleport(shot.location());
        }
        run(shot, definition(shot).onShotReturn, shot.location(), thrower);
    }

    // ---------- arrows ----------

    private static Entity shooter(AbstractArrow arrow) {
        if (arrow.getShooter() instanceof Entity shooter) return shooter;
        // arrow rain's come out of nowhere
        return SkriptBridge.get("-" + SkriptBridge.key(arrow) + "::shooter") instanceof Entity shooter ? shooter : null;
    }

    private static void arrows(Guard guard) {
        double reach = guard.radius + 5;
        for (Entity entity : guard.world.getNearbyEntities(BoundingBox.of(guard.center, reach, reach, reach), entity -> entity instanceof AbstractArrow && !(entity instanceof Trident))) {
            AbstractArrow arrow = (AbstractArrow) entity;
            if (!arrow.isValid() || arrow.isInBlock() || guard.inside.contains(arrow.getUniqueId())) continue;
            // where it's about to be: arrows move after this
            Vector from = arrow.getLocation().toVector(), to = from.clone().add(arrow.getVelocity());
            double t = guard.enters(from, to);
            if (t < 0) continue;
            Entity shooter = shooter(arrow);
            if (!hostile(shooter, guard.owner)) continue;
            Location at = from.add(to.subtract(from).multiply(t)).toLocation(guard.world);
            told(guard, at, "arrow", shooter);
            if (!guard.returns) {
                arrow.remove();
                continue;
            }
            Location eye = eye(guard.owner);
            Vector direction = eye.getDirection();
            double speed = Math.max(1.5, arrow.getVelocity().length());
            String fromNowhere = "-" + SkriptBridge.key(arrow) + "::shooter";
            if (SkriptBridge.get(fromNowhere) != null) SkriptBridge.set(fromNowhere, guard.owner);
            else if (guard.owner instanceof ProjectileSource source) arrow.setShooter(source);
            arrow.setDamage(arrow.getDamage() * guard.power);
            arrow.teleport(eye.clone().add(direction.clone().multiply(0.8)));
            arrow.setVelocity(direction.multiply(speed));
            RETURNED.add(arrow.getUniqueId());
        }
    }

    /** sent back by a guard: whose enchants it has isn't whose arrow it is */
    static boolean returned(Entity arrow) {
        return RETURNED.contains(arrow.getUniqueId());
    }

    static void forget(Entity arrow) {
        if (!RETURNED.isEmpty()) RETURNED.remove(arrow.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (GUARDS.isEmpty() || !(event.getEntity() instanceof AbstractArrow arrow)) return;
        Vector at = arrow.getLocation().toVector();
        for (Guard guard : GUARDS.values()) if (!guard.returns && guard.world == arrow.getWorld() && guard.contains(at)) guard.inside.add(arrow.getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        for (Shot shot : new ArrayList<>(SHOTS.values())) if (shot.owner == event.getPlayer()) end(shot, "removed");
        GUARDS.values().removeIf(guard -> guard.owner == event.getPlayer());
    }
}
