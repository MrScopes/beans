package me.mrscopes.beans.world;

import com.shanebeestudios.skbee.SkBee;
import com.shanebeestudios.skbee.api.bound.Bound;
import com.shanebeestudios.skbee.api.bound.BoundConfig;
import org.bukkit.Bukkit;
import org.bukkit.Location;

/** SkBee's bounds (the ones scripts make with "create bound"), from Java. */
public final class Bounds {
    public static final String SPAWN = "spawn", MINE = "mine";

    private Bounds() {}

    /** only looked up while SkBee is on, so nothing breaks without it */
    private static final class Config {
        static BoundConfig get() {
            SkBee plugin = SkBee.getPlugin();
            return plugin == null ? null : plugin.getBoundConfig();
        }
    }

    public static boolean in(Location at, String id) {
        if (at.getWorld() == null || !Bukkit.getPluginManager().isPluginEnabled("SkBee")) return false;
        BoundConfig config = Config.get();
        if (config == null) return false;
        for (Bound bound : config.getBoundsAt(at)) if (id.equals(bound.getId())) return true;
        return false;
    }
}
