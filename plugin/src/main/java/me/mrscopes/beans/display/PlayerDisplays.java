package me.mrscopes.beans.display;

import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Text displays that exist only for one player: they're never added to the world, only sent to
 * that player as packets. The server doesn't track them, so they cost nothing per tick however many
 * players are around (a real entity hidden from everyone else is still checked against every
 * player, every tick).
 * <p>
 * Each display is an unspawned Bukkit TextDisplay, so it's styled with the normal API (or Skript's
 * display syntax through skript-reflect), then {@link #update} sends whatever changed.
 * Main thread only.
 * <pre>
 * set {_strip} to PlayerDisplays.create(player, "some key", location)
 * set text of {_strip} to "hello"
 * PlayerDisplays.update(player, "some key")
 * </pre>
 */
public final class PlayerDisplays implements Listener {
    private static final class Shown {
        final TextDisplay display;
        boolean sent;

        Shown(TextDisplay display) {
            this.display = display;
        }
    }

    private static final Map<UUID, Map<String, Shown>> SHOWN = new HashMap<>();
    private static Plugin plugin;

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new PlayerDisplays(), owner);
    }

    /** A new display for {@code viewer} at {@code location} (replacing one with the same key), not sent until {@link #update}. */
    public static TextDisplay create(Player viewer, String key, Location location) {
        remove(viewer, key);
        TextDisplay display = location.getWorld().createEntity(location, TextDisplay.class);
        SHOWN.computeIfAbsent(viewer.getUniqueId(), uuid -> new HashMap<>()).put(key, new Shown(display));
        return display;
    }

    public static @Nullable TextDisplay get(Player viewer, String key) {
        Map<String, Shown> displays = SHOWN.get(viewer.getUniqueId());
        if (displays == null) return null;
        Shown shown = displays.get(key);
        return shown == null ? null : shown.display;
    }

    /** Sends the display the first time, then only what changed since the last update. */
    public static void update(Player viewer, String key) {
        Map<String, Shown> displays = SHOWN.get(viewer.getUniqueId());
        if (displays == null) return;
        Shown shown = displays.get(key);
        if (shown == null) return;
        send(viewer, shown);
    }

    public static void remove(Player viewer, String key) {
        Map<String, Shown> displays = SHOWN.get(viewer.getUniqueId());
        if (displays == null) return;
        Shown shown = displays.remove(key);
        if (shown != null && shown.sent) {
            connection(viewer).send(new ClientboundRemoveEntitiesPacket(shown.display.getEntityId()));
        }
    }

    /** Removes every display of {@code viewer} whose key starts with {@code prefix}. */
    public static void removeAll(Player viewer, String prefix) {
        Map<String, Shown> displays = SHOWN.get(viewer.getUniqueId());
        if (displays == null) return;
        List<Integer> ids = new ArrayList<>();
        Iterator<Map.Entry<String, Shown>> iterator = displays.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, Shown> entry = iterator.next();
            if (!entry.getKey().startsWith(prefix)) continue;
            if (entry.getValue().sent) ids.add(entry.getValue().display.getEntityId());
            iterator.remove();
        }
        if (!ids.isEmpty()) {
            connection(viewer).send(new ClientboundRemoveEntitiesPacket(ids.stream().mapToInt(Integer::intValue).toArray()));
        }
    }

    private static void send(Player viewer, Shown shown) {
        Entity handle = ((CraftEntity) shown.display).getHandle();
        SynchedEntityData data = handle.getEntityData();
        var connection = connection(viewer);
        if (!shown.sent) {
            Vec3 position = handle.position();
            connection.send(new ClientboundAddEntityPacket(handle.getId(), handle.getUUID(),
                    position.x, position.y, position.z, handle.getXRot(), handle.getYRot(),
                    handle.getType(), 0, Vec3.ZERO, handle.getYHeadRot()));
            List<SynchedEntityData.DataValue<?>> values = data.getNonDefaultValues();
            if (values != null) connection.send(new ClientboundSetEntityDataPacket(handle.getId(), values));
            // everything is out now, so the next update only sends what changes after this
            data.packDirty();
            shown.sent = true;
        } else {
            List<SynchedEntityData.DataValue<?>> dirty = data.packDirty();
            if (dirty != null) connection.send(new ClientboundSetEntityDataPacket(handle.getId(), dirty));
        }
    }

    private static net.minecraft.server.network.ServerGamePacketListenerImpl connection(Player viewer) {
        ServerPlayer player = ((CraftPlayer) viewer).getHandle();
        return player.connection;
    }

    /** The client forgets every entity on respawn and world change: send them all again. */
    private static void resendLater(Player viewer) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!viewer.isOnline()) return;
            Map<String, Shown> displays = SHOWN.get(viewer.getUniqueId());
            if (displays == null) return;
            for (Shown shown : displays.values()) {
                // only the ones in the world they're in now
                if (!shown.display.getWorld().equals(viewer.getWorld())) continue;
                shown.sent = false;
                send(viewer, shown);
            }
        }, 2L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        SHOWN.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        resendLater(event.getPlayer());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        resendLater(event.getPlayer());
    }
}
