package me.mrscopes.beans.voice;

import ch.njol.skript.lang.function.Functions;
import org.bukkit.OfflinePlayer;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;

/** What scripts tell the voice chat mutes (me.mrscopes.beans.voice.VoiceMutes). */
public final class VoiceFunctions {

    private VoiceFunctions() {}

    public static void register(SkriptAddon addon) {
        // staff/punishments.sk calls it after a mute or unmute, so voice follows right away
        Functions.register(DefaultFunction.builder(addon, "voiceMuteRefresh", Boolean.class)
                .description("Reads a player's mute again for voice chat (after muting or unmuting them).")
                .parameter("player", OfflinePlayer.class)
                .build(arguments -> {
                    VoiceMutes.refresh(arguments.get("player"));
                    return true;
                }));
    }
}
