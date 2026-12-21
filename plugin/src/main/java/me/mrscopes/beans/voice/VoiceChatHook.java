package me.mrscopes.beans.voice;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import org.bukkit.plugin.Plugin;

/**
 * Our addon to Simple Voice Chat (its public API, de.maxhenkel.voicechat:voicechat-api): drops the
 * microphone audio of muted players before anyone gets it, in proximity, groups and whispers alike.
 * Only loaded when the voice chat plugin is installed (it references the API's classes).
 */
final class VoiceChatHook implements VoicechatPlugin {

    private VoiceChatHook() {}

    static void register(Plugin owner) {
        BukkitVoicechatService service = owner.getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            owner.getLogger().warning("Simple Voice Chat is installed but has no API service: no voice chat mutes");
            return;
        }
        service.registerPlugin(new VoiceChatHook());
        owner.getLogger().info("Voice chat mutes are on");
    }

    @Override
    public String getPluginId() {
        return "beans";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophone);
    }

    // the voice chat's network thread, for every packet someone speaks
    private void onMicrophone(MicrophonePacketEvent event) {
        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null) return;
        var speaker = sender.getPlayer().getUuid();
        if (!VoiceMutes.muted(speaker)) return;
        event.cancel();
        VoiceMutes.notice(speaker);
    }
}
