package me.mrscopes.beans.mine;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.Plugin;

/**
 * The end crystal hidden in the mine, in place of one of its blocks: a new one every reset. Breaking it runs
 * mine.sk's miningCrystalFound. It never explodes, and nothing but a player breaks it.
 */
public final class MineCrystal implements Listener {
    private static EnderCrystal crystal;
    private static Plugin plugin;

    private MineCrystal() {}

    /** the mine was reset: a new crystal in place of this block */
    static void place(Plugin owner, Location block) {
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(owner, () -> place(owner, block));
            return;
        }
        if (plugin == null) {
            plugin = owner;
            Bukkit.getPluginManager().registerEvents(new MineCrystal(), owner);
        }
        remove();
        Location at = block.clone().add(0.5, 0, 0.5);
        // it isn't saved with its chunk, so the chunk has to stay loaded
        at.getChunk().addPluginChunkTicket(plugin);
        at.getBlock().setType(Material.AIR, false);
        crystal = at.getWorld().spawn(at, EnderCrystal.class, made -> {
            made.setShowingBottom(false);
            made.setPersistent(false);
        });
    }

    public static void remove() {
        if (crystal == null) return;
        crystal.remove();
        crystal.getLocation().getChunk().removePluginChunkTicket(plugin);
        crystal = null;
    }

    /** first of all: a cancelled hit is one no enchant or script looks at, and it doesn't explode */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        if (crystal == null || !event.getEntity().getUniqueId().equals(crystal.getUniqueId())) return;
        event.setCancelled(true);
        if (!(event instanceof EntityDamageByEntityEvent by)) return;
        Object breaker = by.getDamager() instanceof Projectile projectile ? projectile.getShooter() : by.getDamager();
        if (!(breaker instanceof Player player)) return;
        Location at = crystal.getLocation().add(0, 1, 0);
        remove();
        at.getWorld().playSound(at, "minecraft:block.amethyst_cluster.break", SoundCategory.BLOCKS, 1.5f, 0.8f);
        at.getWorld().spawnParticle(Particle.END_ROD, at, 30, 0.4, 0.4, 0.4, 0.08);
        SkriptBridge.call("miningCrystalFound", player);
    }
}
