package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.DynamicFunctionReference;
import ch.njol.skript.lang.function.Function;
import ch.njol.skript.lang.function.Functions;
import ch.njol.skript.registrations.Classes;
import ch.njol.skript.util.StringMode;
import ch.njol.skript.variables.Variables;
import org.bukkit.Bukkit;

import java.util.Collections;
import java.util.Map;
import java.util.logging.Level;

/**
 * Reads and writes Skript's global variables and runs Skript functions from Java, so Java can
 * work off the same data the scripts own (and reload) instead of a copy of it.
 * Variable names are written like in a script, without the braces: "-ce::nuke::chance::*".
 */
public final class SkriptBridge {

    private SkriptBridge() {}

    public static Object get(String name) {
        return Variables.getVariable(name, null, false);
    }

    /** A list variable ("name::*") as index → value; nested lists are maps. Empty if unset. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> list(String name) {
        Object value = Variables.getVariable(name, null, false);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Collections.emptyMap();
    }

    public static void set(String name, Object value) {
        Variables.setVariable(name, value, null, false);
    }

    public static void delete(String name) {
        Variables.setVariable(name, null, null, false);
    }

    public static double number(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    /** How a script puts a value into a variable name ("%player%" is their uuid, an item type is "itemtype:..."). */
    public static String key(Object value) {
        return Classes.toString(value, StringMode.VARIABLE_NAME);
    }

    /** Runs a global Skript function by name, if it's loaded. Errors are logged, never thrown. */
    public static void call(String function, Object... arguments) {
        callValue(function, arguments);
    }

    /** Like {@link #call}, returning the function's (first) return value, or null. */
    public static Object callValue(String function, Object... arguments) {
        Function<?> found = Functions.getGlobalFunction(function);
        if (found == null) {
            Bukkit.getLogger().warning("[beans] Skript function " + function + " isn't loaded");
            return null;
        }
        Object[][] parameters = new Object[arguments.length][];
        for (int i = 0; i < arguments.length; i++) {
            parameters[i] = arguments[i] == null ? null : new Object[]{arguments[i]};
        }
        try {
            Object[] result = found.execute(parameters);
            found.resetReturnValue();
            return result == null || result.length == 0 ? null : result[0];
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.WARNING, "[beans] Skript function " + function + " failed", throwable);
            return null;
        }
    }

    /** Whether a global Skript function is loaded (scripts unload before this plugin stops) */
    public static boolean has(String function) {
        return Functions.getGlobalFunction(function) != null;
    }

    /** Like {@link #callValue}, with every value the function returned (a list), never null. */
    public static Object[] callValues(String function, Object... arguments) {
        Function<?> found = Functions.getGlobalFunction(function);
        if (found == null) return new Object[0];
        Object[][] parameters = new Object[arguments.length][];
        for (int i = 0; i < arguments.length; i++) {
            parameters[i] = arguments[i] == null ? null : new Object[]{arguments[i]};
        }
        try {
            Object[] result = found.execute(parameters);
            found.resetReturnValue();
            return result == null ? new Object[0] : result;
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.WARNING, "[beans] Skript function " + function + " failed", throwable);
            return new Object[0];
        }
    }

    /** A function's (first) value as a number, or {@code fallback}. */
    public static double callNumber(String function, double fallback, Object... arguments) {
        return number(callValue(function, arguments), fallback);
    }

    /** A function's (first) value as text, or "". */
    public static String callText(String function, Object... arguments) {
        Object value = callValue(function, arguments);
        return value == null ? "" : value instanceof String text ? text : Classes.toString(value);
    }

    /** A function's (first) value as an item, or null (an item type gives one of its items). */
    public static org.bukkit.inventory.ItemStack callItem(String function, Object... arguments) {
        Object value = callValue(function, arguments);
        if (value instanceof org.bukkit.inventory.ItemStack item) return item;
        if (value instanceof ch.njol.skript.aliases.ItemType type) return type.getRandom();
        return null;
    }

    /** Runs a function reference a script stored (like {-ce::nuke::onBreak}). Errors are logged, never thrown. */
    public static void run(Object reference, Object... arguments) {
        if (!(reference instanceof DynamicFunctionReference<?> function)) return;
        try {
            function.execute(null, arguments);
        } catch (Throwable throwable) {
            Bukkit.getLogger().log(Level.WARNING, "[beans] Skript function " + function.name() + " failed", throwable);
        }
    }
}
