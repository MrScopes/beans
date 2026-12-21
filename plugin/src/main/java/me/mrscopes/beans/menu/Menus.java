package me.mrscopes.beans.menu;

import com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The floating menus (the wheel, beacon summoning): opens and closes them, ticks them and passes
 * them their player's clicks and sneaks. Main thread only.
 */
public final class Menus implements Listener {
    private static final Map<UUID, WheelMenu> WHEELS = new HashMap<>();
    private static final Map<UUID, BeaconMenu> BEACONS = new HashMap<>();
    /** "summon until out" is on (stays while they're online, like the wheel's) */
    private static final Set<UUID> BEACON_AUTO = new HashSet<>();
    private static Plugin plugin;
    private static BukkitTask ticker;

    private Menus() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Menus(), owner);
        ticker = Bukkit.getScheduler().runTaskTimer(owner, Menus::tick, 1, 1);
        BeaconRolls.enable(owner);
    }

    /** server stop / plugin reload: everything owed is handed out */
    public static void disable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            closeWheel(player);
            closeBeacon(player, false);
        }
        if (ticker != null) ticker.cancel();
        BeaconRolls.disable();
    }

    private static void tick() {
        // copies: a tick can close its menu
        for (WheelMenu wheel : new ArrayList<>(WHEELS.values())) wheel.run();
        for (BeaconMenu beacon : new ArrayList<>(BEACONS.values())) beacon.run();
    }

    // ---------- the wheel ----------

    /** puts the wheel up. false if there's no room (the caller uses the chest menu then) */
    public static boolean openWheel(Player player) {
        closeWheel(player);
        WheelMenu wheel = WheelMenu.open(player);
        if (wheel == null) return false;
        WHEELS.put(player.getUniqueId(), wheel);
        wheel.scene.flush();
        return true;
    }

    public static void closeWheel(Player player) {
        WheelMenu wheel = WHEELS.remove(player.getUniqueId());
        if (wheel != null) wheel.close(false);
    }

    public static boolean wheelOpen(Player player) {
        return WHEELS.containsKey(player.getUniqueId());
    }

    // ---------- beacon summoning ----------

    public static void openBeacon(Player player) {
        closeBeacon(player, false);
        BeaconMenu menu = BeaconMenu.open(player);
        BEACONS.put(player.getUniqueId(), menu);
        menu.scene.flush();
    }

    public static void closeBeacon(Player player, boolean leaving) {
        BeaconMenu menu = BEACONS.remove(player.getUniqueId());
        if (menu != null) menu.close(leaving);
    }

    public static boolean beaconOpen(Player player) {
        return BEACONS.containsKey(player.getUniqueId());
    }

    /** a click from beacon.sk (right click with a beacon in hand, which it handles) */
    public static void beaconClick(Player player) {
        BeaconMenu menu = BEACONS.get(player.getUniqueId());
        if (menu != null) menu.clicked();
    }

    /** an event or a reload changed the odds: the wheel asks for its odds text again, open beacon summoning redraws its odds */
    public static void oddsChanged() {
        WheelMenu.forgetOdds();
        for (BeaconMenu menu : BEACONS.values()) menu.renderOdds();
    }

    static boolean beaconAuto(Player player) {
        return BEACON_AUTO.contains(player.getUniqueId());
    }

    static void setBeaconAuto(Player player, boolean on) {
        if (on) BEACON_AUTO.add(player.getUniqueId());
        else BEACON_AUTO.remove(player.getUniqueId());
    }

    /** like clicking the spin button of {@code pool}, with "spin until out" set to {@code untilOut} */
    public static void spinWheel(Player player, String pool, boolean untilOut) {
        WheelMenu wheel = WHEELS.get(player.getUniqueId());
        if (wheel != null) wheel.startSpin(pool, untilOut);
    }

    /** like clicking Summon {@code amount}x, with "summon until out" set to {@code untilOut} */
    public static void summonBeacons(Player player, int amount, boolean untilOut) {
        BeaconMenu menu = BEACONS.get(player.getUniqueId());
        if (menu != null) menu.startSummon(amount, untilOut);
    }

    /** what their menus are doing: "wheel:spin beacon:summon", "" when none is up */
    public static String state(Player player) {
        StringBuilder state = new StringBuilder();
        WheelMenu wheel = WHEELS.get(player.getUniqueId());
        if (wheel != null) state.append("wheel:").append(wheel.state());
        BeaconMenu menu = BEACONS.get(player.getUniqueId());
        if (menu != null) state.append(state.isEmpty() ? "" : " ").append("beacon:").append(menu.state());
        return state.toString();
    }

    // ---------- shared ----------

    /**
     * True if there are no solid blocks in a box around {@code origin}: x along {@code right}, y up,
     * depth along {@code forward}, checked every 0.4 blocks.
     */
    static boolean areaClear(Location origin, Vector forward, Vector right, double x1, double x2, double y1, double y2, double d1, double d2) {
        for (double x = x1; x <= x2 + 1.0E-9; x += 0.4) {
            for (double y = y1; y <= y2 + 1.0E-9; y += 0.4) {
                for (double d = d1; d <= d2 + 1.0E-9; d += 0.4) {
                    Location at = origin.clone().add(right.clone().multiply(x)).add(0, y, 0).add(forward.clone().multiply(d));
                    if (at.getBlock().getType().isSolid()) return false;
                }
            }
        }
        return true;
    }

    private static Menu clickTarget(Player player, int entityId) {
        for (Menu menu : new Menu[]{BEACONS.get(player.getUniqueId()), WHEELS.get(player.getUniqueId())}) {
            if (menu != null && menu.catcher != null && menu.catcher.id() == entityId) return menu;
        }
        return null;
    }

    // ---------- events ----------

    /** a click on a fake entity: their click box */
    @EventHandler
    public void onUseUnknown(PlayerUseUnknownEntityEvent event) {
        Menu menu = clickTarget(event.getPlayer(), event.getEntityId());
        if (menu != null) menu.clicked();
    }

    /**
     * Beacon summoning takes every click while it's up (the box missed: turning fast). Right clicks
     * with a beacon go through beacon.sk, which passes them on.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        BeaconMenu menu = BEACONS.get(event.getPlayer().getUniqueId());
        if (menu == null) return;
        boolean right = event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK;
        if (right && event.getItem() != null && event.getItem().getType() == Material.BEACON) return;
        if (event.getAction() == Action.PHYSICAL) return;
        event.setCancelled(true);
        menu.clicked();
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        // pressing only: letting go of shift right after a skip shouldn't close it
        if (!event.isSneaking()) return;
        Player player = event.getPlayer();
        BeaconMenu beacon = BEACONS.get(player.getUniqueId());
        if (beacon != null) beacon.sneak();
        WheelMenu wheel = WHEELS.get(player.getUniqueId());
        if (wheel != null) wheel.sneak();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        closeBeacon(player, true);
        WheelMenu wheel = WHEELS.remove(player.getUniqueId());
        if (wheel != null) wheel.close(true);
        BEACON_AUTO.remove(player.getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        closeBeacon(event.getPlayer(), false);
    }

    /** the client forgets every entity on respawn and world change: send them again */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        resendLater(event.getPlayer());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        resendLater(event.getPlayer());
    }

    private static void resendLater(Player player) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            WheelMenu wheel = WHEELS.get(player.getUniqueId());
            if (wheel != null && player.isOnline()) wheel.scene.resend();
        }, 2L);
    }
}
