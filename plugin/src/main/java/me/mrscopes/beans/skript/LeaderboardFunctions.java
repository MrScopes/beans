package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import me.mrscopes.beans.leaderboard.Leaderboards;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;

/** The leaderboards (me.mrscopes.beans.leaderboard) for leaderboard/leaderboards.sk and anything that asks for a rank. */
public final class LeaderboardFunctions {

    private LeaderboardFunctions() {}

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "leaderboardsLoad", Boolean.class)
                .description("Reads the boards defined in {-leaderboard::*} and starts ranking and showing them.")
                .build(arguments -> {
                    Leaderboards.load();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "leaderboardsUnload", Boolean.class)
                .description("Takes the leaderboard holograms and strips down.")
                .build(arguments -> {
                    Leaderboards.unload();
                    return true;
                }));

        // leaderboardRankOf("clans", "%{_id}%"): 1 for the top, none when they aren't on it. any thread
        Functions.register(DefaultFunction.builder(addon, "leaderboardRankOf", Long.class)
                .description("Where a key (a uuid, a clan id) ranks on a board, or none.")
                .parameter("board", String.class)
                .parameter("key", String.class)
                .build(arguments -> {
                    Integer rank = Leaderboards.rankOf(arguments.get("board"), arguments.get("key"));
                    return rank == null ? null : rank.longValue();
                }));

        // leaderboardKeyAt("money", 1): the key ranked there, or none. any thread
        Functions.register(DefaultFunction.builder(addon, "leaderboardKeyAt", String.class)
                .description("The key (a uuid, a clan id) at a rank of a board, or none.")
                .parameter("board", String.class)
                .parameter("rank", Number.class)
                .build(arguments -> {
                    Number rank = arguments.get("rank");
                    return Leaderboards.keyAt(arguments.get("board"), rank.intValue());
                }));

        Functions.register(DefaultFunction.builder(addon, "leaderboardView", Boolean.class)
                .description("Whether the player sees their own strip under each card (they're in spawn). Main thread.")
                .parameter("player", Player.class)
                .parameter("viewing", Boolean.class)
                .build(arguments -> {
                    Leaderboards.view(arguments.get("player"), arguments.get("viewing"));
                    return true;
                }));

        // leaderboardStats(true): what the leaderboards have cost since the last reset
        Functions.register(DefaultFunction.builder(addon, "leaderboardStats", String.class)
                .description("What the leaderboards have cost: main thread per tick, and sorting. Resets the counts when told to.")
                .parameter("reset", Boolean.class)
                .build(arguments -> Leaderboards.stats(arguments.get("reset"))));

        Functions.register(DefaultFunction.builder(addon, "leaderboardRefreshName", Boolean.class)
                .description("Their name on the boards is drawn again (their rank or tier changed).")
                .parameter("player", OfflinePlayer.class)
                .build(arguments -> {
                    Leaderboards.refreshName(arguments.get("player"));
                    return true;
                }));
    }
}
