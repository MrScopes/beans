package me.mrscopes.beans.trade;

import ch.njol.skript.lang.function.Functions;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.FunctionArguments;
import org.skriptlang.skript.common.function.Parameter.Modifier;

/** What core/trade.sk uses of {@link Trades}. All of it on the main thread. */
public final class TradeFunctions {

    private TradeFunctions() {}

    private static DefaultFunction.Builder<Boolean> action(SkriptAddon addon, String name, String description) {
        return DefaultFunction.builder(addon, name, Boolean.class).description(description).parameter("player", Player.class);
    }

    private static Player player(FunctionArguments arguments) {
        return arguments.get("player");
    }

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "tradeId", String.class)
                .description("The trade a player is in, nothing if they aren't in one.")
                .parameter("player", Player.class)
                .build(arguments -> Trades.id(player(arguments))));
        Functions.register(action(addon, "tradeStart", "Starts a trade between two players and shows it to both. False if either is already in one.")
                .parameter("other", Player.class)
                .build(arguments -> Trades.start(player(arguments), arguments.get("other"))));
        Functions.register(action(addon, "tradeOpen", "Shows a player their trade again. id: only if it's still that one.")
                .parameter("id", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Trades.open(player(arguments), arguments.get("id"));
                    return true;
                }));
        Functions.register(action(addon, "tradeCancel", "Cancels a player's trade: everything offered goes back.")
                .parameter("reason", String.class)
                .build(arguments -> {
                    Trades.cancel(player(arguments), arguments.get("reason"));
                    return true;
                }));
        Functions.register(action(addon, "tradeSetAmount", "The money or beacons a player typed into the dialog, nothing if it isn't a number. Checked, then the trade (or the dialog with what's wrong) opens again.")
                .parameter("id", String.class)
                .parameter("currency", String.class)
                .parameter("amount", Number.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Trades.amount(player(arguments), arguments.get("id"), arguments.get("currency"), arguments.get("amount"));
                    return true;
                }));
        Functions.register(action(addon, "tradeOfferSlot", "Offers what's in a slot (0-35) of a player's inventory, like clicking it.")
                .parameter("slot", Number.class)
                .build(arguments -> Trades.offerSlot(player(arguments), arguments.<Number>get("slot").intValue())));
        Functions.register(action(addon, "tradeToggleReady", "Like clicking the ready button.")
                .build(arguments -> {
                    Trades.toggleReady(player(arguments));
                    return true;
                }));
        Functions.register(action(addon, "tradeReady", "Whether a player accepted the trade as it is.")
                .build(arguments -> Trades.ready(player(arguments))));
        Functions.register(DefaultFunction.builder(addon, "tradeQuietFor", Number.class)
                .description("Seconds since an offer in a player's trade changed.")
                .parameter("player", Player.class)
                .build(arguments -> Trades.quietFor(player(arguments)) / 1000.0));
    }
}
