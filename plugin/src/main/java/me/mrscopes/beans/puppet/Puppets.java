package me.mrscopes.beans.puppet;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import me.mrscopes.beans.enchantments.Enchants;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Puppets: entities the server walks and fights with itself, without a plugin like Citizens.
 * One task ticks them all. They don't save (a restart or chunk unload removes them), never take
 * fall or suffocation damage, can't hurt or be hurt by their owner, and pick their fights from
 * their owner's: whoever the owner hits, whoever hits the owner, whoever hits them.
 * <p>
 * From Skript (using reflection, import me.mrscopes.beans.puppet.Puppets):
 * {@code set {_body} to Puppets.mannequin(location, player)} then
 * {@code set {_puppet} to Puppets.control({_body}, owner)} and chain settings on it (see {@link Puppet}).
 */
public final class Puppets implements Listener {

    private Puppets() {}

    private static final Map<UUID, Puppet> PUPPETS = new HashMap<>();
    private static @Nullable BukkitTask task;

    public static void enable(Plugin plugin) {
        Bukkit.getPluginManager().registerEvents(new Puppets(), plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, Puppets::tick, 1, 1);
    }

    public static void disable() {
        if (task != null) task.cancel();
        for (Puppet puppet : new ArrayList<>(PUPPETS.values())) {
            if (puppet.body().isValid()) puppet.body().remove();
        }
        PUPPETS.clear();
    }

    private static void tick() {
        if (PUPPETS.isEmpty()) return;
        for (Puppet puppet : new ArrayList<>(PUPPETS.values())) puppet.tick();
    }

    // api

    /** Scoreboard tag on every puppet body, so things like health bars can leave them alone. */
    public static final String TAG = "beans.puppet";

    /** A mannequin that doesn't save, wearing the skin of {@code skin} (if given), with no "NPC" line under it. */
    public static Mannequin mannequin(Location at, @Nullable Player skin) {
        return at.getWorld().spawn(at, Mannequin.class, mannequin -> {
            // tagged before it's added to the world, so spawn listeners already see it
            mannequin.addScoreboardTag(TAG);
            mannequin.setPersistent(false);
            mannequin.setDescription(null);
            if (skin != null) mannequin.setProfile(ResolvableProfile.resolvableProfile(skin.getPlayerProfile()));
        });
    }

    /** Makes {@code body} a puppet (or returns the one it already is). Owner can be null: it then only fights what hits it. */
    public static Puppet control(LivingEntity body, @Nullable Player owner) {
        Puppet existing = PUPPETS.get(body.getUniqueId());
        if (existing != null) return existing;
        if (body instanceof Mannequin mannequin) mannequin.setImmovable(false);
        body.addScoreboardTag(TAG);
        Puppet puppet = new Puppet(body, owner);
        PUPPETS.put(body.getUniqueId(), puppet);
        return puppet;
    }

    public static @Nullable Puppet of(@Nullable Entity entity) {
        return entity == null ? null : PUPPETS.get(entity.getUniqueId());
    }

    public static boolean isPuppet(@Nullable Entity entity) {
        return of(entity) != null;
    }

    public static List<Puppet> owned(Player owner) {
        List<Puppet> owned = new ArrayList<>();
        for (Puppet puppet : PUPPETS.values()) {
            if (puppet.ownedBy(owner)) owned.add(puppet);
        }
        return owned;
    }

    /**
     * A dyed leather copy of an armor piece, for a summon to wear: the leather piece for the same slot
     * in {@code rgb}, with the source's custom data (its custom enchants) and nothing else, so no
     * vanilla enchants. With {@code protect} it gives the protection the source's material would;
     * without, none at all (cosmetic). Anything that isn't armor comes back as a plain copy.
     */
    public static ItemStack dyedArmor(ItemStack source, int rgb, boolean protect) {
        EquipmentSlot slot = source.getType().getEquipmentSlot();
        Material leather = switch (slot) {
            case HEAD -> Material.LEATHER_HELMET;
            case CHEST -> Material.LEATHER_CHESTPLATE;
            case LEGS -> Material.LEATHER_LEGGINGS;
            case FEET -> Material.LEATHER_BOOTS;
            default -> null;
        };
        if (leather == null || source.getType() == Material.ELYTRA) return source.clone();
        ItemStack piece = ItemStack.of(leather);
        piece.editMeta(LeatherArmorMeta.class, meta -> {
            meta.setColor(Color.fromRGB(rgb));
            if (source.hasItemMeta()) {
                source.getItemMeta().getPersistentDataContainer().copyTo(meta.getPersistentDataContainer(), true);
            }
            // an empty set replaces leather's own armor; with protect, the source material's instead
            meta.setAttributeModifiers(protect ? source.getType().getDefaultAttributeModifiers(slot) : com.google.common.collect.ImmutableMultimap.of());
        });
        return piece;
    }

    static void forget(Puppet puppet) {
        PUPPETS.remove(puppet.body().getUniqueId());
    }

    // events

    /** Who's really behind a hit: the shooter of a projectile, the lighter of tnt. */
    private static @Nullable Entity source(Entity damager) {
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) return shooter;
        if (damager instanceof TNTPrimed tnt) return tnt.getSource();
        return damager;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFriendlyFire(EntityDamageByEntityEvent event) {
        if (PUPPETS.isEmpty()) return;
        Entity attacker = source(event.getDamager());
        Puppet hurt = of(event.getEntity()), hitting = of(attacker);
        if (hurt != null && hurt.ownedBy(attacker)) event.setCancelled(true);
        else if (hitting != null && hitting.ownedBy(event.getEntity())) event.setCancelled(true);
        // the owner's clanmates and their summons too
        else if ((hurt != null || hitting != null) && Enchants.ally(attacker, event.getEntity())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEnvironment(EntityDamageEvent event) {
        if (PUPPETS.isEmpty() || !isPuppet(event.getEntity())) return;
        switch (event.getCause()) {
            case FALL, SUFFOCATION, DROWNING, CRAMMING, FLY_INTO_WALL -> event.setCancelled(true);
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFight(EntityDamageByEntityEvent event) {
        if (PUPPETS.isEmpty() || !(event.getEntity() instanceof LivingEntity victim)) return;
        if (!(source(event.getDamager()) instanceof LivingEntity attacker)) return;

        Puppet hurt = of(victim);
        if (hurt != null) {
            hurt.stagger(8);
            hurt.offer(attacker, false);
        }
        for (Puppet puppet : new ArrayList<>(PUPPETS.values())) {
            if (puppet.ownedBy(attacker)) {
                // the owner picked a fight: that's who it goes for
                if (puppet.body() != victim) puppet.offer(victim, true);
            } else if (puppet.ownedBy(victim)) {
                puppet.offer(attacker, false);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        Puppet puppet = of(event.getEntity());
        if (puppet == null) return;
        event.getDrops().clear();
        event.setDroppedExp(0);
        puppet.end("died", false);
    }

    @EventHandler
    public void onRemoved(EntityRemoveFromWorldEvent event) {
        Puppet puppet = of(event.getEntity());
        if (puppet != null) puppet.end("removed", false);
    }
}
