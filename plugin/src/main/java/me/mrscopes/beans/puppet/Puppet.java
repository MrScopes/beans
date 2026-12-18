package me.mrscopes.beans.puppet;

import me.mrscopes.beans.skript.SkriptBridge;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.damage.CraftDamageSource;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A living entity (usually a mannequin) that walks, follows its owner and fights for them.
 * It moves by velocity, through the entity's own physics, so it collides like a mob and clients
 * interpolate it smoothly; nothing is teleported except catching up to an owner who got too far.
 * <p>
 * Settings are chained from Skript: {@code Puppets.control(body, owner).damage(5).lifespan(600)}.
 * Every setter returns the puppet.
 */
public final class Puppet {

    private final LivingEntity body;
    private final net.minecraft.world.entity.LivingEntity handle;
    private final @Nullable UUID owner;

    private double walkSpeed = 0.2, runSpeed = 0.3, reach = 3, damage = 4;
    private double followDistance = 3, leash = 28, range = 24;
    private int attackDelay = 16, lifespan = -1;
    private @Nullable String filter, onEnd;
    private @Nullable Particle aura;
    private Particle.@Nullable DustOptions auraDust;

    private @Nullable LivingEntity target;
    private int age, attackCooldown, staggerTicks, filterIn, stuckTicks, repathIn;
    private @Nullable List<Vec3> path;
    private @Nullable BlockPos pathGoal;
    private int pathIndex;
    private double lastX, lastZ;
    private boolean ended;

    Puppet(LivingEntity body, @Nullable Player owner) {
        this.body = body;
        this.handle = ((CraftLivingEntity) body).getHandle();
        this.owner = owner == null ? null : owner.getUniqueId();
        this.lastX = body.getX();
        this.lastZ = body.getZ();
    }

    // settings

    /** Blocks a tick: walking after its owner, and running (chasing, or far behind). */
    public Puppet speed(double walk, double run) {
        this.walkSpeed = walk;
        this.runSpeed = run;
        return this;
    }

    /**
     * Damage of a hit with nothing (or no weapon) in its hand. Holding a weapon, it hits for what
     * that weapon does in a player's hand instead: its attack damage plus enchants like sharpness.
     */
    public Puppet damage(double damage) {
        this.damage = damage;
        return this;
    }

    public Puppet reach(double reach) {
        this.reach = reach;
        return this;
    }

    /** Ticks between its hits. */
    public Puppet attackDelay(int ticks) {
        this.attackDelay = Math.max(1, ticks);
        return this;
    }

    /** Ticks it lives for; it ends with reason "expired". 0 or less is forever. */
    public Puppet lifespan(int ticks) {
        this.lifespan = ticks;
        return this;
    }

    /** Sets max health and heals to it. */
    public Puppet health(double health) {
        AttributeInstance max = body.getAttribute(Attribute.MAX_HEALTH);
        if (max != null) max.setBaseValue(health);
        body.setHealth(Math.min(health, max == null ? health : max.getValue()));
        return this;
    }

    /** How close it stays to its owner, how far it can fall behind before it's brought back, and how far it chases. */
    public Puppet distances(double follow, double leash, double range) {
        this.followDistance = follow;
        this.leash = leash;
        this.range = range;
        return this;
    }

    /** A Skript function (puppet body, candidate) :: boolean that has to pass for it to fight someone (like enchantEnemy). */
    public Puppet filter(@Nullable String function) {
        this.filter = function;
        return this;
    }

    /** A Skript function (puppet body, reason text) run once when it ends: "expired", "died", "owner left", "released", "removed". */
    public Puppet onEnd(@Nullable String function) {
        this.onEnd = function;
        return this;
    }

    /** A particle drifting off it every few ticks. */
    public Puppet aura(@Nullable Particle particle) {
        this.aura = particle;
        this.auraDust = null;
        return this;
    }

    /** A colored haze drifting off it every few ticks (dust particles). */
    public Puppet aura(int red, int green, int blue, double size) {
        this.aura = Particle.DUST;
        this.auraDust = new Particle.DustOptions(org.bukkit.Color.fromRGB(red, green, blue), (float) size);
        return this;
    }

    // reading

    public LivingEntity body() {
        return body;
    }

    public @Nullable Player owner() {
        return owner == null ? null : Bukkit.getPlayer(owner);
    }

    public @Nullable LivingEntity target() {
        return target;
    }

    /** Ticks left to live, or -1 if forever. */
    public int remaining() {
        return lifespan <= 0 ? -1 : Math.max(0, lifespan - age);
    }

    public boolean ended() {
        return ended;
    }

    public boolean ownedBy(@Nullable Entity entity) {
        return owner != null && entity != null && owner.equals(entity.getUniqueId());
    }

    // control

    /** Fights this target now, if it passes the filter. */
    public Puppet target(@Nullable LivingEntity target) {
        if (target == null) {
            this.target = null;
        } else {
            offer(target, true);
        }
        return this;
    }

