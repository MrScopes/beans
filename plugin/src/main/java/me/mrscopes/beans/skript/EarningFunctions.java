package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import me.mrscopes.beans.sidebar.Levels;
import org.bukkit.OfflinePlayer;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.Parameter.Modifier;

/** Earnings and levels (me.mrscopes.beans.sidebar), for the scripts. */
public final class EarningFunctions {

    private EarningFunctions() {}

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "addEarnings", Boolean.class)
                .description("Pays a player: blocks mined, money, dust and level progress. Fine to run async: it's added on the main thread, so nothing gets lost.")
                .parameter("player", OfflinePlayer.class)
                .parameter("blocks", Number.class, Modifier.OPTIONAL)
                .parameter("money", Number.class, Modifier.OPTIONAL)
                .parameter("dust", Number.class, Modifier.OPTIONAL)
                .parameter("progress", Number.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Levels.earn(arguments.<OfflinePlayer>get("player").getUniqueId(), number(arguments.get("blocks")), number(arguments.get("money")),
                            number(arguments.get("dust")), number(arguments.get("progress")));
                    return true;
                }));
    }

    private static double number(Object value) {
        return SkriptBridge.number(value, 0);
    }
}
