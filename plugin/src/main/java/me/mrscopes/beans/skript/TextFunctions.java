package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.bukkit.text.TextComponentParser;
import org.skriptlang.skript.common.function.DefaultFunction;

/**
 * Chat with an item in it that shows the item on hover. Skript's own formatting (what
 * {@code send formatted} does: & codes and MiniMessage tags alike) can't carry an item hover, and
 * SkBee's components don't read MiniMessage, so mixing the two loses one or the other. This
 * formats the message the way Skript does, then puts the item where {@code [item]} is.
 */
public final class TextFunctions {

    private TextFunctions() {}

    public static void register(SkriptAddon addon) {
        // sendItemMessage(all players, "&3Item: &f[item]", {auction::item})
        Functions.register(DefaultFunction.builder(addon, "sendItemMessage", Boolean.class)
                .description("Sends a message formatted like Skript's 'formatted' text, with [item] shown as the item's name and the item on hover.")
                .parameter("players", Player[].class)
                .parameter("message", String.class)
                .parameter("item", ItemStack.class)
                .build(arguments -> {
                    Component message = withItem(arguments.get("message"), arguments.get("item"));
                    Player[] players = arguments.get("players");
                    for (Player player : players) player.sendMessage(message);
                    return true;
                }));
    }

    static Component withItem(String message, ItemStack item) {
        Component text = TextComponentParser.instance().parse(message);
        if (item == null || item.getType().isAir()) return text;
        Component name = item.effectiveName();
        if (item.getAmount() > 1) name = Component.text(item.getAmount() + "x ").append(name);
        Component shown = Component.text("[", NamedTextColor.WHITE)
                .append(name)
                .append(Component.text("]", NamedTextColor.WHITE))
                .hoverEvent(item.asHoverEvent());
        return text.replaceText(TextReplacementConfig.builder().matchLiteral("[item]").replacement(shown).build());
    }
}