    /** Ends it and removes the body, running onEnd with "released". */
    public void release() {
        end("released", true);
    }

    /** Takes the target if it's allowed, and if it has none yet (or force). */
    void offer(LivingEntity candidate, boolean force) {
        if (ended || (!force && target != null) || candidate == target) return;
        if (!allowed(candidate)) return;
        target = candidate;
        filterIn = 0;
        path = null;
    }

    /** Knocked back: its own steering stays off for a moment so the knockback plays. */
    void stagger(int ticks) {
        staggerTicks = Math.max(staggerTicks, ticks);
    }

    void end(String reason, boolean removeBody) {
        if (ended) return;
        ended = true;
        Puppets.forget(this);
        // the body goes even if the Skript callback errors, or it would stand there forever
        try {
            if (onEnd != null) SkriptBridge.call(onEnd, body, reason);
        } finally {
            if (removeBody && body.isValid()) body.remove();
        }
    }

    private boolean allowed(LivingEntity candidate) {
        if (candidate == body || ownedBy(candidate) || candidate.isDead()) return false;
        Puppet other = Puppets.of(candidate);
        if (other != null && owner != null && owner.equals(other.owner)) return false;
        if (candidate instanceof Player player && unfightable(player)) return false;
        return filter == null || Boolean.TRUE.equals(SkriptBridge.callValue(filter, body, candidate));
    }

    private static boolean unfightable(Player player) {
        return player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR || !player.isOnline();
    }

    // ticking

    void tick() {
        if (ended) return;
        if (!body.isValid() || body.isDead()) {
            end("removed", false);
            return;
        }
        age++;
        if (lifespan > 0 && age >= lifespan) {
            end("expired", true);
            return;
        }
        Player ownerPlayer = null;
        if (owner != null) {
            ownerPlayer = Bukkit.getPlayer(owner);
            if (ownerPlayer == null) {
                end("owner left", true);
                return;
            }
        }
        if (attackCooldown > 0) attackCooldown--;
        if (staggerTicks > 0) staggerTicks--;
        if (aura != null && age % 3 == 0) {
            body.getWorld().spawnParticle(aura, body.getLocation().add(0, 1, 0), 2, 0.25, 0.5, 0.25, 0.01, auraDust);
        }

        checkTarget();
        Location at = body.getLocation();
        if (target != null) {
            fight(at, target);
        } else if (ownerPlayer != null) {
            follow(at, ownerPlayer);
        } else {
            halt();
        }
        trackStuck(at, ownerPlayer);
    }

    private void checkTarget() {
        if (target == null) return;
        if (!target.isValid() || target.isDead() || target.getWorld() != body.getWorld()
                || target.getLocation().distanceSquared(body.getLocation()) > range * range
                || (target instanceof Player player && unfightable(player))) {
            target = null;
            path = null;
            return;
        }
        // the filter can change its mind (they walked into spawn, joined the clan): ask again now and then
        if (++filterIn >= 20) {
            filterIn = 0;
            if (filter != null && !Boolean.TRUE.equals(SkriptBridge.callValue(filter, body, target))) {
                target = null;
                path = null;
            }
        }
    }

    private void fight(Location at, LivingEntity target) {
        look(target.getEyeLocation());
        double distance = reachDistance(target);
        if (distance <= reach && attackCooldown == 0 && body.hasLineOfSight(target)) {
            body.swingMainHand();
            DamageSource source = DamageSource.builder(DamageType.MOB_ATTACK).withCausingEntity(body).withDirectEntity(body).build();
            target.damage(hitDamage(target, source), source);
            attackCooldown = attackDelay;
        }
        if (distance <= reach * 0.7) {
            halt();
            return;
        }
        walk(at, target.getLocation(), runSpeed, false);
    }

