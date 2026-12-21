package me.mrscopes.beans.display;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Entities only one player sees (the wheel, beacon summoning, the casino tables, the enchant hud).
 *
 * The old way, spawning them for everyone and hiding them from everyone else, put every part in
 * every other player's hidden list (CraftPlayer's inverted visibility map) and nothing ever took it
 * out again, not even when the part was deleted. The entity tracker asks that map for every entity
 * and every player, every tick (CraftPlayer.canSee), and as the maps grew into the hundreds of
 * thousands that lookup became most of the tick (50 wheels spinning: ~120 ms a tick).
 *
 * Here the entity is hidden by default and shown to its owner alone: only the owner's map gets an
 * entry, and it's taken out when the entity goes away.
 */
public final class PrivateEntities implements Listener {

    private static Plugin plugin;
    /** entity -> the player it was shown to. main thread */
    private static final Map<UUID, UUID> owners = new HashMap<>();

    private PrivateEntities() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new PrivateEntities(), owner);
    }

    /** Shows the entities to the player alone. Spawn them hidden (setVisibleByDefault(false) in the
     * spawn section) and nobody else is even sent them; otherwise everyone else is told to remove them now. */
    public static void showOnlyTo(Entity[] entities, Player player) {
        for (Entity entity : entities) {
            if (entity == null || !entity.isValid()) continue;
            if (entity.isVisibleByDefault()) entity.setVisibleByDefault(false);
            owners.put(entity.getUniqueId(), player.getUniqueId());
            player.showEntity(plugin, entity);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveFromWorldEvent event) {
        Entity entity = event.getEntity();
        UUID owner = owners.remove(entity.getUniqueId());
        if (owner == null) return;
        Player player = Bukkit.getPlayer(owner);
        // takes the entry out of their visibility map (it's hidden by default, so "hide" = forget it)
        if (player != null) player.hideEntity(plugin, entity);
    }

    /** their visibility map goes with them: forget what was shown to them */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID quitter = event.getPlayer().getUniqueId();
        Set<UUID> theirs = new HashSet<>();
        for (Map.Entry<UUID, UUID> entry : owners.entrySet()) {
            if (entry.getValue().equals(quitter)) theirs.add(entry.getKey());
        }
        owners.keySet().removeAll(theirs);
    }
}
