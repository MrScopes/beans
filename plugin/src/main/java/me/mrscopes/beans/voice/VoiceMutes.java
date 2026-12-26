package me.mrscopes.beans.voice;

import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps muted players (staff/punishments.sk, {voice mute::<uuid>::*}) out of Simple Voice Chat.
 *
 * Voice runs on its own threads, many packets a second per speaker, and Skript can only be asked on
 * the main thread. So this keeps a copy of who is muted and until when: read on join, and again
 * when a script mutes or unmutes someone (voiceMuteRefresh). A mute that runs out ends here on its
 * own, by its end time, with no polling.
 *
 * The voice chat plugin itself is optional: without it {@link VoiceChatHook} is never loaded.
 */
public final class VoiceMutes implements Listener {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    /** the full mute message (reason, time left, staff): when they start talking, at most this often */
    private static final long MESSAGE_MILLIS = 30_000;
    /** quiet for this long and their next words count as starting to talk again */
    private static final long BURST_GAP_MILLIS = 3_000;
    /** while they keep talking: a short action bar line this often */
    private static final long ACTION_BAR_MILLIS = 2_000;

    /** uuid -> when their mute ends (unix millis), or -1 for never. Absent: not muted */
    private static final Map<UUID, Long> MUTE_ENDS = new ConcurrentHashMap<>();
    /** uuid -> when they were last sent the full mute message */
    private static final Map<UUID, Long> MESSAGED = new ConcurrentHashMap<>();
    /** uuid -> when they were last shown the action bar */
    private static final Map<UUID, Long> BARRED = new ConcurrentHashMap<>();
    /** uuid -> their last blocked voice packet */
    private static final Map<UUID, Long> SPOKE = new ConcurrentHashMap<>();
    private static Plugin plugin;

    private VoiceMutes() {}

    public static void enable(Plugin owner) {
        if (!Bukkit.getPluginManager().isPluginEnabled("voicechat")) {
            owner.getLogger().info("Simple Voice Chat isn't installed: no voice chat mutes");
            return;
        }
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new VoiceMutes(), owner);
        VoiceChatHook.register(owner);
        // anyone already online (a plugin reload), once the scripts are loaded
        Bukkit.getScheduler().runTask(owner, () -> Bukkit.getOnlinePlayers().forEach(VoiceMutes::refresh));
    }

    /** Reads someone's mute from the scripts again. Main thread. */
    public static void refresh(OfflinePlayer player) {
        if (plugin == null || !SkriptBridge.has("voiceMuteEnd")) return;
        double end = SkriptBridge.callNumber("voiceMuteEnd", 0, player);
        if (end == 0) MUTE_ENDS.remove(player.getUniqueId());
        else MUTE_ENDS.put(player.getUniqueId(), end < 0 ? -1L : (long) end);
    }

    /** Whether someone's voice is blocked. Any thread. */
    static boolean muted(UUID player) {
        Long end = MUTE_ENDS.get(player);
        if (end == null) return false;
        if (end == -1L || end > System.currentTimeMillis()) return true;
        MUTE_ENDS.remove(player, end);
        return false;
    }

    /**
     * Tells a muted speaker nobody hears them. Starting to talk gets the same message chat gives
     * (reason, time left, who muted them: staff/punishments.sk voiceMutedNotice), at most every
     * {@link #MESSAGE_MILLIS}; talking on keeps a short line in their action bar. Any thread.
     */
    static void notice(UUID player) {
        long now = System.currentTimeMillis();
        Long spoke = SPOKE.put(player, now);
        boolean started = spoke == null || now - spoke > BURST_GAP_MILLIS;
        Long messaged = MESSAGED.get(player);
        if (started && (messaged == null || now - messaged > MESSAGE_MILLIS)) {
            MESSAGED.put(player, now);
            BARRED.put(player, now);
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player online = Bukkit.getPlayer(player);
                if (online != null) SkriptBridge.call("voiceMutedNotice", online);
            });
            return;
        }
        Long barred = BARRED.get(player);
        if (barred != null && now - barred < ACTION_BAR_MILLIS) return;
        BARRED.put(player, now);
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player online = Bukkit.getPlayer(player);
            if (online != null) online.sendActionBar(LEGACY.deserialize("&6You're muted &8- &7nobody can hear your voice"));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        MUTE_ENDS.remove(event.getPlayer().getUniqueId());
        MESSAGED.remove(event.getPlayer().getUniqueId());
        BARRED.remove(event.getPlayer().getUniqueId());
        SPOKE.remove(event.getPlayer().getUniqueId());
    }
}
