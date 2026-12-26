package me.mrscopes.beans.casino;

import ch.njol.skript.lang.function.Functions;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;

/** The casino (me.mrscopes.beans.casino) for the scripts in scripts/casino. Main thread. */
public final class CasinoFunctions {

    private CasinoFunctions() {}

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "slotsOpen", Boolean.class)
                .description("/slots: the machine in spawn, the menu anywhere else. bet: a custom bet (0 for none).")
                .parameter("player", Player.class)
                .parameter("bet", Number.class)
                .build(arguments -> {
                    Number bet = arguments.get("bet");
                    Slots.open(arguments.get("player"), bet == null ? 0 : bet.doubleValue());
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "minesweeperOpen", Boolean.class)
                .description("/minesweeper: the board in front of them, wherever they are. bet: a custom bet (0 for none).")
                .parameter("player", Player.class)
                .parameter("bet", Number.class)
                .build(arguments -> {
                    Number bet = arguments.get("bet");
                    Minesweeper.open(arguments.get("player"), bet == null ? 0 : bet.doubleValue());
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "slotsAuto", Boolean.class)
                .description("With slots open: like clicking auto spin (turns it on and spins, or off).")
                .parameter("player", Player.class)
                .build(arguments -> Slots.toggleAuto(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "blackjackCommand", Boolean.class)
                .description("/blackjack [bet]: input is what they typed (\"\" for nothing).")
                .parameter("player", Player.class)
                .parameter("input", String.class)
                .build(arguments -> {
                    Blackjack.command(arguments.get("player"), arguments.get("input"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "rouletteOpen", Boolean.class)
                .description("/roulette: the table in spawn, the board anywhere else.")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Roulette.open(arguments.get("player"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "coinflipCommand", Boolean.class)
                .description("/coinflip [amount | cancel | help]: input is what they typed (\"\" for nothing).")
                .parameter("player", Player.class)
                .parameter("input", String.class)
                .build(arguments -> {
                    Coinflip.command(arguments.get("player"), arguments.get("input"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "coinflipPayout", Boolean.class)
                .description("Pays a decided coinflip ({coinflip pending::<id>::*}) once.")
                .parameter("id", String.class)
                .build(arguments -> {
                    Coinflip.payout(arguments.get("id"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "coinflipRefresh", Boolean.class)
                .description("Open coinflip menus are filled again.")
                .build(arguments -> {
                    Coinflip.refreshAll();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "casinoCloseAll", Boolean.class)
                .description("Every casino game ends (spins and hands in progress refunded) and comes down. For on unload.")
                .build(arguments -> {
                    Casino.closeAll();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "casinoResetGames", Boolean.class)
                .description("Ends the player's casino games the way logging off does (reset() in core.sk).")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Casino.reset(arguments.get("player"));
                    return true;
                }));
    }
}
