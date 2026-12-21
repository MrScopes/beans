package me.mrscopes.beans.menu;

import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * Hands out a summoned book and announces it: what summon.sk used to do with
 * giveORvaultORdrop and beaconAnnounce, for the usual case, without running Skript.
 * <ul>
 * <li>it goes into their inventory. What doesn't fit goes through giveORvaultORdrop (vaults, then
 * the floor), and so does an ultimate (it makes them the wielder)</li>
 * <li>the chat follows beaconAnnounce and shouldSeeBeaconAnnouncement (beacon.sk): the summoner
 * by their "beacon announcements" setting, everyone else by "others beacon announcements". An
 * ultimate is announced by Skript (ultimateAnnounce: everyone hears it)</li>
 * <li>tutorialDid(player, "beacon") runs only for a player whose tutorial is waiting on it</li>
 * </ul>
 * The settings are read on the main thread (a few variable lookups per player); the messages to
 * everyone else are sent from another thread.
 */
final class BeaconHandout {

    private BeaconHandout() {}

    static Plugin plugin;

    static void give(Player player, BeaconRolls.Book book) {
        ItemStack item = book.item();
        String key = SkriptBridge.key(player);
        if ("beacon".equals(SkriptBridge.get("-tutorial::" + key + "::waiting"))) {
            SkriptBridge.call("tutorialDid", player, "beacon");
        }
        if (book.rank() >= 5) {
            SkriptBridge.call("giveORvaultORdrop", player, item);
            SkriptBridge.call("beaconAnnounce", player, item, book.rarity());
            return;
        }
        for (ItemStack left : player.getInventory().addItem(item.clone()).values()) {
            SkriptBridge.call("giveORvaultORdrop", player, left);
        }
        announce(player, key, book);
    }

    private static void announce(Player player, String key, BeaconRolls.Book book) {
        String rarity = book.rarity();
        Component name = book.name();
        if (shouldSee(key, "beacon announcements", rarity)) {
            switch (rarity) {
                case "Ascended" -> player.sendMessage(Texts.parse("<color:#B66BFF>✧</color> <gradient:#FF7AD9:#E07BFF:#B66BFF:#8F5CFF:#B66BFF:#E07BFF:#FF7AD9><bold>ASCENDED</bold></gradient><color:#FF7AD9><bold>!</bold></color>"));
                case "Legendary" -> player.sendMessage(Texts.parse("<gold><bold>LEGENDARY!"));
                case "Ultra Rare" -> player.sendMessage(Texts.parse("&b&lULTRA LUCKY!"));
                default -> {}
            }
            player.sendMessage(Component.textOfChildren(Texts.parse("You summoned a "), name,
                    Texts.parse(" &fenchantment book!")));
        }

        String before = switch (rarity) {
            case "Ascended" -> "<color:#B66BFF>✧</color> <gradient:#FF7AD9:#E07BFF:#B66BFF:#8F5CFF:#B66BFF:#E07BFF:#FF7AD9><bold>ASCENDED</bold></gradient><color:#FF7AD9><bold>!</bold></color> ";
            case "Legendary" -> "<gold><bold>LEGENDARY!</bold></gold> ";
            case "Ultra Rare" -> "<aqua><bold>INSANELY LUCKY!</bold></aqua> ";
            case "Rare" -> "";
            default -> null;
        };
        if (before == null) return;
        String after = rarity.equals("Rare") ? " &fenchantment book!" : " &fbook!";

        List<Player> hear = new ArrayList<>();
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other == player) continue;
            if (shouldSee(SkriptBridge.key(other), "others beacon announcements", rarity)) hear.add(other);
        }
        if (hear.isEmpty()) return;
        if (rarity.equals("Legendary") || rarity.equals("Ascended")) {
            for (Player other : hear) {
                other.playSound(other, Sound.ENTITY_ENDER_DRAGON_DEATH, 0.2f, 1);
                if (rarity.equals("Ascended")) {
                    other.playSound(other, Sound.ENTITY_ENDER_DRAGON_DEATH, 0.2f, 0.1f);
                    other.playSound(other, Sound.ENTITY_ENDER_DRAGON_DEATH, 0.2f, 2);
                }
            }
        }
        String who = player.getName();
        Runnable send = () -> {
            Component message = Component.textOfChildren(
                    Texts.parse(before + "&f" + who + " summoned a "), name, Texts.parse(after));
            for (Player other : hear) other.sendMessage(message);
        };
        if (plugin != null && plugin.isEnabled()) Bukkit.getScheduler().runTaskAsynchronously(plugin, send);
        else send.run();
    }

    /** shouldSeeBeaconAnnouncement (beacon.sk): their setting, or its default */
    private static boolean shouldSee(String key, String setting, String rarity) {
        Object value = SkriptBridge.get("setting::" + key + "::" + setting);
        if (value == null) value = SkriptBridge.get("-setting::" + setting + "::default");
        String chosen = String.valueOf(value);
        if (chosen.equals("All")) return true;
        if (chosen.equals("None")) return false;
        return switch (rarity) {
            case "Rare" -> chosen.equals("Rare");
            case "Ultra Rare" -> chosen.equals("Rare") || chosen.equals("Ultra Rare");
            // "Ultimate" is what the Legendary option was called before
            case "Legendary", "Ascended" -> chosen.equals("Rare") || chosen.equals("Ultra Rare")
                    || chosen.equals("Legendary") || chosen.equals("Ultimate");
            default -> false;
        };
    }
}
