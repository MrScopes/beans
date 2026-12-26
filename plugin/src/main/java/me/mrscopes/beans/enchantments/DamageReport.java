package me.mrscopes.beans.enchantments;

import ch.njol.skript.bukkitutil.HealthUtils;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * /damagereport: what made up every hit someone deals or takes, step by step. The script (core/damagereport.sk)
 * has the command and writes the message. Nothing is recorded unless someone in the hit has it on.
 * Main thread only, damage in hearts.
 */
public final class DamageReport implements Listener {
    private static final Set<UUID> WATCHING = new HashSet<>();
    /** hits being dealt with right now, the innermost last: an enchant can deal damage in the middle of one */
    private static final List<Report> OPEN = new ArrayList<>();
    /** this tick's, in the order they started */
    private static final List<Report> REPORTS = new ArrayList<>();
    private static Plugin plugin;

    private static final class Report {
        EntityDamageEvent event;
        Entity attacker, victim;
        String cause;
        double base, last, total;
        boolean cancelled, done;
        final List<String> details = new ArrayList<>(), names = new ArrayList<>(), sides = new ArrayList<>();
        final List<Double> changes = new ArrayList<>();

        void step(String name, String side, double change) {
            if (Math.abs(change) < 0.0005) return;
            names.add(name);
            sides.add(side);
            changes.add(change);
        }
    }

    private DamageReport() {}

    static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new DamageReport(), owner);
    }

    /** true: it's on now */
    public static boolean toggle(Player player) {
        if (WATCHING.remove(player.getUniqueId())) return false;
        WATCHING.add(player.getUniqueId());
        return true;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        WATCHING.remove(event.getPlayer().getUniqueId());
    }

    // ---------- recording ----------

    /** before anything changes it */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        if (WATCHING.isEmpty()) return;
        Entity victim = event.getEntity();
        String key = SkriptBridge.key(victim);
        // dealt by an enchant: damage() in combat.sk
        String cause = SkriptBridge.get("-damage cause::" + key) instanceof String text ? text : null;
        Entity attacker = null;
        if (cause != null) attacker = SkriptBridge.get("-last attacker::" + key) instanceof Entity entity ? entity : null;
        else if (event instanceof EntityDamageByEntityEvent by) {
            attacker = by.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter ? shooter : by.getDamager();
        }
        if (!WATCHING.contains(victim.getUniqueId()) && (attacker == null || !WATCHING.contains(attacker.getUniqueId()))) return;

        Report report = new Report();
        report.event = event;
        report.attacker = attacker;
        report.victim = victim;
        report.cause = cause != null ? cause : event.getCause().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        report.base = report.last = HealthUtils.getDamage(event);
        if (cause != null) {
            // damage() took their armor off before dealing it
            double raw = SkriptBridge.number(SkriptBridge.get("-damage raw::" + key), report.base);
            report.step("armor and effects", "victim", report.base - raw);
            report.base = raw;
        } else details(report, event, attacker);

        if (REPORTS.isEmpty()) Bukkit.getScheduler().runTask(plugin, DamageReport::send);
        REPORTS.add(report);
        OPEN.add(report);
    }

    /** what the base damage already has in it */
    private static void details(Report report, EntityDamageEvent event, Entity attacker) {
        if (!(event instanceof EntityDamageByEntityEvent by)) return;
        if (event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK && attacker instanceof Player) {
            double charge = SkriptBridge.number(SkriptBridge.get("-pre attack cooldown::" + SkriptBridge.key(attacker)), 1);
            // enchants with onAttack only run on a full swing
            if (charge < 1) report.details.add(Math.round(charge * 100) + "% charged, so no sword enchants");
        }
        if (by.isCritical()) report.details.add("critical hit");
        if (by.getDamager() instanceof AbstractArrow arrow && arrow.getWeapon() != null) {
            int power = arrow.getWeapon().getEnchantmentLevel(Enchantment.POWER);
            // vanilla adds half a point a level and another half to the arrow, then multiplies that by its speed
            double extra = power * 0.5 + 0.5;
            if (power > 0) report.details.add(String.format(Locale.ROOT, "about %.2f of it from Power %d", report.base * extra / (arrow.getDamage() + extra), power));
        }
    }

    private static Report open(EntityDamageEvent event) {
        for (int i = OPEN.size() - 1; i >= 0; i--) if (OPEN.get(i).event == event) return OPEN.get(i);
        return null;
    }

    /** whatever changed since the last step was this. side: "attacker" or "victim", whose it is */
    static void step(EntityDamageEvent event, String name, String side) {
        if (OPEN.isEmpty()) return;
        Report report = open(event);
        if (report != null) step(report, name, side);
    }

    private static void step(Report report, String name, String side) {
        double now = HealthUtils.getDamage(report.event);
        report.step(name, side, now - report.last);
        report.last = now;
    }

    /** the same for a script that just set the damage of a hit on them */
    public static void step(Entity victim, String name, String side) {
        for (int i = OPEN.size() - 1; i >= 0; i--) {
            if (!OPEN.get(i).victim.equals(victim)) continue;
            step(OPEN.get(i), name, side);
            return;
        }
    }

    /** after everything else */
    @SuppressWarnings("deprecation")
    static void done(EntityDamageEvent event) {
        if (OPEN.isEmpty()) return;
        Report report = open(event);
        if (report == null) return;
        // a script that doesn't say what it did
        step(report, "something else", "");
        for (EntityDamageEvent.DamageModifier modifier : EntityDamageEvent.DamageModifier.values()) {
            if (modifier == EntityDamageEvent.DamageModifier.BASE || !event.isApplicable(modifier)) continue;
            report.step(switch (modifier) {
                case MAGIC -> "Protection";
                case ARMOR -> "vanilla armor";
                case RESISTANCE -> "vanilla resistance";
                case ABSORPTION -> "absorption hearts";
                case BLOCKING -> "shield";
                default -> modifier.name().toLowerCase(Locale.ROOT).replace('_', ' ');
            }, "victim", event.getDamage(modifier) / 2);
        }
        report.total = event.getFinalDamage() / 2;
        report.cancelled = event.isCancelled();
        report.done = true;
        OPEN.remove(report);
    }

    // ---------- sending ----------

    /** a tick later: a hit comes before the ones it set off, and all of them are finished */
    private static void send() {
        List<Report> reports = new ArrayList<>(REPORTS);
        REPORTS.clear();
        OPEN.clear();
        for (Report report : reports) {
            if (!report.done) continue;
            tell(report, report.victim);
            if (report.attacker != null && !report.attacker.equals(report.victim)) tell(report, report.attacker);
        }
    }

    private static void tell(Report report, Entity to) {
        if (!(to instanceof Player player) || !player.isOnline() || !WATCHING.contains(player.getUniqueId())) return;
        SkriptBridge.call("damageReportSend", player, report.attacker == null ? "" : report.attacker.getName(), report.victim.getName(),
                report.cause, report.base, report.total, report.cancelled, String.join(", ", report.details),
                report.names.toArray(), report.sides.toArray(), report.changes.toArray());
    }
}
