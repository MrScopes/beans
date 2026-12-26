package me.mrscopes.beans.world;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.plugin.Plugin;

/**
 * What can't be done where: nothing in spawn, only the mine below ground, nothing out past the walls or up on the
 * roof. Creative players can do anything. Survival players outside the walls or under the map die.
 */
public final class Protection implements Listener {
    /** the middle of a block has to be within this far of the center to be placed on or clicked */
    private static final double EDGE = 101;
    private static final double ROOF = 35;
    /** a player this far out is through the wall */
    private static final double WALL_HIGH = 110.69, WALL_LOW = -109.69;
    private static final double VOID = -3;
    /** fireworks shot from spawn throw them forward this hard */
    private static final double LAUNCH = 10;

    private static Plugin plugin;

    private Protection() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Protection(), owner);
        Bukkit.getScheduler().runTaskTimer(owner, Protection::border, 2, 2);
    }

    private static boolean creative(Entity entity) {
        return entity instanceof Player player && player.getGameMode() == GameMode.CREATIVE;
    }

    private static boolean spawn(Location at) {
        return Bounds.in(at, Bounds.SPAWN);
    }

    /** blocks count from their middle */
    private static Location middle(Block block) {
        return block.getLocation().add(0.5, 0.5, 0.5);
    }

    private static boolean past(Location at) {
        return Math.abs(at.getX()) > EDGE || Math.abs(at.getZ()) > EDGE;
    }

    /** below ground and not in the mine */
    private static boolean underground(Location at) {
        return at.getY() < 0 && !Bounds.in(at, Bounds.MINE);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (creative(event.getPlayer())) return;
        Location at = middle(event.getBlock());
        if (event.getBlock().getType() == Material.BLACK_CONCRETE || underground(at) || spawn(at) || spawn(event.getPlayer().getLocation())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (creative(event.getPlayer())) return;
        Location at = middle(event.getBlock());
        if (at.getY() > ROOF || past(at) || underground(at) || spawn(at) || spawn(event.getPlayer().getLocation())) event.setCancelled(true);
    }

    /** after the scripts' clicks: menus, vouchers and the like still work in spawn */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(PlayerInteractEvent event) {
        if (event.getClickedBlock() == null || creative(event.getPlayer())) return;
        boolean right = event.getAction() == Action.RIGHT_CLICK_BLOCK;
        if (!right && event.getAction() != Action.LEFT_CLICK_BLOCK) return;
        Location at = middle(event.getClickedBlock());
        if (right && past(at) || spawn(at) || spawn(event.getPlayer().getLocation())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShoot(ProjectileLaunchEvent event) {
        Projectile projectile = event.getEntity();
        if (!(projectile.getShooter() instanceof LivingEntity shooter) || creative(shooter) || !spawn(shooter.getLocation())) return;
        if (!(projectile instanceof Firework)) {
            event.setCancelled(true);
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (shooter.isValid()) shooter.setVelocity(shooter.getVelocity().add(shooter.getLocation().getDirection().multiply(LAUNCH)));
        }, 2);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        Entity attacker = null;
        if (event instanceof EntityDamageByEntityEvent by) {
            if (!(by.getDamager() instanceof Projectile projectile)) attacker = by.getDamager();
            else if (projectile.getShooter() instanceof Entity shooter) attacker = shooter;
        }
        if (creative(attacker)) return;
        if (spawn(event.getEntity().getLocation()) || attacker != null && spawn(attacker.getLocation())) event.setCancelled(true);
    }

    private static void border() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getGameMode() != GameMode.SURVIVAL || player.isDead()) continue;
            double x = player.getX(), z = player.getZ();
            boolean out = x >= WALL_HIGH || x <= WALL_LOW || z >= WALL_HIGH || z <= WALL_LOW
                    || player.getY() < VOID && !Bounds.in(player.getLocation(), Bounds.MINE);
            if (out) player.damage(Double.POSITIVE_INFINITY, DamageSource.builder(DamageType.GENERIC_KILL).build());
        }
    }
}
