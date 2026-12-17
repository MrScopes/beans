package me.mrscopes.beans.test;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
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
        UUID uuid = UUID.nameUUIDFromBytes(("FakePlayer:" + name).getBytes(StandardCharsets.UTF_8));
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
        player.getBukkitEntity().teleport(at);
        return player.getBukkitEntity();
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
