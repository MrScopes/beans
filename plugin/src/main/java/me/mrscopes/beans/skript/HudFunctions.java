package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.bars.Bars;
import me.mrscopes.beans.hud.EnchantHud;
import org.bukkit.entity.Player;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.Parameter;

/** The enchant hud (me.mrscopes.beans.hud), for enchantments/hud.sk. */
public final class HudFunctions {

    private HudFunctions() {}

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "enchantHudRefresh", Boolean.class)
                .description("Asks for a player's enchant hud lines again right away, when something on them changed.")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Player player = arguments.get("player");
                    Bars.main(() -> EnchantHud.refresh(player));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "enchantHudNote", Boolean.class)
                .description("Shows something that just happened on an enchantment's line of someone's enchant hud, for a moment.",
                        "With an ability's id it goes on the ability's line. Not on their hud: it gets its own line. Hud off: nothing.")
                .parameter("player", Player.class)
                .parameter("enchantment", String.class)
                .parameter("text", String.class)
                .parameter("duration", Timespan.class, Parameter.Modifier.OPTIONAL)
                .build(arguments -> {
                    Player player = arguments.get("player");
                    String enchantment = arguments.get("enchantment");
                    String text = arguments.get("text");
                    Timespan duration = arguments.get("duration");
                    long millis = duration == null ? 2000 : duration.getAs(Timespan.TimePeriod.MILLISECOND);
                    Bars.main(() -> EnchantHud.note(player, enchantment, text, millis));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "enchantHudReset", Boolean.class)
                .description("Makes everyone's enchant hud again, after its script reloads.")
                .build(arguments -> {
                    Bars.main(EnchantHud::reset);
                    return true;
                }));
    }
}
