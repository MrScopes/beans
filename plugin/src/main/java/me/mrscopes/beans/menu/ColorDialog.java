package me.mrscopes.beans.menu;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Picking any color: sliders and a box to type one in, with a swatch and the item wearing it on top.
 * The client only sends what's in the inputs when a button is pressed, so the swatch follows the
 * Preview button, not the sliders.
 */
final class ColorDialog {
    private static final int SWATCH_WIDTH = 18, SWATCH_ROWS = 4;

    private final Player player;
    /** what it's for: shown wearing the color */
    private final ItemStack item;
    /** false once the menu behind it is gone: its buttons do nothing then */
    private final BooleanSupplier alive;
    private final Consumer<Color> apply;
    /** ran when it's closed, picked or not */
    private final Runnable closed;

    ColorDialog(Player player, ItemStack item, BooleanSupplier alive, Consumer<Color> apply, Runnable closed) {
        this.player = player;
        this.item = item.clone();
        this.alive = alive;
        this.apply = apply;
        this.closed = closed;
    }

    /** problem: a line in red under the swatch, null for none */
    void show(Color color, String problem) {
        ItemStack worn = item.clone();
        worn.editMeta(LeatherArmorMeta.class, meta -> meta.setColor(color));
        String hex = hex(color);

        // its own root: under the swatch it would get the swatch's shadow
        Component about = Component.empty().shadowColor(ShadowColor.none())
                // a line between: the swatch's last row hangs into the one under it
                .append(swatch(color)).append(Component.text("\n\n"))
                .append(Component.text(hex, TextColor.color(color.asRGB())))
                .append(Texts.parse(" &8(&7" + color.getRed() + ", " + color.getGreen() + ", " + color.getBlue() + "&8)"));
        if (problem != null) about = about.append(Component.newline()).append(Texts.parse("&c" + problem));

        List<DialogBody> body = List.of(
                DialogBody.item(worn).showTooltip(false).showDecorations(false).build(),
                DialogBody.plainMessage(about, 260));
        List<DialogInput> inputs = List.of(
                slider("red", "&cRed", color.getRed()),
                slider("green", "&aGreen", color.getGreen()),
                slider("blue", "&9Blue", color.getBlue()),
                DialogInput.text("typed", Texts.parse("&fOr type one &7(#00FF00, 0,255,0 or green)"))
                        .initial(hex).maxLength(20).width(220).build());
        List<ActionButton> buttons = List.of(
                button("&ePreview", "&7See it before you put it on", response -> {
                    Color picked = read(response, color);
                    if (picked == null) show(color, "That isn't a color!");
                    else show(picked, null);
                }),
                button("&aApply", "&7Dye it this color", response -> {
                    Color picked = read(response, color);
                    if (picked == null) {
                        show(color, "That isn't a color!");
                        return;
                    }
                    close();
                    apply.accept(picked);
                }));
        // NONE: Preview swaps it for the new one with no flash of the game in between
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Texts.parse("&d&lCustom Color"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .body(body)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons).columns(2)
                        .exitAction(button("&f« Back", "&7Keep the color it has", response -> close()))
                        .build())));
    }

    private void close() {
        closed.run();
        player.closeDialog();
    }

    private ActionButton button(String label, String tooltip, Consumer<DialogResponseView> run) {
        return ActionButton.builder(Texts.parse(label)).tooltip(Texts.parse(tooltip)).width(110)
                .action(DialogAction.customClick((response, audience) -> {
                    Runnable pressed = () -> {
                        if (alive.getAsBoolean()) run.accept(response);
                        else player.closeDialog();
                    };
                    if (Bukkit.isPrimaryThread()) pressed.run();
                    else Bukkit.getScheduler().runTask(JavaPlugin.getProvidingPlugin(ColorDialog.class), pressed);
                }, ClickCallback.Options.builder().uses(1).build()))
                .build();
    }

    private static DialogInput slider(String key, String label, int value) {
        return DialogInput.numberRange(key, Texts.parse(label), 0, 255).step(1f).initial((float) value).width(220).build();
    }

    /** a solid block of the color: a shadow of the same color fills the gaps between the letters, the underline the corners it misses */
    private static Component swatch(Color color) {
        String row = "█".repeat(SWATCH_WIDTH);
        return Component.text((row + "\n").repeat(SWATCH_ROWS - 1) + row, TextColor.color(color.asRGB()), TextDecoration.UNDERLINED)
                .shadowColor(ShadowColor.shadowColor(color.getRed(), color.getGreen(), color.getBlue(), 255));
    }

    /** what they picked: the box if they changed it from {@code shown}, else the sliders. null if the box isn't a color */
    private static Color read(DialogResponseView response, Color shown) {
        String typed = response.getText("typed");
        if (typed != null && !typed.isBlank() && !typed.trim().equalsIgnoreCase(hex(shown))) return parse(typed);
        return Color.fromRGB(channel(response, "red", shown.getRed()), channel(response, "green", shown.getGreen()),
                channel(response, "blue", shown.getBlue()));
    }

    private static int channel(DialogResponseView response, String key, int otherwise) {
        Float value = response.getFloat(key);
        return value == null ? otherwise : Math.clamp(Math.round(value), 0, 255);
    }

    /** "#00ff00", "00ff00", "0,255,0", "0 255 0" or a dye's name. null if it's none of them */
    static Color parse(String text) {
        String clean = text.trim().toLowerCase(java.util.Locale.ROOT);
        if (clean.matches("#?[0-9a-f]{6}")) return Color.fromRGB(Integer.parseInt(clean.replace("#", ""), 16));
        if (clean.matches("\\d{1,3}(\\s*,\\s*|\\s+)\\d{1,3}(\\s*,\\s*|\\s+)\\d{1,3}")) {
            String[] parts = clean.split("[\\s,]+");
            int red = Integer.parseInt(parts[0]), green = Integer.parseInt(parts[1]), blue = Integer.parseInt(parts[2]);
            return red > 255 || green > 255 || blue > 255 ? null : Color.fromRGB(red, green, blue);
        }
        String name = clean.replaceAll("[\\s_]+", "_").replace("grey", "gray");
        for (DyeColor dye : DyeColor.values()) {
            if (dye.name().equalsIgnoreCase(name)) return dye.getColor();
        }
        return null;
    }

    static String hex(Color color) {
        return String.format("#%06X", color.asRGB());
    }
}
