package me.mrscopes.beans.test;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fake players for testing things that need a second player (trades, /pay, clans...). They join like
 * a real player (join/quit events fire, scripts see a normal Player), but their connection goes
 * nowhere: packets sent to them are dropped. The server never ticks that connection, so they can't
 * time out. Skript drives what they do. Main thread only.
 */
public final class FakePlayers {
    private static final Map<UUID, ServerPlayer> FAKES = new ConcurrentHashMap<>();

    private FakePlayers() {}

    /** Joins a fake player with this name (max 16 characters) at {@code at}, or returns the one already on. */
    public static Player spawn(String name, Location at) {
        UUID uuid = id(name);
        ServerPlayer existing = FAKES.get(uuid);
        if (existing != null && !existing.isRemoved()) {
            existing.getBukkitEntity().teleport(at);
            return existing.getBukkitEntity();
        }

        MinecraftServer server = MinecraftServer.getServer();
        ServerLevel level = ((CraftWorld) at.getWorld()).getHandle();
        GameProfile profile = new GameProfile(uuid, name);
        ServerPlayer player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());

        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                ReferenceCountUtil.release(message);
                promise.setSuccess();
            }
        });
        connection.address = new InetSocketAddress("127.0.0.1", 0);

        server.getPlayerList().placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        FAKES.put(uuid, player);
        // nothing can hurt them until their game says it's loaded
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        player.getBukkitEntity().teleport(at);
        return player.getBukkitEntity();
    }

    /** the uuid the fake player with this name has, on or not */
    public static UUID id(String name) {
        return UUID.nameUUIDFromBytes(("FakePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * What their own game would do in a tick: moves them by their velocity (dashes, knockback), and turns them to
     * look at a point. falls: whether gravity pulls them.
     */
    public static void tick(Player player, Location lookAt, boolean falls) {
        ServerPlayer handle = FAKES.get(player.getUniqueId());
        if (handle == null || handle.isRemoved()) return;
        Vec3 moving = handle.getDeltaMovement();
        if (moving.lengthSqr() > 1.0E-6) handle.move(MoverType.SELF, moving);
        double drag = handle.onGround() ? 0.546 : 0.91;
        double up = handle.onGround() && moving.y < 0 ? 0 : moving.y;
        handle.setDeltaMovement(moving.x * drag, (up - (falls ? 0.08 : 0)) * 0.98, moving.z * drag);

        Location eye = player.getEyeLocation();
        if (lookAt.getWorld() != eye.getWorld() || lookAt.distanceSquared(eye) < 0.01) return;
        Location facing = eye.setDirection(lookAt.toVector().subtract(eye.toVector()));
        handle.setYRot(facing.getYaw());
        handle.setXRot(facing.getPitch());
        handle.setYHeadRot(facing.getYaw());
        handle.setYBodyRot(facing.getYaw());
    }

    public static boolean isFake(Player player) {
        return FAKES.containsKey(player.getUniqueId());
    }

    /** Takes a fake player off the server (fires quit, saves them like a normal leave). */
    public static void remove(Player player) {
        ServerPlayer handle = FAKES.remove(player.getUniqueId());
        if (handle == null) return;
        if (!handle.isRemoved()) {
            MinecraftServer.getServer().getPlayerList().remove(handle);
        }
        handle.connection.connection.channel.close();
    }

    public static void removeAll() {
        for (ServerPlayer handle : List.copyOf(FAKES.values())) {
            remove(handle.getBukkitEntity());
        }
    }

    public static List<Player> all() {
        List<Player> players = new java.util.ArrayList<>();
        for (ServerPlayer handle : FAKES.values()) {
            players.add(handle.getBukkitEntity());
        }
        return players;
    }
}
