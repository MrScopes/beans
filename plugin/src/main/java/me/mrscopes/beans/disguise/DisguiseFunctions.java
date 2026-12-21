package me.mrscopes.beans.disguise;

import ch.njol.skript.lang.function.Functions;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;

/** What scripts need to know about alts (me.mrscopes.beans.disguise.Disguises). */
public final class DisguiseFunctions {

    private DisguiseFunctions() {}

    public static void register(SkriptAddon addon) {
        // the real account behind an alt (none when the player isn't one): groups/permissions.sk
        // gives an alt its owner's permissions
        Functions.register(DefaultFunction.builder(addon, "disguiseOwner", OfflinePlayer.class)
                .description("The real account behind a staff alt, or nothing when the player isn't one.")
                .parameter("player", Player.class)
                .build(arguments -> Disguises.ownerOf(arguments.get("player"))));
        // whether an alt has only its own group's permissions, instead of its owner's
        Functions.register(DefaultFunction.builder(addon, "disguiseGroupOnly", Boolean.class)
                .description("Whether a staff alt is set to have only its own group's permissions.")
                .parameter("player", Player.class)
                .build(arguments -> Disguises.groupOnly(arguments.get("player"))));
    }
}