    private void follow(Location at, Player owner) {
        Location to = owner.getLocation();
        if (to.getWorld() != at.getWorld() || to.distanceSquared(at) > leash * leash) {
            catchUp(owner);
            return;
        }
        double dx = to.getX() - at.getX(), dz = to.getZ() - at.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance <= followDistance && Math.abs(to.getY() - at.getY()) < 2) {
            halt();
            if (age % 10 == 0) look(owner.getEyeLocation());
            return;
        }
        walk(at, to, distance > 8 ? runSpeed : walkSpeed, true);
    }

    private void walk(Location at, Location goal, double speed, boolean faceWay) {
        if (staggerTicks > 0) return;
        ServerLevel level = ((CraftWorld) at.getWorld()).getHandle();
        Vec3 waypoint = waypoint(level, at, goal);
        double dx = waypoint.x - at.getX(), dz = waypoint.z - at.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        Vec3 motion = handle.getDeltaMovement();
        if (length < 0.05) {
            handle.setDeltaMovement(0, motion.y, 0);
            handle.setJumping(false);
            return;
        }
        handle.setDeltaMovement(dx / length * speed, motion.y, dz / length * speed);
        boolean climb = waypoint.y > at.getY() + 0.5 && length < 1.6;
        handle.setJumping(handle.onGround() && (handle.horizontalCollision || climb));
        if (faceWay) {
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            rotate(yaw, 0);
        }
    }

    /** Straight at the goal when nothing's in the way, otherwise along an A* path that's redone as the goal moves. */
    private Vec3 waypoint(ServerLevel level, Location at, Location goal) {
        Vec3 end = new Vec3(goal.getX(), goal.getY(), goal.getZ());
        if (stuckTicks < 20 && Math.abs(goal.getY() - at.getY()) < 1.2
                && PuppetPath.straight(level, at.getX(), at.getY(), at.getZ(), goal.getX(), goal.getZ(), 24)) {
            path = null;
            return end;
        }
        BlockPos goalPos = PuppetPath.ground(level, goal.getX(), goal.getY(), goal.getZ());
        if (path == null || --repathIn <= 0 || pathGoal == null || pathGoal.distManhattan(goalPos) > 2) {
            BlockPos start = PuppetPath.ground(level, at.getX(), at.getY(), at.getZ());
            path = PuppetPath.find(level, start, goalPos, 800);
            pathGoal = goalPos;
            pathIndex = 0;
            repathIn = 20;
        }
        while (pathIndex < path.size()) {
            Vec3 point = path.get(pathIndex);
            double px = point.x - at.getX(), pz = point.z - at.getZ();
            if (px * px + pz * pz < 0.2 && Math.abs(point.y - at.getY()) < 1.2) {
                pathIndex++;
            } else {
                break;
            }
        }
        return pathIndex < path.size() ? path.get(pathIndex) : end;
    }

    private void halt() {
        if (staggerTicks > 0) return;
        Vec3 motion = handle.getDeltaMovement();
        handle.setDeltaMovement(0, motion.y, 0);
        handle.setJumping(false);
    }

    /** Not getting anywhere while trying to: drop the shortcut and path around, then give up and catch up to the owner. */
    private void trackStuck(Location at, @Nullable Player owner) {
        double moved = Math.abs(at.getX() - lastX) + Math.abs(at.getZ() - lastZ);
        lastX = at.getX();
        lastZ = at.getZ();
        Vec3 motion = handle.getDeltaMovement();
        boolean trying = staggerTicks == 0 && (motion.x * motion.x + motion.z * motion.z) > 0.001;
        if (!trying || moved > 0.03) {
            stuckTicks = 0;
            return;
        }
        stuckTicks++;
        if (stuckTicks == 20) path = null;
        if (stuckTicks >= 80 && owner != null) {
            if (target != null) target = null;
            catchUp(owner);
        }
    }

    private void catchUp(Player owner) {
        Location from = body.getLocation().add(0, 1, 0);
        Location to = owner.getLocation();
        to.setYaw(body.getYaw());
        body.getWorld().spawnParticle(Particle.LARGE_SMOKE, from, 12, 0.25, 0.5, 0.25, 0.01);
        body.teleport(to);
        owner.getWorld().spawnParticle(Particle.LARGE_SMOKE, to.clone().add(0, 1, 0), 12, 0.25, 0.5, 0.25, 0.01);
        path = null;
        stuckTicks = 0;
        lastX = to.getX();
        lastZ = to.getZ();
    }

    /** Like a player's hit with the same item: 1 + the item's attack damage, then its enchants. No weapon: {@link #damage}. */
    private double hitDamage(LivingEntity target, DamageSource source) {
        net.minecraft.world.item.ItemStack weapon = handle.getMainHandItem();
        if (weapon.isEmpty()) return damage;
        ItemAttributeModifiers modifiers = weapon.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        double base = modifiers.compute(Attributes.ATTACK_DAMAGE, 1, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        if (base <= 1) return damage;
        ServerLevel level = ((CraftWorld) body.getWorld()).getHandle();
        return EnchantmentHelper.modifyDamage(level, weapon, ((CraftLivingEntity) target).getHandle(),
                ((CraftDamageSource) source).getHandle(), (float) base);
    }

    /** Distance from its eyes to the closest point of the target's hitbox. */
    private double reachDistance(LivingEntity target) {
        Location eye = body.getEyeLocation();
        BoundingBox box = target.getBoundingBox();
        double x = Math.clamp(eye.getX(), box.getMinX(), box.getMaxX());
        double y = Math.clamp(eye.getY(), box.getMinY(), box.getMaxY());
        double z = Math.clamp(eye.getZ(), box.getMinZ(), box.getMaxZ());
        double dx = x - eye.getX(), dy = y - eye.getY(), dz = z - eye.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void look(Location point) {
        Location eye = body.getEyeLocation();
        double dx = point.getX() - eye.getX(), dy = point.getY() - eye.getY(), dz = point.getZ() - eye.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        rotate(yaw, pitch);
    }

    private void rotate(float yaw, float pitch) {
        handle.setYRot(yaw);
        handle.setYHeadRot(yaw);
        handle.setXRot(pitch);
    }
}
