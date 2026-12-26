package me.mrscopes.beans.menu;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Display;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A set of entities that exist only for one player: never added to the world, only sent to them as
 * packets. The server doesn't track them, check them against other players, tick them or let players
 * bump into them, so a menu costs nothing per tick besides its own animation however many players
 * are around (real entities hidden from everyone else still cost all of that).
 * <p>
 * Change entities freely, then {@link #flush} sends what changed: new ones, their data (only what
 * changed), moves, and which of them ride the player (that's done on the client too: the server
 * never knows). Main thread only.
 */
public final class FakeScene {
    /** every open scene of a player, to send their passengers as one list */
    private static final Map<UUID, List<FakeScene>> BY_VIEWER = new HashMap<>();

    final Player viewer;
    private final List<FakeEntity> entities = new ArrayList<>();
    private final List<Integer> removed = new ArrayList<>();
    private boolean mountsChanged;
    private boolean closed;

    public FakeScene(Player viewer) {
        this.viewer = viewer;
        BY_VIEWER.computeIfAbsent(viewer.getUniqueId(), uuid -> new ArrayList<>()).add(this);
    }

    public Player viewer() {
        return viewer;
    }

    // ---------- making entities ----------

    public FakeEntity text(Location at) {
        TextDisplay display = at.getWorld().createEntity(at, TextDisplay.class);
        return add(display);
    }

    public FakeEntity item(Location at) {
        ItemDisplay display = at.getWorld().createEntity(at, ItemDisplay.class);
        return add(display);
    }

    public FakeEntity block(Location at) {
        org.bukkit.entity.BlockDisplay display = at.getWorld().createEntity(at, org.bukkit.entity.BlockDisplay.class);
        return add(display);
    }

    /** for showing armor as it's worn (an item display only shows its icon, no trim) */
    public FakeEntity armorStand(Location at) {
        org.bukkit.entity.ArmorStand stand = at.getWorld().createEntity(at, org.bukkit.entity.ArmorStand.class);
        return add(stand);
    }

    public FakeEntity interaction(Location at) {
        Interaction interaction = at.getWorld().createEntity(at, Interaction.class);
        return add(interaction);
    }

    private FakeEntity add(org.bukkit.entity.Entity bukkit) {
        FakeEntity entity = new FakeEntity(bukkit);
        if (bukkit instanceof Display display) {
            // full bright: otherwise the light comes from where it is (the player's head when riding)
            display.setBrightness(new Display.Brightness(15, 15));
        }
        entities.add(entity);
        return entity;
    }

    public void remove(FakeEntity entity) {
        if (!entities.remove(entity)) return;
        if (entity.sent) removed.add(entity.id());
        if (entity.mounted) mountsChanged = true;
    }

    public void removeAll() {
        for (FakeEntity entity : new ArrayList<>(entities)) remove(entity);
    }

    public List<FakeEntity> entities() {
        return entities;
    }

    /** rides the viewer on their client (it follows them with no packets). see {@link #flush} */
    public void mount(FakeEntity entity, boolean mounted) {
        if (entity.mounted == mounted) return;
        entity.mounted = mounted;
        mountsChanged = true;
    }

    /**
     * Removes it from their screen and adds it again in the same flush, with what it is now. Moving
     * a display between riding and standing in the world makes the client draw it badly for a frame;
     * a fresh one doesn't.
     */
    public void respawn(FakeEntity entity) {
        if (!entity.sent) return;
        removed.add(entity.id());
        entity.sent = false;
        if (entity.mounted) mountsChanged = true;
    }

    /** sends everything again (the client forgets every entity on respawn and world change) */
    public void resend() {
        for (FakeEntity entity : entities) entity.sent = false;
        removed.clear();
        mountsChanged = true;
    }

    /**
     * Takes everything off their screen, for good. {@code send}: false when they're leaving (no
     * point sending them anything).
     */
    public void close(boolean send) {
        if (closed) return;
        closed = true;
        removeAll();
        List<FakeScene> scenes = BY_VIEWER.get(viewer.getUniqueId());
        if (scenes != null) {
            scenes.remove(this);
            if (scenes.isEmpty()) BY_VIEWER.remove(viewer.getUniqueId());
        }
        if (!send || !viewer.isOnline()) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
        if (mountsChanged) packets.add(passengers(viewer));
        removed.clear();
        send(packets);
    }

