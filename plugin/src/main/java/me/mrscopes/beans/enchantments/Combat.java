package me.mrscopes.beans.enchantments;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.bukkitutil.HealthUtils;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Runs sword, bow and armor enchants when something is shot, hit or killed. An enchant's script has the
 * functions (onAttack, onAbsorbed, onAttacked, onShoot, onHit, onDeath, onKill), this decides which run and in what order.
 * Damage here is in hearts, like in the scripts.
 */
public final class Combat implements Listener {
    private static Plugin plugin;
    private static final Late LATE = new Late();
    private static boolean waiting;

    private Combat() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Combat(), owner);
        Bukkit.getPluginManager().registerEvents(LATE, owner);
        DamageReport.enable(owner);
    }

    /**
     * Puts the damage handler behind the scripts' own at the same priority (life reaver counts the hit before
     * enchants add to it). Asked for whenever an enchant loads, done once a tick later.
     */
    public static void runLast() {
        if (plugin == null || waiting) return;
        waiting = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            waiting = false;
            HandlerList.unregisterAll(LATE);
            Bukkit.getPluginManager().registerEvents(LATE, plugin);
            // its shape may be another one now
            for (Player player : Bukkit.getOnlinePlayers()) Refit.all(player);
        });
    }

    // ---------- helpers ----------

    /** like Skript's "attacker": who shot it if it was shot */
    private static Entity attacker(Event event) {
        if (event instanceof EntityDamageByEntityEvent by) {
            if (by.getDamager() instanceof Projectile projectile) return projectile.getShooter() instanceof Entity shooter ? shooter : null;
            return by.getDamager();
        }
        return null;
    }

    private static boolean spawn(Entity entity) {
        return Bounds.in(entity.getLocation(), Bounds.SPAWN);
    }

    private static String data(Entity entity, String key) {
        return "-" + SkriptBridge.key(entity) + "::" + key;
    }

    private static String charge(Entity attacker) {
        return "-pre attack cooldown::" + SkriptBridge.key(attacker);
    }

    private static void add(EntityDamageEvent event, Object change, Enchants.Owned owned, String side) {
        if (!(change instanceof Number number)) return;
        HealthUtils.setDamage(event, HealthUtils.getDamage(event) + number.doubleValue());
        DamageReport.step(event, owned.enchant().name, side);
    }

    /**
     * What an arrow was shot with, until it's gone. One a guard sent back (Shots) belongs to someone else, who isn't
     * even holding a bow: it keeps the enchants it came with, without cooldowns.
     */
    private record Volley(ItemStack tool, List<Enchants.Owned> enchants) {}

    private static final Map<UUID, Volley> VOLLEYS = new HashMap<>();

    /** null if it wasn't sent back */
    private static Volley returned(Entity arrow) {
        return Shots.returned(arrow) ? VOLLEYS.getOrDefault(arrow.getUniqueId(), new Volley(null, List.of())) : null;
    }

    /** chance, cooldown and the rest, starting its cooldown if it runs */
    private static boolean proc(Entity entity, Enchants.Owned owned) {
        if (!Enchants.canRun(entity, owned.enchant().name, owned.level(), 0, false, null)) return false;
        Enchants.startCooldown(entity, owned.enchant().name, owned.level(), false, null);
        return true;
    }

    // ---------- bows ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent event) {
        LivingEntity shooter = event.getEntity();
        if (!(event.getProjectile() instanceof Arrow arrow) || spawn(shooter) || spawn(arrow)) return;
        double force = event.getForce();
        SkriptBridge.set(data(arrow, "force"), force);
        ItemStack tool = Enchants.tool(shooter);
        List<Enchants.Owned> enchants = Enchants.sorted(tool, shooter);
        if (!enchants.isEmpty()) VOLLEYS.put(arrow.getUniqueId(), new Volley(tool.clone(), enchants));
        for (Enchants.Owned owned : enchants) {
            Object onShoot = owned.enchant().onShoot;
            if (onShoot == null || force < owned.enchant().threshold(owned.level()) || !proc(shooter, owned)) continue;
            SkriptBridge.set(data(arrow, "shot::" + owned.enchant().name), true);
            SkriptBridge.run(onShoot, shooter, new ItemType(tool), arrow, owned.level(), force);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow) || !(arrow.getShooter() instanceof LivingEntity shooter)) return;
        if (!(SkriptBridge.get(data(arrow, "force")) instanceof Number number) || spawn(shooter) || spawn(arrow)) return;
        double force = number.doubleValue();
        Entity victim = event.getHitEntity();
        // enchants do nothing to allies
        if (Enchants.ally(shooter, victim)) return;
        Object target = victim != null ? victim : event.getHitBlock();
        Volley returned = returned(arrow);
        ItemStack tool = returned != null ? returned.tool : Enchants.tool(shooter);
        for (Enchants.Owned owned : returned != null ? returned.enchants : Enchants.sorted(tool, shooter)) {
            Enchants.Definition enchant = owned.enchant();
            if (enchant.onHit == null || force < enchant.threshold(owned.level()) || Enchants.blockedOn(victim, enchant.name)) continue;
            // one with onShoot rolled its chance and started its cooldown when the arrow left the bow: it only
            // runs on arrows that passed then, and isn't rolled again
            if (enchant.onShoot != null) {
                String shot = data(arrow, "shot::" + enchant.name);
                if (SkriptBridge.get(shot) == null) continue;
                SkriptBridge.delete(shot);
            } else if (returned != null ? !Enchants.roll(enchant.name, owned.level(), 0) : !proc(shooter, owned)) continue;
            if (target == null) SkriptBridge.run(enchant.onHit, shooter, new ItemType(tool), arrow, owned.level(), force);
            else SkriptBridge.run(enchant.onHit, shooter, new ItemType(tool), arrow, owned.level(), force, target);
        }
    }

    // ---------- hits ----------

    /** how charged a player's swing was, gone once the hit is dealt with. the scripts read it too */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwing(PrePlayerAttackEntityEvent event) {
        SkriptBridge.set(charge(event.getPlayer()), event.getPlayer().getAttackCooldown());
    }

    private static final class Late implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent event) {
            Entity victim = event.getEntity();
            if (victim instanceof LivingEntity living && (living.isDead() || living.getHealth() <= 0)) return;
            if (event.getFinalDamage() > 0) hit(event, victim, attacker(event));
            else if (event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK) absorbed(event, victim, attacker(event));
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onDone(EntityDamageEvent event) {
            DamageReport.done(event);
        }
    }

    /** absorption takes all of a full hit: no other enchant runs then, only the ones made for it (shatter) */
    @SuppressWarnings("deprecation")
    private static void absorbed(EntityDamageEvent event, Entity victim, Entity attacker) {
        if (attacker == null || Enchants.ally(attacker, victim) || event.getDamage(EntityDamageEvent.DamageModifier.ABSORPTION) >= 0) return;
        if (attacker instanceof Player && SkriptBridge.number(SkriptBridge.get(charge(attacker)), 0) != 1) return;
        ItemStack tool = Enchants.tool(attacker);
        for (Enchants.Owned owned : Enchants.sorted(tool, attacker)) {
            Object onAbsorbed = owned.enchant().onAbsorbed;
            if (onAbsorbed == null || !proc(attacker, owned)) continue;
            add(event, SkriptBridge.runValue(onAbsorbed, attacker, new ItemType(tool), owned.level(), victim, HealthUtils.getDamage(event)), owned, "attacker");
        }
    }

    private static void hit(EntityDamageEvent event, Entity victim, Entity attacker) {
        ItemStack tool = Enchants.tool(attacker);
        // the attacker's enchants do nothing to allies: it's a plain hit
        boolean ally = Enchants.ally(attacker, victim);
        if (attacker != null && !ally && event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE) {
            Volley returned = returned(((EntityDamageByEntityEvent) event).getDamager());
            if (returned != null) shot((EntityDamageByEntityEvent) event, victim, attacker, returned.enchants, true);
            else if (tool != null && tool.getType() == Material.BOW) shot((EntityDamageByEntityEvent) event, victim, attacker, Enchants.sorted(tool, attacker), false);
        } else if (attacker != null && !ally && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            // mobs have no charge: every hit they land counts as a full one
            if (!(attacker instanceof Player)) SkriptBridge.set(charge(attacker), 1L);
            if (SkriptBridge.number(SkriptBridge.get(charge(attacker)), 0) == 1) {
                attack(event, victim, attacker, tool, (level, item) -> new Object[]{attacker, item, level, victim, HealthUtils.getDamage(event)});
            }
        }

        // functions that take an attacker always get one: without any, the victim stands in
        Entity by = attacker != null ? attacker : victim;
        attacked(event, victim, Enchants.tool(victim), by);
        ItemStack helmet = ally ? null : Enchants.helmet(attacker);
        if (helmet != null && helmet.getType() == Material.LEATHER_HELMET) {
            attack(event, victim, attacker, helmet, (level, item) -> new Object[]{attacker, item, level, victim, HealthUtils.getDamage(event), event.getCause()});
        }
        attacked(event, victim, Enchants.helmet(victim), by);

        if (event.getDamage() < 0) event.setCancelled(true);
        if (attacker != null) SkriptBridge.delete(charge(attacker));
    }

    private interface Arguments {
        Object[] of(long level, ItemType item);
    }

    private static void attack(EntityDamageEvent event, Entity victim, Entity attacker, ItemStack item, Arguments arguments) {
        for (Enchants.Owned owned : Enchants.sorted(item, attacker)) {
            Object onAttack = owned.enchant().onAttack;
            if (onAttack == null || Enchants.blockedOn(victim, owned.enchant().name) || !proc(attacker, owned)) continue;
            add(event, SkriptBridge.runValue(onAttack, arguments.of(owned.level(), new ItemType(item))), owned, "attacker");
        }
    }

    private static void shot(EntityDamageByEntityEvent event, Entity victim, Entity attacker, List<Enchants.Owned> enchants, boolean returned) {
        Entity projectile = event.getDamager();
        // no force: it wasn't shot from a bow, or from spawn
        if (!(SkriptBridge.get(data(projectile, "force")) instanceof Number number)) return;
        double force = number.doubleValue();
        for (Enchants.Owned owned : enchants) {
            Enchants.Definition enchant = owned.enchant();
            if (enchant.onAttack == null || force < enchant.threshold(owned.level()) || Enchants.blockedOn(victim, enchant.name)) continue;
            if (returned ? !Enchants.roll(enchant.name, owned.level(), 0) : !proc(attacker, owned)) continue;
            add(event, SkriptBridge.runValue(enchant.onAttack, attacker, victim, projectile, owned.level(), force, HealthUtils.getDamage(event)), owned, "attacker");
        }
    }

    private static void attacked(EntityDamageEvent event, Entity victim, ItemStack item, Entity by) {
        for (Enchants.Owned owned : Enchants.sorted(item, victim)) {
            Object onAttacked = owned.enchant().onAttacked;
            if (onAttacked == null || !proc(victim, owned)) continue;
            add(event, SkriptBridge.runValue(onAttacked, victim, new ItemType(item), owned.level(), by, HealthUtils.getDamage(event), event.getCause()), owned, "victim");
        }
    }

    // ---------- deaths ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (!spawn(victim)) {
            Entity attacker = attacker(victim.getLastDamageCause());
            worn(victim, enchant -> enchant.onDeath, attacker);
            if (attacker != null) worn(attacker, enchant -> enchant.onKill, victim);
        }
        // a tick later: enchants still read a mob's cache in this event
        if (!(victim instanceof Player)) {
            String cached = "-cached enchantments::" + SkriptBridge.key(victim) + "::*";
            if (!SkriptBridge.list(cached).isEmpty()) Bukkit.getScheduler().runTask(plugin, () -> SkriptBridge.delete(cached));
        }
    }

    private static void worn(Entity entity, Function<Enchants.Definition, Object> hook, Entity other) {
        if (!(entity instanceof LivingEntity living)) return;
        EntityEquipment equipment = living.getEquipment();
        if (equipment == null) return;
        for (ItemStack item : new ItemStack[]{equipment.getItemInMainHand(), equipment.getHelmet(), equipment.getChestplate(), equipment.getLeggings(), equipment.getBoots()}) {
            if (item == null || item.isEmpty()) continue;
            for (Enchants.Owned owned : Enchants.sorted(item, entity)) {
                Object function = hook.apply(owned.enchant());
                if (function == null || !proc(entity, owned)) continue;
                if (other == null) SkriptBridge.run(function, entity, new ItemType(item), owned.level());
                else SkriptBridge.run(function, entity, new ItemType(item), owned.level(), other);
            }
        }
    }

    // ---------- allies ----------

    /** allies can't hit or shoot each other: before anything else looks at the hit */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAllyHit(EntityDamageByEntityEvent event) {
        if (Enchants.ally(attacker(event), event.getEntity())) event.setCancelled(true);
    }

    // ---------- summons and arrows ----------

    /** {-<entity>::*} is gone with the entity */
    @EventHandler
    public void onRemove(EntityRemoveFromWorldEvent event) {
        if (event.getEntity() instanceof Projectile projectile) {
            VOLLEYS.remove(projectile.getUniqueId());
            Shots.forget(projectile);
        }
        String all = data(event.getEntity(), "*");
        if (!SkriptBridge.list(all).isEmpty()) SkriptBridge.delete(all);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTarget(EntityTargetEvent event) {
        // summons leave allies alone
        if (Enchants.ally(event.getEntity(), event.getTarget())) event.setCancelled(true);
    }

    // ---------- keeping the cache right ----------

    private static void cacheLater(Player player, int ticks) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) Enchants.cache(player);
        }, ticks);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        cacheLater(event.getPlayer(), 10);
    }

    /** in spawn, swapping items around shows (and counts) right away */
    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        if (spawn(event.getPlayer())) cacheLater(event.getPlayer(), 1);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (spawn(event.getPlayer())) cacheLater(event.getPlayer(), 1);
    }

    /** the first player to get a tool is written on it */
    @EventHandler
    public void onSlot(PlayerInventorySlotChangeEvent event) {
        ItemStack item = event.getNewItemStack();
        switch (item.getType()) {
            case DIAMOND_PICKAXE, LEATHER_HELMET, DIAMOND_SWORD, BOW -> {}
            default -> { return; }
        }
        if (DataTags.has(item, "original_owner")) return;
        ItemStack now = event.getPlayer().getInventory().getItem(event.getSlot());
        if (now == null || now.getType() != item.getType() || DataTags.has(now, "original_owner")) return;
        DataTags.set(now, "original_owner", event.getPlayer().getUniqueId());
        DataTags.set(now, "original_owner_name", event.getPlayer().getName());
        event.getPlayer().getInventory().setItem(event.getSlot(), now);
    }
}
