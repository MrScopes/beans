package me.mrscopes.beans.disguise;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatMessage;
import me.mrscopes.beans.Beans;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Chat for alts. A client's chat key is signed by Mojang for its real UUID, and the server checks
 * it against the player's: an alt's UUID fails that and gets disconnected. So for alts the key is
 * dropped, and since signed chat then has nothing to check against, their chat and signed commands
 * are taken here and run again unsigned (Player#chat, Player#performCommand). Its own class so the
 * plugin still loads without packetevents.
 */
final class AltChat extends PacketListenerAbstract {

    private AltChat() {
        super(PacketListenerPriority.LOW);
    }

    static void register() {
        PacketEvents.getAPI().getEventManager().registerListener(new AltChat());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        var type = event.getPacketType();
        if (type != PacketType.Play.Client.CHAT_SESSION_UPDATE
                && type != PacketType.Play.Client.CHAT_MESSAGE
                && type != PacketType.Play.Client.CHAT_COMMAND) return;
        UUID uuid = event.getUser().getUUID();
        if (uuid == null || Profiles.ownerOf(uuid) == null) return;
        event.setCancelled(true);
        if (type == PacketType.Play.Client.CHAT_SESSION_UPDATE) return;

        if (type == PacketType.Play.Client.CHAT_MESSAGE) {
            String message = new WrapperPlayClientChatMessage(event).getMessage();
            Bukkit.getScheduler().runTask(Beans.getInstance(), () -> {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) player.chat(message);
            });
        } else {
            String command = new WrapperPlayClientChatCommand(event).getCommand();
            Bukkit.getScheduler().runTask(Beans.getInstance(), () -> {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null) player.performCommand(command);
            });
        }
    }
}
