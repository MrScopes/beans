package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import me.mrscopes.beans.menu.BeaconRolls;
import me.mrscopes.beans.menu.Menus;
import me.mrscopes.beans.menu.SettingsDialog;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.Parameter.Modifier;

/** The floating menus (me.mrscopes.beans.menu) for core/wheel.sk and beacon/summon.sk. Main thread. */
public final class MenuFunctions {

    private MenuFunctions() {}

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "settingsDialog", Boolean.class)
                .description("Opens the settings dialog: a category's page, or the list of categories without one (or with one that doesn't exist).")
                .parameter("player", Player.class)
                .parameter("category", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    SettingsDialog.open(arguments.get("player"), arguments.get("category"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "wheelOpen", Boolean.class)
                .description("Puts the spin wheel up in front of the player. False if there's no room for it.")
                .parameter("player", Player.class)
                .build(arguments -> Menus.openWheel(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "wheelClose", Boolean.class)
                .description("Takes the player's spin wheel down (a spin that's still going is paid).")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Menus.closeWheel(arguments.get("player"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "wheelIsOpen", Boolean.class)
                .description("Whether the player's spin wheel is up.")
                .parameter("player", Player.class)
                .build(arguments -> Menus.wheelOpen(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "beaconMenuOpen", Boolean.class)
                .description("Puts beacon summoning up in front of the player.")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Menus.openBeacon(arguments.get("player"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconMenuClose", Boolean.class)
                .description("Takes the player's beacon summoning down (books not handed out yet are given).")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Menus.closeBeacon(arguments.get("player"), false);
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconMenuIsOpen", Boolean.class)
                .description("Whether the player's beacon summoning is up.")
                .parameter("player", Player.class)
                .build(arguments -> Menus.beaconOpen(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "beaconMenuClick", Boolean.class)
                .description("A click on the player's beacon summoning (whatever they're aiming at).")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Menus.beaconClick(arguments.get("player"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "wheelSpin", Boolean.class)
                .description("With the wheel up: like clicking a spin button of the pool, with \"spin until out\" on or off.")
                .parameter("player", Player.class)
                .parameter("pool", String.class)
                .parameter("until out", Boolean.class)
                .build(arguments -> {
                    Menus.spinWheel(arguments.get("player"), arguments.get("pool"), arguments.get("until out"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconMenuSummon", Boolean.class)
                .description("With beacon summoning up: like clicking Summon (amount)x, with \"summon until out\" on or off.")
                .parameter("player", Player.class)
                .parameter("amount", Number.class)
                .parameter("until out", Boolean.class)
                .build(arguments -> {
                    Number amount = arguments.get("amount");
                    Menus.summonBeacons(arguments.get("player"), amount.intValue(), arguments.get("until out"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "menuState", String.class)
                .description("What the player's floating menus are doing, like \"wheel:spin beacon:menu\". Empty when none is up.")
                .parameter("player", Player.class)
                .build(arguments -> Menus.state(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "menusOddsChanged", Boolean.class)
                .description("The wheel's or beacons' odds changed (an event, a reload): the wheel asks for its odds text again and open beacon summoning redraws its odds.")
                .build(arguments -> {
                    Menus.oddsChanged();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconRollsReload", Boolean.class)
                .description("Beacon summons forget the pools, odds and books they remembered and build them again (an enchantment or the odds changed).")
                .build(arguments -> {
                    BeaconRolls.reload();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconRollsReloadOdds", Boolean.class)
                .description("Beacon summons work the odds out again (an event started or ended).")
                .build(arguments -> {
                    BeaconRolls.reloadOdds();
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "beaconRollBook", ItemStack.class)
                .description("One beacon summon of a type (\"random\", pickaxe, sword, armor, bow): the book. An ultimate is claimed for the player.")
                .parameter("type", String.class)
                .parameter("player", Player.class)
                .build(arguments -> {
                    BeaconRolls.Book book = BeaconRolls.roll(arguments.get("type"), arguments.get("player"));
                    return book == null ? null : book.item();
                }));
    }
}
