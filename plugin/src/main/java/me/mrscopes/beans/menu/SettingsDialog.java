package me.mrscopes.beans.menu;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The /settings dialog. The settings themselves are the scripts' (settings/_settings.sk), read from
 * their variables every time it opens, so adding or changing one only takes a script reload:
 * <ul>
 * <li>{@code {-setting categories::*}}, {@code {-setting category::<category>::settings::*}} and {@code ::description}</li>
 * <li>{@code {-setting::<setting>::type}} (toggle, multi choice, number slider), {@code ::display}, {@code ::description},
 * {@code ::default}, {@code ::minimum}, {@code ::maximum}, {@code ::options::*}, {@code ::option::<option>::description}</li>
 * <li>{@code {setting::<uuid>::<setting>}}: what a player picked, unset for the default</li>
 * </ul>
 * Every change runs the scripts' {@code settingChanged(player, setting)}.
 */
public final class SettingsDialog {
    private static final String TOGGLE = "toggle", CHOICE = "multi choice", SLIDER = "number slider";

    private SettingsDialog() {}

    /** a slider as it was shown: only one that was moved is saved */
    private record Slider(String setting, String key, int minimum, int maximum, int shown) {}

    /** a category's page, or the list of them if there's none by that name */
    public static void open(Player player, String category) {
        for (String known : texts("-setting categories::*")) {
            if (known.equalsIgnoreCase(category)) {
                openCategory(player, known);
                return;
            }
        }
        openCategories(player);
    }

    private static void openCategories(Player player) {
        Dialog categories = categories(player);
        if (categories == null) player.sendMessage(Texts.parse("&cSettings aren't loaded right now, try again in a moment."));
        else player.showDialog(categories);
    }

    /** the list of them, null if the scripts have none right now */
    private static Dialog categories(Player player) {
        List<ActionButton> buttons = new ArrayList<>();
        for (String category : texts("-setting categories::*")) {
            buttons.add(button(nice(category), text("-setting category::" + category + "::description"), 150,
                    response -> open(player, category)));
        }
        if (buttons.isEmpty()) return null;
        return Dialog.create(builder -> builder.empty()
                .base(base("Settings", List.of()))
                .type(DialogType.multiAction(buttons).columns(2).build()));
    }

    private static void openCategory(Player player, String category) {
        List<String> settings = texts("-setting category::" + category + "::settings::*");
        // the buttons save every slider on the page too: all of them are needed first
        List<Slider> sliders = new ArrayList<>();
        List<DialogInput> inputs = new ArrayList<>();
        for (String setting : settings) {
            if (!SLIDER.equals(type(setting))) continue;
            int minimum = (int) number(setting, "minimum", 0);
            int maximum = (int) number(setting, "maximum", 100);
            if (maximum <= minimum) continue;
            int shown = Math.clamp(Math.round(SkriptBridge.number(current(player, setting), minimum)), minimum, maximum);
            Slider slider = new Slider(setting, setting.replaceAll("[^A-Za-z0-9_]", "_"), minimum, maximum, shown);
            sliders.add(slider);
            inputs.add(DialogInput.numberRange(slider.key(), display(setting), minimum, maximum)
                    .step(1f).initial((float) shown).width(250).build());
        }

        List<ActionButton> buttons = new ArrayList<>();
        for (String setting : settings) {
            String type = type(setting);
            if (!TOGGLE.equals(type) && !CHOICE.equals(type)) continue;
            String now = String.valueOf(current(player, setting));
            String description = TOGGLE.equals(type) ? text("-setting::" + setting + "::description")
                    : text("-setting::" + setting + "::option::" + now + "::description");
            String label = text("-setting::" + setting + "::display") + ": " + (TOGGLE.equals(type) ? nice(now) : now);
            String tooltip = description + "\n&7(Default: " + nice(text("-setting::" + setting + "::default")) + ")";
            buttons.add(button(label, tooltip, 250, response -> {
                save(player, sliders, response);
                next(player, setting);
                openCategory(player, category);
            }));
        }
        if (!sliders.isEmpty()) {
            buttons.add(button("&aSave Sliders", "Save where the sliders are now", 250, response -> {
                save(player, sliders, response);
                openCategory(player, category);
            }));
        }
        // Escape always closes the page and only then runs the exit action, so one the server has to answer shows
        // the game for a moment. a dialog that's already in the button opens right away, but tells the server
        // nothing: that's why sliders have their own button to save them
        String backTooltip = sliders.isEmpty() ? "Return to the main settings menu"
                : "Return to the main settings menu\n&7Sliders you moved aren't saved";
        Dialog categories = categories(player);
        ActionButton back = categories == null ? button("Back", backTooltip, 250, response -> openCategories(player))
                : ActionButton.builder(Texts.parse("Back")).tooltip(Texts.parse(backTooltip)).width(250)
                .action(DialogAction.staticAction(ClickEvent.showDialog(categories))).build();
        // a dialog needs at least one button besides the one Escape presses
        DialogType type = buttons.isEmpty() ? DialogType.notice(back)
                : DialogType.multiAction(buttons).columns(1).exitAction(back).build();
        player.showDialog(Dialog.create(builder -> builder.empty()
                .base(base(nice(category) + " Settings", inputs))
                .type(type)));
    }

