package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.Beans;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The lore of enchanted items and books, rebuilt to match their enchants as they are now. The texts are the
 * scripts' (getDescription, enchantmentDisplay, ultimateLore) and are kept until an enchant script reloads, so
 * most rebuilds don't run any script.
 * <p>
 * Works on copies and off the main thread too, except for what may only happen on it: a new ascended number, and
 * dropping an enchant that no longer exists (while scripts reload they're all missing for a moment). Those come
 * back as {@link Rebuilt#later}.
 */
public final class ItemLore {

    private ItemLore() {}

    /** ends every line made here, so they're told apart from an item's own lore */
    private static final String MARK = "§";
    /** without a player to ask: this many enchants or more leave the descriptions out */
    private static final int SHORT = 10;

    /** an ultimate that went back to the pool, taken off an item. token: null from before it was an ultimate */
    record Faded(String enchantment, long level, String token) {
        void tell(Player player) {
            SkriptBridge.call("ultimateFadeNotice", player, enchantment, level, token);
        }
    }

    /** item: the new one (air if it goes away), null if nothing changed. later: ask again on the main thread */
    record Rebuilt(ItemStack item, List<Faded> faded, boolean later) {
        static final Rebuilt SAME = new Rebuilt(null, List.of(), false), LATER = new Rebuilt(null, List.of(), true);
    }

    // ---------- texts ----------

    private static volatile Map<String, Component> texts = new ConcurrentHashMap<>();

    /** the enchants or how they're described changed */
    public static void reset() {
        texts = new ConcurrentHashMap<>();
    }

    /** what the scripts wrote. nothing means they aren't loaded right now: whatever was being made stays as it was */
    private static String written(String text) {
        if (text.isEmpty()) throw new NotLoaded();
        return text;
    }

    private static final class NotLoaded extends IllegalStateException {
        NotLoaded() {
            super("the enchant scripts aren't loaded");
        }
    }

    private static Component line(String text) {
        return Texts.parse(text + MARK);
    }

    private static Component display(String enchantment, long level, String special, long serial) {
        // an ascended one says "2 of 5"
        Object total = serial > 0 ? SkriptBridge.get("ascended serials::" + enchantment) : null;
        // what's made while the scripts reload goes into the old map, never the new one
        Map<String, Component> into = texts;
        String key = "name|" + enchantment + '|' + level + '|' + special + '|' + serial + '|' + total;
        Component made = into.get(key);
        if (made == null) into.put(key, made = line(written(SkriptBridge.callText("enchantmentDisplay", enchantment, level, special, serial))));
        return made;
    }

    private static Component description(String enchantment, long level, Player player) {
        StringBuilder key = new StringBuilder("about|").append(enchantment).append('|').append(level);
        for (String ability : Enchants.definition(enchantment).abilities) key.append('|').append(Enchants.bind(ability, player));
        Map<String, Component> into = texts;
        Component made = into.get(key.toString());
        if (made == null) into.put(key.toString(), made = line(written(SkriptBridge.callText("getDescription", enchantment, level, player))));
        return made;
    }

    // ---------- small things ----------

    /** the real copy of an ultimate, not one that went back to the pool */
    private static boolean current(String enchantment, String token) {
        if (token == null) return false;
        // no answer isn't a no: it would take the real one off
        if (!(SkriptBridge.callValue("ultimateCurrent", enchantment, token) instanceof Boolean current)) throw new NotLoaded();
        return current;
    }

    private static String text(PersistentDataContainer data, String tag) {
        Object value = DataTags.get(data, tag);
        return value == null ? null : String.valueOf(value);
    }

    /** what the server goes by to tell if a slot changed */
    static boolean same(ItemStack first, ItemStack second) {
        return net.minecraft.world.item.ItemStack.matches(CraftItemStack.asNMSCopy(first), CraftItemStack.asNMSCopy(second));
    }

    /** whether bringing it up to date hands out a new ascended number: a book or enchant from before numbering */
    static boolean needsSerial(ItemStack item) {
        String stored = DataTags.text(item, "stored_custom_enchantment");
        if (stored != null) {
            Long level = DataTags.number(item, "stored_level");
            return level != null && Books.ascended(stored, level) && !DataTags.has(item, "serial");
        }
        for (Map.Entry<String, Long> each : Enchants.on(item).entrySet())
            if (Books.ascended(each.getKey(), each.getValue()) && !DataTags.has(item, "serial_" + each.getKey())) return true;
        return false;
    }

    /** the scripts' enchants, as they're written on an item. null while there are none (they're loading) */
    private static PersistentDataContainer own(PersistentDataContainer data) {
        PersistentDataContainer own = data.get(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER);
        return own != null ? own : data.getAdapterContext().newPersistentDataContainer();
    }

    private static NamespacedKey key(String enchantment) {
        return new NamespacedKey(CustomEnchantments.enchantmentNamespace.namespace(), enchantment);
    }

    private static void take(PersistentDataContainer data, PersistentDataContainer own, String enchantment) {
        own.remove(key(enchantment));
        for (String tag : List.of("special_", "serial_", "ultimate_token_")) DataTags.set(data, tag + enchantment, null);
    }

    // ---------- lore ----------

    /** item with its lore as it should be now (a copy), or null if that has to wait for the main thread */
    private static ItemStack lore(ItemStack source, Player player, List<Faded> faded) {
        boolean main = Bukkit.isPrimaryThread();
        ItemStack item = source.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        PersistentDataContainer data = meta.getPersistentDataContainer();
        Map<String, Long> levels = new TreeMap<>(Enchants.on(source));
        PersistentDataContainer own = own(data);
        List<Component> top = new ArrayList<>(), lines = new ArrayList<>();
        boolean dummy = DataTags.get(data, "dummy_gear") instanceof Number flag && flag.intValue() != 0;

        for (Map.Entry<String, Long> each : List.copyOf(levels.entrySet())) {
            String name = each.getKey();
            long level = each.getValue();
            Enchants.Definition enchant = Enchants.definition(name);
            if (!enchant.known) {
                if (!main) return null;
                // none are there: it's them that are missing, not this one
                if (SkriptBridge.copy("-ce::*").isEmpty()) throw new NotLoaded();
                // it shouldn't exist (or its script is broken): off the item, with its level kept in a tag
                Bukkit.getLogger().warning("[beans] enchantment " + name + " " + level + " on " + (player == null ? "an item" : player.getName() + "'s item") + " is missing data, removing it");
                take(data, own, name);
                DataTags.set(data, "deleted_custom_enchantment_" + name, level);
                levels.remove(name);
            } else if (enchant.ultimate && !dummy) {
                // a faded copy comes off, the real one is a block of its own at the very top.
                // /dummy preset gear keeps its copies (it never leaves the dummy)
                String token = text(data, "ultimate_token_" + name);
                if (!current(name, token)) {
                    take(data, own, name);
                    faded.add(new Faded(name, level, token));
                } else {
                    for (Object line : SkriptBridge.callValues("ultimateLore", name, level, player)) top.add(line(String.valueOf(line)));
                    top.add(line(""));
                }
                levels.remove(name);
            }
        }

        Object setting = player == null ? null : SkriptBridge.get("setting::" + SkriptBridge.key(player) + "::enchantment lore length");
        if (player != null && setting == null) setting = SkriptBridge.get("-setting::enchantment lore length::default");
        boolean descriptions = levels.size() < SkriptBridge.number(setting, player == null ? SHORT : Double.MAX_VALUE);
        levels.forEach((name, level) -> {
            Object serial = DataTags.get(data, "serial_" + name);
            lines.add(display(name, level, text(data, "special_" + name), (long) SkriptBridge.number(serial, 0)));
            if (descriptions) lines.add(description(name, level, player));
        });

        // borrowed enchantments (gluttony), only shown to the player who has them
        String type = Books.typeOf(source.getType());
        if (player != null && type != null) {
            for (Map.Entry<String, Object> stolen : SkriptBridge.copy("-stolen enchantments::" + SkriptBridge.key(player) + "::" + type + "::*").entrySet()) {
                if (stolen.getKey() != null && stolen.getValue() instanceof Number level)
                    lines.add(line(SkriptBridge.callText("enchantmentDisplay", stolen.getKey(), level.longValue()) + " &8- &5Stolen"));
            }
        }

        List<Component> all = new ArrayList<>(top);
        all.addAll(lines);
        // the item's own lore stays under it
        if (meta.lore() != null) for (Component line : meta.lore()) if (!PlainTextComponentSerializer.plainText().serialize(line).endsWith(MARK)) all.add(line);
        if (data.has(CustomEnchantments.enchantmentNamespace)) data.set(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER, own);
        meta.lore(all.isEmpty() ? null : all);
        item.setItemMeta(meta);
        return item;
    }

    /** numbers ascended enchants that don't have one yet. main thread */
    private static ItemStack fillSerials(ItemStack item) {
        for (Map.Entry<String, Long> each : Enchants.on(item).entrySet()) {
            String tag = "serial_" + each.getKey();
            if (Books.ascended(each.getKey(), each.getValue()) && !DataTags.has(item, tag))
                DataTags.set(item, tag, (long) SkriptBridge.callNumber("ascendedSerial", 1, each.getKey()));
        }
        return item;
    }

    /**
     * An item or book as it should look now. Nobody is told about faded ultimates here: that's for whoever puts the
     * result in its place, once it's there.
     */
    static Rebuilt update(ItemStack item, Player player) {
        try {
            return rebuild(item, player);
        } catch (NotLoaded later) {
            return Rebuilt.SAME;
        }
    }

    private static Rebuilt rebuild(ItemStack item, Player player) {
        if (item == null || item.isEmpty()) return Rebuilt.SAME;
        boolean main = Bukkit.isPrimaryThread();
        List<Faded> faded = new ArrayList<>(0);
        ItemStack made;
        String custom = DataTags.text(item, "stored_custom_enchantment"), vanilla = DataTags.text(item, "stored_vanilla_enchantment");
        if (custom != null || vanilla != null) {
            Long level = DataTags.number(item, "stored_level");
            if (level == null) return Rebuilt.SAME;
            if (custom != null) {
                // gone or loading: left as it is
                if (!Enchants.definition(custom).known) return Rebuilt.SAME;
                if (Enchants.definition(custom).ultimate) {
                    String token = DataTags.text(item, "ultimate_token");
                    if (!current(custom, token)) return new Rebuilt(ItemStack.empty(), List.of(new Faded(custom, level, token)), false);
                }
                if (!main && needsSerial(item)) return Rebuilt.LATER;
                Long serial = DataTags.number(item, "serial");
                made = Books.custom(custom, level, DataTags.text(item, "special"), serial == null ? 0 : serial);
            } else made = Books.vanillaBook(vanilla, level, DataTags.text(item, "special"));
            made.setAmount(item.getAmount());
        } else if (Books.typeOf(item.getType()) != null) {
            if (needsSerial(item)) {
                if (!main) return Rebuilt.LATER;
                item = fillSerials(item.clone());
                made = lore(item, player, faded);
                return new Rebuilt(made, faded, false);
            }
            made = lore(item, player, faded);
            if (made == null) return Rebuilt.LATER;
        } else return Rebuilt.SAME;
        // an equal item put into an open inventory costs a lore compare every tick
        return same(item, made) ? Rebuilt.SAME : new Rebuilt(made, faded, false);
    }

    // ---------- putting enchants on ----------

    /** item with an enchant at that level (0 takes it off), lore and all. main thread */
    static ItemStack enchant(ItemStack source, String enchantment, long level, Player player) {
        if (player != null) Bukkit.getScheduler().runTask(Beans.getInstance(), () -> {
            if (player.isOnline()) Enchants.cache(player);
        });
        ItemStack item = source.clone();
        Enchants.Definition enchant = Enchants.definition(enchantment);
        if (!DataTags.has(item, "special_" + enchantment) && level > enchant.maxLevel && !Books.ascended(enchantment, level)) {
            Component warning = Texts.parse("&bOVER MAX LEVEL&f " + (player == null ? "" : player.getName() + ", ") + enchantment + " " + level + ". max: " + enchant.maxLevel);
            Bukkit.getConsoleSender().sendMessage(warning);
            for (Player online : Bukkit.getOnlinePlayers()) if (online.isOp()) online.sendMessage(warning);
        }
        if (level == 0) {
            item = applied(item, "onUnapply", enchantment, level, player);
            item.editPersistentDataContainer(data -> {
                PersistentDataContainer own = own(data);
                take(data, own, enchantment);
                data.set(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER, own);
            });
        } else {
            item.editPersistentDataContainer(data -> {
                PersistentDataContainer own = own(data);
                own.set(key(enchantment), PersistentDataType.LONG, level);
                data.set(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER, own);
            });
            item = fillSerials(applied(item, "onApply", enchantment, level, player));
        }
        List<Faded> faded = new ArrayList<>(0);
        try {
            item = lore(item, player, faded);
        } catch (NotLoaded later) {
            return item;
        }
        if (player != null) for (Faded each : faded) each.tell(player);
        return item;
    }

    /** the enchant's own change to the item (armor's attribute) */
    private static ItemStack applied(ItemStack item, String hook, String enchantment, long level, Player player) {
        Object function = SkriptBridge.get("-ce::" + enchantment + "::" + hook);
        if (function == null) return item;
        // the item itself, not an item type: the script changes the one it's given
        if (player == null) SkriptBridge.run(function, item, level);
        else SkriptBridge.run(function, item, level, player);
        return item;
    }
}
