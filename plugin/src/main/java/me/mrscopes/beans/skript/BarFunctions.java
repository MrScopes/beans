package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import ch.njol.skript.util.Date;
import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.bars.Bars;
import me.mrscopes.beans.bars.Effects;
import org.bukkit.entity.Entity;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.Parameter.Modifier;

import java.util.function.Consumer;

/** The bars over entities and their custom effects (me.mrscopes.beans.bars), for healthbar/ and the enchants. */
public final class BarFunctions {

    private BarFunctions() {}

    public static void register(SkriptAddon addon) {
        // ---------- effects ----------

        Functions.register(DefaultFunction.builder(addon, "registerEffect", Boolean.class)
                .description("Gives a custom effect its icon on the effects bar (any formatted text). In on load.")
                .parameter("effect", String.class)
                .parameter("icon", String.class)
                .build(arguments -> {
                    SkriptBridge.set("-effect::" + arguments.get("effect") + "::display", arguments.get("icon"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "effectApply", Boolean.class)
                .description("Starts a timed effect without asking the victim's enchants. Use customEffect (healthbar/effects.sk).")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .parameter("duration", Timespan.class)
                .parameter("add", Boolean.class)
                .parameter("since", Date.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    String effect = arguments.get("effect");
                    Timespan duration = arguments.get("duration");
                    boolean add = arguments.get("add");
                    Date since = arguments.get("since");
                    Bars.main(() -> {
                        Effects.apply(entity, effect, duration.getAs(Timespan.TimePeriod.MILLISECOND), add, since == null ? null : since.getTime());
                        Bars.redrawEffects(entity);
                    });
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "customEffectLeft", Timespan.class)
                .description("How long a timed custom effect has left, 0 seconds if it isn't on.")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    long left = Effects.left(entity.getUniqueId(), arguments.get("effect"));
                    return left == Long.MAX_VALUE ? Timespan.infinite() : new Timespan(Timespan.TimePeriod.MILLISECOND, left);
                }));

        Functions.register(DefaultFunction.builder(addon, "hasCustomEffect", Boolean.class)
                .description("Whether a timed custom effect is on.")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    return Effects.left(entity.getUniqueId(), arguments.get("effect")) > 0;
                }));

        Functions.register(DefaultFunction.builder(addon, "customEffectClear", Boolean.class)
                .description("Takes a custom effect off early: its time, stacks and icon.")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Effects.clear(entity, arguments.get("effect"));
                    Bars.main(() -> Bars.redrawEffects(entity));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "setEffectStacks", Boolean.class)
                .description("An effect's stack count on the bar, 0 takes it off. They stay until they're set again, or until the effect's time is up if it's timed too.")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .parameter("stacks", Number.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Number stacks = arguments.get("stacks");
                    Effects.stacks(entity, arguments.get("effect"), stacks == null ? 0 : stacks.intValue());
                    Bars.main(() -> Bars.redrawEffects(entity));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "setEffectIcon", Boolean.class)
                .description("Another icon for an effect on just this entity, until the effect ends. Without one: its usual icon again.")
                .parameter("entity", Entity.class)
                .parameter("effect", String.class)
                .parameter("icon", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Effects.icon(entity, arguments.get("effect"), arguments.get("icon"));
                    Bars.main(() -> Bars.redrawEffects(entity));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "clearEffects", Boolean.class)
                .description("Takes every custom effect off an entity (not potion effects).")
                .parameter("entity", Entity.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Effects.clearAll(entity);
                    Bars.main(() -> Bars.redrawEffects(entity));
                    return true;
                }));

        // ---------- bars ----------

        bar(addon, "updateEffectsBar", "Draws the entity's effects bar again.", Bars::redrawEffects);
        bar(addon, "updateHealthbar", "Draws the entity's health bar again (it follows its health by itself).", Bars::redrawHealth);
        bar(addon, "updateNametag", "Writes the entity's nametag again.", Bars::redrawNametag);
        bar(addon, "bar", "Makes the entity's nametag and bars (again).", Bars::create);
        bar(addon, "deleteBar", "Removes the entity's nametag and bars.", Bars::remove);
        bar(addon, "barOwnView", "The player's \"view own bars\" setting changed.", Bars::ownView);
        bar(addon, "barSpawnChanged", "The entity went in or out of spawn.", Bars::spawnChanged);

        Functions.register(DefaultFunction.builder(addon, "hasHealthbar", Boolean.class)
                .description("Whether the entity's health bar is up (it isn't in spawn).")
                .parameter("entity", Entity.class)
                .build(arguments -> Bars.shown(arguments.get("entity"))));

        Functions.register(DefaultFunction.builder(addon, "resetBars", Boolean.class)
                .description("Goes over every entity's bars, after the scripts loaded.")
                .build(arguments -> {
                    Bars.main(Bars::reset);
                    return true;
                }));
    }

    private static void bar(SkriptAddon addon, String name, String description, Consumer<Entity> run) {
        Functions.register(DefaultFunction.builder(addon, name, Boolean.class)
                .description(description)
                .parameter("entity", Entity.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Bars.main(() -> run.accept(entity));
                    return true;
                }));
    }
}
