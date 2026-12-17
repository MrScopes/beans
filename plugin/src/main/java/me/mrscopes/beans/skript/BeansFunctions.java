package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import me.mrscopes.beans.enchantments.EnchantSounds;
import me.mrscopes.beans.mine.MiningRewards;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.FunctionArguments;
import org.skriptlang.skript.common.function.Parameter.Modifier;

/**
 * Skript functions written in Java, for calls that run on every mined block. Scripts call them like
 * their own functions, without skript-reflect's per-call lookup (~30 µs a call).
 */
public final class BeansFunctions {

    private BeansFunctions() {}

    public static void register(SkriptAddon addon) {
        // playEnchantmentSound(type, sound, volume, pitch, at, players, [origin player]): see EnchantSounds
        Functions.register(DefaultFunction.builder(addon, "playEnchantmentSound", Boolean.class)
                .description("Plays an enchant's sound to whoever of the players is close enough and hasn't turned it off.")
                .parameter("type", String.class)
                .parameter("sound", String.class)
                .parameter("volume", Number.class)
                .parameter("pitch", Number.class)
                .parameter("at", Location.class)
                .parameter("players", Player[].class)
                .parameter("origin player", Player.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    EnchantSounds.playFrom(arguments.get("type"), arguments.get("sound"),
                            number(arguments, "volume"), number(arguments, "pitch"), arguments.get("at"),
                            arguments.get("origin player"), players(arguments.get("players")));
                    return true;
                }));

        // miningAddBoost(player, money, dust): paid with the next mining payout, multipliers applied there
        Functions.register(DefaultFunction.builder(addon, "miningAddBoost", Boolean.class)
                .description("Money and dust from an enchant like money boost, paid with the next mining payout.")
                .parameter("player", Player.class)
                .parameter("money", Number.class)
                .parameter("dust", Number.class)
                .build(arguments -> {
                    MiningRewards.addBoost(arguments.get("player"), number(arguments, "money"), number(arguments, "dust"));
                    return true;
                }));

        // miningAddCompensation(player, blocks, money, dust): an area enchant paid as compensation
        Functions.register(DefaultFunction.builder(addon, "miningAddCompensation", Boolean.class)
                .description("An area enchant paid as compensation, paid with the next mining payout.")
                .parameter("player", Player.class)
                .parameter("blocks", Number.class)
                .parameter("money", Number.class)
                .parameter("dust", Number.class)
                .build(arguments -> {
                    MiningRewards.addCompensation(arguments.get("player"), Math.round(number(arguments, "blocks")),
                            number(arguments, "money"), number(arguments, "dust"));
                    return true;
                }));
    }

    private static double number(FunctionArguments arguments, String name) {
        Object value = arguments.get(name);
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static Player[] players(Object value) {
        if (value instanceof Player[] players) return players;
        if (value instanceof Object[] objects) {
            Player[] players = new Player[objects.length];
            for (int i = 0; i < objects.length; i++) {
                if (objects[i] instanceof Player player) players[i] = player;
            }
            return players;
        }
        return value instanceof Player player ? new Player[]{player} : new Player[0];
    }
}
