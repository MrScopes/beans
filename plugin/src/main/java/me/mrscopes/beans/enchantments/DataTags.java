package me.mrscopes.beans.enchantments;

import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.skriptlang.skript.bukkit.pdc.PDCSerializer;
import org.skriptlang.skript.bukkit.pdc.SkriptDataType;

/**
 * Skript's {@code data tag "name" of item}, from Java: same keys (minecraft:name) and the same
 * value types, so the scripts keep reading what Java writes and the other way round.
 */
public final class DataTags {
    private DataTags() {}

    private static final PersistentDataType<?, ?>[] PLAIN = {
            PersistentDataType.STRING, PersistentDataType.LONG, PersistentDataType.INTEGER,
            PersistentDataType.DOUBLE, PersistentDataType.FLOAT, PersistentDataType.SHORT,
            PersistentDataType.BYTE,
    };

    public static NamespacedKey key(String name) {
        NamespacedKey key = NamespacedKey.fromString(name);
        return key != null ? key : NamespacedKey.minecraft(name);
    }

    /** the value, or null */
    public static Object get(PersistentDataContainerView data, String name) {
        NamespacedKey key = key(name);
        if (!data.has(key)) return null;
        for (PersistentDataType<?, ?> type : PLAIN) {
            if (data.has(key, type)) return data.get(key, type);
        }
        if (data.has(key, PersistentDataType.TAG_CONTAINER)) {
            PersistentDataContainer container = data.get(key, PersistentDataType.TAG_CONTAINER);
            try {
                return PDCSerializer.deserialize(container, data.getAdapterContext());
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    public static Object get(ItemStack item, String name) {
        if (item == null || item.isEmpty()) return null;
        return get(item.getPersistentDataContainer(), name);
    }

    public static String text(ItemStack item, String name) {
        Object value = get(item, name);
        return value == null ? null : value instanceof String text ? text : String.valueOf(value);
    }

    public static Long number(ItemStack item, String name) {
        Object value = get(item, name);
        return value instanceof Number number ? number.longValue() : null;
    }

    public static boolean has(ItemStack item, String name) {
        return item != null && !item.isEmpty() && item.getPersistentDataContainer().has(key(name));
    }

    /** writes it the way Skript would (null removes it) */
    public static void set(PersistentDataContainer data, String name, Object value) {
        NamespacedKey key = key(name);
        if (value == null) data.remove(key);
        else if (value instanceof String text) data.set(key, PersistentDataType.STRING, text);
        else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)
            data.set(key, PersistentDataType.LONG, ((Number) value).longValue());
        else if (value instanceof Number number) data.set(key, PersistentDataType.DOUBLE, number.doubleValue());
        else if (value instanceof Boolean bool) data.set(key, PersistentDataType.BOOLEAN, bool);
        else data.set(key, SkriptDataType.get(), value);
    }

    public static void set(ItemStack item, String name, Object value) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        set(meta.getPersistentDataContainer(), name, value);
        item.setItemMeta(meta);
    }
}
