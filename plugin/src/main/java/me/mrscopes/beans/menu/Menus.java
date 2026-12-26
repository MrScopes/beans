package me.mrscopes.beans.menu;

import com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent;
import me.mrscopes.beans.skript.SkriptBridge;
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
import org.bukkit.event.player.PlayerItemHeldEvent;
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
    private static final Map<UUID, UpgradeMenu> UPGRADES = new HashMap<>();
    private static final Map<UUID, EnchantmentsMenu> ENCHANTMENTS = new HashMap<>();
    /** whose clicks do nothing until they've let go of the button: the server tick of the last one */
    private static final Map<UUID, Integer> SWALLOWED = new HashMap<>();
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
            closeUpgrade(player);
            // a voucher being used is given back when they join
            closeEnchantments(player, false);
        }
        if (ticker != null) ticker.cancel();
        BeaconRolls.disable();
    }

    private static void tick() {
        // copies: a tick can close its menu
        for (WheelMenu wheel : new ArrayList<>(WHEELS.values())) wheel.run();
        for (BeaconMenu beacon : new ArrayList<>(BEACONS.values())) beacon.run();
        for (UpgradeMenu upgrade : new ArrayList<>(UPGRADES.values())) upgrade.run();
        for (EnchantmentsMenu enchantments : new ArrayList<>(ENCHANTMENTS.values())) enchantments.run();
    }

    // ---------- the wheel ----------

    /** puts the wheel up. false if there's no room (the caller uses the chest menu then) */
    public static boolean openWheel(Player player) {
        closeWheel(player);
        closeEnchantments(player, true);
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
        closeEnchantments(player, true);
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
        UpgradeMenu upgrade = UPGRADES.get(player.getUniqueId());
        if (upgrade != null) state.append(state.isEmpty() ? "" : " ").append("upgrade:").append(upgrade.state());
        EnchantmentsMenu enchantments = ENCHANTMENTS.get(player.getUniqueId());
        if (enchantments != null) state.append(state.isEmpty() ? "" : " ").append("enchantments:").append(enchantments.state());
        return state.toString();
    }

    // ---------- upgrading ----------

    /** the upgrade grid for the item in their hand. false if it can't be upgraded */
    public static boolean openUpgrade(Player player) {
        closeUpgrade(player);
        closeEnchantments(player, true);
        UpgradeMenu menu = UpgradeMenu.open(player);
        if (menu == null || menu.scene.closed()) return false;
        UPGRADES.put(player.getUniqueId(), menu);
        menu.scene.flush();
        return true;
    }

    public static void closeUpgrade(Player player) {
        UpgradeMenu menu = UPGRADES.remove(player.getUniqueId());
        if (menu != null) menu.close(false);
    }

    public static boolean upgradeOpen(Player player) {
        return UPGRADES.containsKey(player.getUniqueId());
    }

    // ---------- every enchantment ----------

    /** /enchantments, on {@code type}'s tab ("": the one for what they hold). It's a chooser while they use a voucher */
    public static void openEnchantments(Player player, String type) {
        EnchantmentsMenu open = ENCHANTMENTS.get(player.getUniqueId());
        if (open != null && open.isChoosing() == EnchantmentsMenu.choosing(player)) {
            open.show(type);
            return;
        }
        // not giving back: a voucher that was just used is what the new one is for
        closeEnchantments(player, false);
        closeUpgrade(player);
        EnchantmentsMenu menu = EnchantmentsMenu.open(player, type);
        ENCHANTMENTS.put(player.getUniqueId(), menu);
        menu.scene.flush();
    }

    /** a click just closed a menu: what's left of it (or holding the button) shouldn't use what's in their hand */
    static void swallowClicks(Player player) {
        SWALLOWED.put(player.getUniqueId(), Bukkit.getCurrentTick());
    }

    private static boolean swallowed(Player player) {
        Integer last = SWALLOWED.get(player.getUniqueId());
        if (last == null) return false;
        // a held button repeats every 4 ticks
        if (Bukkit.getCurrentTick() - last > 6) {
            SWALLOWED.remove(player.getUniqueId());
            return false;
        }
        swallowClicks(player);
        return true;
    }

    /** {@code giveBack}: a voucher they didn't choose anything with goes back to them */
    static void closeEnchantments(Player player, boolean giveBack) {
        EnchantmentsMenu menu = ENCHANTMENTS.remove(player.getUniqueId());
        if (menu == null) return;
        menu.close(false);
        // dead: what they get now would be lost, so it's when they respawn
        if (giveBack && menu.isChoosing() && !player.isDead()) SkriptBridge.call("refundEnchantVoucher", player);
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
        for (Menu menu : new Menu[]{ENCHANTMENTS.get(player.getUniqueId()), UPGRADES.get(player.getUniqueId()), BEACONS.get(player.getUniqueId()), WHEELS.get(player.getUniqueId())}) {
            if (menu != null && menu.catcher != null && menu.catcher.id() == entityId) return menu;
        }
        return null;
    }

    // ---------- events ----------

    /** a click on a fake entity: their click box */
    @EventHandler
    public void onUseUnknown(PlayerUseUnknownEntityEvent event) {
        Menu menu = clickTarget(event.getPlayer(), event.getEntityId());
        // it's in front of any other, whichever box the click landed on
        EnchantmentsMenu enchantments = ENCHANTMENTS.get(event.getPlayer().getUniqueId());
        if (menu != null && enchantments != null) menu = enchantments;
        if (menu != null) menu.clicked();
    }

    /**
     * Beacon summoning takes every click while it's up (the box missed: turning fast). Right clicks
     * with a beacon go through beacon.sk, which passes them on.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        Menu front = ENCHANTMENTS.get(event.getPlayer().getUniqueId());
        if (front == null) front = UPGRADES.get(event.getPlayer().getUniqueId());
        if (front != null) {
            if (event.getAction() == Action.PHYSICAL) return;
            event.setCancelled(true);
            front.clicked();
            return;
        }
        if (event.getAction() != Action.PHYSICAL && swallowed(event.getPlayer())) {
            event.setCancelled(true);
            return;
        }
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
        EnchantmentsMenu enchantments = ENCHANTMENTS.get(player.getUniqueId());
        if (enchantments != null) {
            enchantments.sneak();
            return;
        }
        BeaconMenu beacon = BEACONS.get(player.getUniqueId());
        if (beacon != null) beacon.sneak();
        WheelMenu wheel = WHEELS.get(player.getUniqueId());
        if (wheel != null) wheel.sneak();
        UpgradeMenu upgrade = UPGRADES.get(player.getUniqueId());
        if (upgrade != null) upgrade.sneak();
    }

    /** scrolling turns what the upgrade grid holds, or changes the level in /enchantments (the hand stays on the item) */
    @EventHandler(priority = EventPriority.LOW)
    public void onScroll(PlayerItemHeldEvent event) {
        UpgradeMenu upgrade = UPGRADES.get(event.getPlayer().getUniqueId());
        EnchantmentsMenu enchantments = ENCHANTMENTS.get(event.getPlayer().getUniqueId());
        if (upgrade == null && enchantments == null) return;
        event.setCancelled(true);
        int step = event.getNewSlot() - event.getPreviousSlot();
        if (step > 4) step -= 9;
        if (step < -4) step += 9;
        if (enchantments != null) enchantments.scroll(step > 0 ? 1 : -1);
        else upgrade.scroll(step > 0 ? 1 : -1);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        closeBeacon(player, true);
        UpgradeMenu upgrade = UPGRADES.remove(player.getUniqueId());
        if (upgrade != null) upgrade.close(true);
        EnchantmentsMenu enchantments = ENCHANTMENTS.remove(player.getUniqueId());
        if (enchantments != null) enchantments.close(true);
        SWALLOWED.remove(player.getUniqueId());
        WheelMenu wheel = WHEELS.remove(player.getUniqueId());
        if (wheel != null) wheel.close(true);
        BEACON_AUTO.remove(player.getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        closeBeacon(event.getPlayer(), false);
        closeUpgrade(event.getPlayer());
        // their voucher comes back when they respawn
        closeEnchantments(event.getPlayer(), false);
    }

    /** the client forgets every entity on respawn and world change: send them again */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        resendLater(player);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            // does nothing when they weren't using a voucher
            if (player.isOnline() && !ENCHANTMENTS.containsKey(player.getUniqueId())) SkriptBridge.call("refundEnchantVoucher", player);
        }, 2L);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        resendLater(event.getPlayer());
    }

    private static void resendLater(Player player) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            WheelMenu wheel = WHEELS.get(player.getUniqueId());
            if (wheel != null && player.isOnline()) wheel.scene.resend();
            UpgradeMenu upgrade = UPGRADES.get(player.getUniqueId());
            if (upgrade != null && player.isOnline()) upgrade.scene.resend();
        }, 2L);
    }
}
