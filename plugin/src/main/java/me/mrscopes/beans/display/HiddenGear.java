package me.mrscopes.beans.display;

import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.EnumMap;
import java.util.Map;

/**
 * Invisibility hides a player's body but not their armor or what they hold. This tells everyone
 * near them they wear and hold nothing, without touching their real items. The server resends
 * the real gear whenever it changes or the player comes back into view, so callers repeat
 * {@link #hide} on a timer (the afk pool does every second), and call {@link #show} when it ends.
 */
public final class HiddenGear {

    private HiddenGear() {}

    private static final EquipmentSlot[] SLOTS = {
            EquipmentSlot.HAND, EquipmentSlot.OFF_HAND, EquipmentSlot.HEAD,
            EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final Map<EquipmentSlot, ItemStack> NOTHING = new EnumMap<>(EquipmentSlot.class);
    private static final double RANGE_SQUARED = 96 * 96;

    static {
        for (EquipmentSlot slot : SLOTS) NOTHING.put(slot, ItemStack.empty());
    }

    public static void hide(Player[] players) {
        for (Player player : players) {
            if (player == null || !player.isOnline()) continue;
            send(player, NOTHING);
        }
    }

    /** Everyone near sees their real gear again. */
    public static void show(Player player) {
        if (!player.isOnline()) return;
        EntityEquipment equipment = player.getEquipment();
        Map<EquipmentSlot, ItemStack> real = new EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : SLOTS) real.put(slot, equipment.getItem(slot));
        send(player, real);
    }

    private static void send(Player player, Map<EquipmentSlot, ItemStack> gear) {
        for (Player viewer : player.getWorld().getPlayers()) {
            if (viewer == player || !viewer.canSee(player)) continue;
            if (viewer.getLocation().distanceSquared(player.getLocation()) > RANGE_SQUARED) continue;
            viewer.sendEquipmentChange(player, gear);
        }
    }
}
