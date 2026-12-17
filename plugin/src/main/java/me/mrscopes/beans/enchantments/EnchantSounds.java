package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * playEnchantmentSound (settings/utilities.sk): plays an enchant's sound to whoever of the given
 * players is close enough to hear it (16 blocks, or 16 x its volume when that's louder) and hasn't
 * turned it off. The settings stay Skript's: {setting::<uuid>::<setting>}, else its default.
 */
public final class EnchantSounds {

    private EnchantSounds() {}

    /** type: "mining" or "combat". How many heard it. */
    public static int play(String type, String sound, double volume, double pitch, Location at, Player... players) {
        return playFrom(type, sound, volume, pitch, at, null, players);
    }

    /** The same, with whose enchant it is, for "Yours Only" (null: nobody's). */
    public static int playFrom(String type, String sound, double volume, double pitch, Location at, Player origin, Player... players) {
        World world = at.getWorld();
        if (world == null || players == null) return 0;
        boolean mining = "mining".equals(type);
        boolean combat = "combat".equals(type);
        if (!mining && !combat) return 0; // like the Skript version: other types play nothing
        double range = 16 * Math.max(volume, 1);
        double rangeSquared = range * range;
        String setting = mining ? "mining enchantment sounds" : "combat enchantment sounds";
        Object fallback = SkriptBridge.get("-setting::" + setting + "::default");

        int heard = 0;
        for (Player player : players) {
            if (player == null || player.getWorld() != world) continue;
            if (player.getLocation().distanceSquared(at) > rangeSquared) continue;
            Object value = SkriptBridge.get("setting::" + player.getUniqueId() + "::" + setting);
            if (value == null) value = fallback;
            if (mining) {
                if ("None".equals(value)) continue;
                if ("Yours Only".equals(value) && (origin == null || !origin.equals(player))) continue;
            } else if ("disabled".equals(value)) {
                continue;
            }
            player.playSound(at, sound, SoundCategory.MASTER, (float) volume, (float) pitch);
            heard++;
        }
        return heard;
    }

    /** The same, to everyone online. */
    public static int playAll(String type, String sound, double volume, double pitch, Location at, Player origin) {
        return playFrom(type, sound, volume, pitch, at, origin, Bukkit.getOnlinePlayers().toArray(Player[]::new));
    }
}