    private static DialogBase base(String title, List<DialogInput> inputs) {
        // NONE: the next page replaces this one, with no flash of the game in between
        return DialogBase.builder(Texts.parse(title))
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.NONE)
                .inputs(inputs)
                .build();
    }

    private static ActionButton button(String label, String tooltip, int width, Consumer<DialogResponseView> run) {
        return ActionButton.builder(Texts.parse(label)).tooltip(Texts.parse(tooltip)).width(width)
                .action(DialogAction.customClick((response, audience) -> {
                    if (Bukkit.isPrimaryThread()) run.accept(response);
                    else Bukkit.getScheduler().runTask(JavaPlugin.getProvidingPlugin(SettingsDialog.class), () -> run.accept(response));
                }, ClickCallback.Options.builder().uses(1).build()))
                .build();
    }

    // ---------- changing them ----------

    /** a toggle's other option, or a choice's next one (after the last, the first) */
    private static void next(Player player, String setting) {
        List<String> options = texts("-setting::" + setting + "::options::*");
        // a reload took it away while the dialog was open
        if (options.isEmpty()) return;
        String now = String.valueOf(current(player, setting));
        int index = -1;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).equalsIgnoreCase(now)) index = i;
        }
        change(player, setting, options.get((index + 1) % options.size()));
    }

    private static void save(Player player, List<Slider> sliders, DialogResponseView response) {
        for (Slider slider : sliders) {
            Float value = response.getFloat(slider.key());
            if (value == null) continue;
            int picked = Math.clamp(Math.round(value), slider.minimum(), slider.maximum());
            if (picked != slider.shown()) change(player, slider.setting(), (long) picked);
        }
    }

    private static void change(Player player, String setting, Object value) {
        SkriptBridge.set(variable(player, setting), value);
        SkriptBridge.call("settingChanged", player, setting);
    }

    // ---------- reading them ----------

    private static String variable(Player player, String setting) {
        return "setting::" + SkriptBridge.key(player) + "::" + setting;
    }

    private static Object current(Player player, String setting) {
        Object value = SkriptBridge.get(variable(player, setting));
        return value != null ? value : SkriptBridge.get("-setting::" + setting + "::default");
    }

    private static String type(String setting) {
        return text("-setting::" + setting + "::type");
    }

    private static Component display(String setting) {
        return Texts.parse(text("-setting::" + setting + "::display"));
    }

    private static double number(String setting, String what, double fallback) {
        return SkriptBridge.number(SkriptBridge.get("-setting::" + setting + "::" + what), fallback);
    }

    private static String text(String variable) {
        Object value = SkriptBridge.get(variable);
        return value == null ? "" : value instanceof String text ? text : ch.njol.skript.registrations.Classes.toString(value);
    }

    private static List<String> texts(String list) {
        List<String> texts = new ArrayList<>();
        for (Map.Entry<String, Object> entry : SkriptBridge.list(list).entrySet()) {
            if (entry.getValue() instanceof String text) texts.add(text);
        }
        return texts;
    }

    /** "view own bars" → "View Own Bars" */
    private static String nice(String text) {
        StringBuilder out = new StringBuilder(text);
        for (int i = 0; i < out.length(); i++) {
            if (i == 0 || out.charAt(i - 1) == ' ') out.setCharAt(i, Character.toUpperCase(out.charAt(i)));
        }
        return out.toString();
    }
}
