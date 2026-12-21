package me.mrscopes.beans.skript;

import ch.njol.skript.variables.Variables;
import org.bukkit.Bukkit;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.logging.Level;

/**
 * Many single global variables read in one go: Skript's read lock is taken once, then its
 * variable map is read directly, instead of a lock, a lowercase copy and a check of the change
 * queue for every one ({@link Variables#getVariable}). For a batch like a leaderboard poll
 * (every board, everyone online) that's about ten times faster.
 * <p>
 * A value a script set from another thread that Skript hasn't applied yet (its change queue) isn't
 * seen until it is. Names must already be lowercase ({@link #name}). If Skript's internals ever
 * change, it falls back to {@link Variables#getVariable} on its own.
 * <pre>
 * FastVariables.lock();
 * try { Object money = FastVariables.get(name); } finally { FastVariables.unlock(); }
 * </pre>
 */
public final class FastVariables {
    private static final Map<String, Object> MAP;
    private static final Lock LOCK;

    static {
        Map<String, Object> map = null;
        Lock lock = null;
        try {
            Method hashMap = Variables.class.getDeclaredMethod("getVariablesHashMap");
            Method readLock = Variables.class.getDeclaredMethod("getReadLock");
            hashMap.setAccessible(true);
            readLock.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, Object> found = (Map<String, Object>) hashMap.invoke(null);
            map = found;
            lock = (Lock) readLock.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException failed) {
            Bukkit.getLogger().log(Level.WARNING, "[beans] Skript's variable map isn't reachable, reading variables the slow way", failed);
        }
        MAP = map;
        LOCK = lock;
    }

    private FastVariables() {}

    /** How Skript stores a name: lowercase when its variables are case insensitive. */
    public static String name(String name) {
        return Variables.caseInsensitiveVariables ? name.toLowerCase(Locale.ENGLISH) : name;
    }

    public static void lock() {
        if (LOCK != null) LOCK.lock();
    }

    public static void unlock() {
        if (LOCK != null) LOCK.unlock();
    }

    /** A single (not list) global variable, by its stored {@link #name}. Hold {@link #lock} around a batch. */
    public static Object get(String name) {
        if (MAP == null) return Variables.getVariable(name, null, false);
        return MAP.get(name);
    }
}