    public boolean closed() {
        return closed;
    }

    // ---------- sending ----------

    /** sends what changed since the last flush, as one bundle (the client applies it all in the same frame) */
    public void flush() {
        if (closed || !viewer.isOnline()) return;
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        if (!removed.isEmpty()) {
            packets.add(new ClientboundRemoveEntitiesPacket(removed.stream().mapToInt(Integer::intValue).toArray()));
            removed.clear();
        }
        for (FakeEntity entity : entities) {
            net.minecraft.world.entity.Entity handle = entity.handle;
            SynchedEntityData data = handle.getEntityData();
            if (!entity.sent) {
                packets.add(new ClientboundAddEntityPacket(handle.getId(), handle.getUUID(),
                        entity.posX, entity.posY, entity.posZ, entity.pitch, entity.yaw,
                        handle.getType(), 0, Vec3.ZERO, entity.yaw));
                List<SynchedEntityData.DataValue<?>> values = data.getNonDefaultValues();
                if (values != null) packets.add(new ClientboundSetEntityDataPacket(handle.getId(), values));
                // its scale is an attribute, not data
                if (handle instanceof net.minecraft.world.entity.LivingEntity living) {
                    var attributes = living.getAttributes().getSyncableAttributes();
                    if (!attributes.isEmpty()) packets.add(new ClientboundUpdateAttributesPacket(handle.getId(), attributes));
                }
                if (entity.helmet != null) packets.add(equipment(entity));
                entity.equipmentChanged = false;
                // everything is out now: the next flush only sends what changes after this
                data.packDirty();
                entity.sent = true;
                entity.moved = false;
                continue;
            }
            List<SynchedEntityData.DataValue<?>> dirty = data.packDirty();
            if (dirty != null) packets.add(new ClientboundSetEntityDataPacket(handle.getId(), dirty));
            if (entity.equipmentChanged) {
                entity.equipmentChanged = false;
                packets.add(equipment(entity));
            }
            if (entity.moved) {
                entity.moved = false;
                packets.add(new ClientboundTeleportEntityPacket(handle.getId(),
                        new PositionMoveRotation(new Vec3(entity.posX, entity.posY, entity.posZ), Vec3.ZERO, entity.yaw, entity.pitch),
                        Set.of(), false));
            }
        }
        // after the entities exist on the client
        if (mountsChanged) {
            mountsChanged = false;
            packets.add(passengers(viewer));
        }
        send(packets);
    }

    private static ClientboundSetEquipmentPacket equipment(FakeEntity entity) {
        net.minecraft.world.item.ItemStack helmet = entity.helmet == null
                ? net.minecraft.world.item.ItemStack.EMPTY : CraftItemStack.asNMSCopy(entity.helmet);
        return new ClientboundSetEquipmentPacket(entity.id(), List.of(Pair.of(net.minecraft.world.entity.EquipmentSlot.HEAD, helmet)));
    }

    private void send(List<Packet<? super ClientGamePacketListener>> packets) {
        if (packets.isEmpty()) return;
        ServerPlayer player = ((CraftPlayer) viewer).getHandle();
        if (packets.size() == 1) player.connection.send(packets.getFirst());
        else player.connection.send(new ClientboundBundlePacket(packets));
    }

    /**
     * What rides the player on their own screen: their real passengers (if any) and every mounted
     * fake entity of all their scenes. The packet replaces the whole list, so it's always all of them.
     */
    private static ClientboundSetPassengersPacket passengers(Player viewer) {
        ServerPlayer player = ((CraftPlayer) viewer).getHandle();
        List<Integer> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity passenger : player.getPassengers()) ids.add(passenger.getId());
        List<FakeScene> scenes = BY_VIEWER.get(viewer.getUniqueId());
        if (scenes != null) {
            for (FakeScene scene : scenes) {
                for (FakeEntity entity : scene.entities) {
                    if (entity.mounted && entity.sent) ids.add(entity.id());
                }
            }
        }
        // the packet only has a decoding constructor besides "from a real entity"
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarInt(player.getId());
        buffer.writeVarIntArray(ids.stream().mapToInt(Integer::intValue).toArray());
        try {
            return ClientboundSetPassengersPacket.STREAM_CODEC.decode(buffer);
        } finally {
            buffer.release();
        }
    }
}
