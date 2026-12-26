package me.mrscopes.beans.enchantments;

import ch.njol.skript.aliases.ItemType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enchant books: making them, putting them on items (the grid decides if there's room), what
 * they sell for. The enchants' own data (names, descriptions, costs, ultimates) stays in the scripts.
 */
public final class Books {
    private Books() {}

    // ---------- tools ----------

    /** "pickaxe", "sword", "armor", "bow", or null for anything that can't be enchanted */
    public static String typeOf(Material material) {
        if (material == null) return null;
        return switch (material) {
            case DIAMOND_PICKAXE -> "pickaxe";
            case DIAMOND_SWORD -> "sword";
            case LEATHER_HELMET -> "armor";
            case BOW -> "bow";
            default -> null;
        };
    }

    public static String typeOf(ItemStack item) {
        return item == null ? null : typeOf(item.getType());
    }

    public static String typeSprite(String type) {
        if (type == null) return "";
        return switch (type) {
            case "pickaxe" -> "&f<sprite:items:item/diamond_pickaxe>";
            case "sword" -> "&f<sprite:items:item/diamond_sword>";
            case "armor" -> "&f<sprite:items:item/diamond_helmet>";
            case "bow" -> "&f<sprite:items:item/bow>";
            default -> "";
        };
    }

    /** "Pickaxe", "Sword", "Helmet", "Bow" */
    public static String toolName(String type) {
        if (type == null) return "Item";
        return switch (type) {
            case "armor" -> "Helmet";
            default -> Character.toUpperCase(type.charAt(0)) + type.substring(1);
        };
    }

    /** the vanilla enchants a tool type can buy */
    public static List<String> vanillaFor(String type) {
        if (type == null) return List.of();
        return switch (type) {
            case "pickaxe" -> List.of("efficiency", "fortune");
            case "armor" -> List.of("protection");
            case "bow" -> List.of("power", "punch", "flame");
            default -> List.of();
        };
    }

    public static Enchantment vanilla(String name) {
        if (name == null) return null;
        return Registry.ENCHANTMENT.get(NamespacedKey.minecraft(name.toLowerCase().replace(' ', '_')));
    }

    // ---------- enchant data from the scripts ----------

    public static Object ce(String enchantment, String key) {
        return SkriptBridge.get("-ce::" + enchantment + "::" + key);
    }

    public static long ceNumber(String enchantment, String key) {
        return (long) SkriptBridge.number(ce(enchantment, key), 0);
    }

    public static boolean exists(String enchantment) {
        return enchantment != null && ce(enchantment, "max level") != null;
    }

    public static long maxLevel(String enchantment) {
        return ceNumber(enchantment, "max level");
    }

    public static boolean ultimate(String enchantment) {
        return Boolean.TRUE.equals(ce(enchantment, "ultimate"));
    }

    public static boolean legendary(String enchantment) {
        return Boolean.TRUE.equals(ce(enchantment, "legendary"));
    }

    public static boolean ascended(String enchantment, long level) {
        return Boolean.TRUE.equals(SkriptBridge.callValue("isAscended", enchantment, level));
    }

    /** the enchant's icon item (a fresh copy) */
    public static ItemStack icon(String enchantment) {
        Object item = ce(enchantment, "item");
        if (item instanceof ItemType type) return type.getRandom();
        if (item instanceof ItemStack stack) return stack.clone();
        return new ItemStack(Material.ENCHANTED_BOOK);
    }

    public static String display(String enchantment, long level, String special, long serial) {
        return SkriptBridge.callText("enchantmentDisplay", enchantment, level, special, serial);
    }

    public static Component component(Object value) {
        Component component = value instanceof Component made ? made : Texts.parse(value == null ? "" : value instanceof String text ? text : String.valueOf(value));
        return component.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /** "12,500" */
    public static String number(double value) {
        Object formatted = SkriptBridge.has("formatNumber") ? SkriptBridge.callValue("formatNumber", value) : null;
        return formatted instanceof String text ? text : new DecimalFormat("#,##0.##").format(value);
    }

    public static String moneySprite() {
        Object sprite = SkriptBridge.get("-money sprite");
        return sprite instanceof String text ? text : "$";
    }

    public static String dustSprite() {
        Object sprite = SkriptBridge.get("-dust sprite");
        return sprite instanceof String text ? text : "";
    }

    private static final Pattern NAME_COLOR = Pattern.compile("<(#[0-9A-Fa-f]{6})>|&([0-9a-f])");

    /** an enchant's own color, for its shape: its "color:", else what its name is written in */
    public static TextColor color(String enchantment) {
        if (ce(enchantment, "color") instanceof String color) {
            TextColor own = TextColor.fromHexString(color);
            if (own != null) return own;
        }
        String display = ce(enchantment, "display") instanceof String text ? text : "";
        // the last one that colors letters: what comes before the icon is the icon's
        TextColor found = NamedTextColor.WHITE;
        Matcher colors = NAME_COLOR.matcher(display.substring(iconEnd(display)));
        if (colors.find()) found = colors.group(1) != null ? TextColor.fromHexString(colors.group(1)) : Texts.parse("&" + colors.group(2) + "x").color();
        return found == null ? NamedTextColor.WHITE : found;
    }

    /** where the icon at the start of a display ends */
    private static int iconEnd(String display) {
        Matcher icon = ICON.matcher(display);
        return icon.lookingAt() ? icon.end() : 0;
    }

    private static final Pattern ICON = Pattern.compile("(&f)?<(sprite|head):[^>]*>");

    /** an enchant's shape as rows of squares in its color */
    public static List<String> shapeRows(String enchantment) {
        TextColor color = color(enchantment);
        // a dark gray one's cells would look like the gaps
        String gap = Math.max(color.red(), Math.max(color.green(), color.blue())) < 100 ? "&0" : "&8";
        return Shape.of(enchantment).rows("<" + color.asHexString() + ">", gap);
    }

    // ---------- making books ----------

    /**
     * A custom enchant book. serial: an ascended book's number, 0 makes a new one (only for a book
     * that's really being given out: remaking one passes its old number)
     */
    public static ItemStack custom(String enchantment, long level, String special, long serial) {
        ItemStack item = icon(enchantment);
        item.setData(DataComponentTypes.EQUIPPABLE, Equippable.equippable(EquipmentSlot.SADDLE).build());
        boolean ascended = ascended(enchantment, level);
        if (ascended && serial < 1) serial = (long) SkriptBridge.callNumber("ascendedSerial", 0, enchantment);

        ItemMeta meta = item.getItemMeta();
        meta.addItemFlags(ItemFlag.values());
        meta.addEnchant(Enchantment.UNBREAKING, 10, true);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        DataTags.set(data, "stored_custom_enchantment", enchantment);
        DataTags.set(data, "stored_level", level);
        if (special != null) DataTags.set(data, "special", special);
        if (ascended) DataTags.set(data, "serial", serial);
        meta.displayName(component(display(enchantment, level, special, serial)));

        String type = SkriptBridge.key(ce(enchantment, "type"));
        String drag = "&7Drag onto &f" + typeSprite(type) + " &7to enchant.";
        List<Component> lore = new ArrayList<>();
        if (ultimate(enchantment)) {
            Object token = SkriptBridge.get("ultimate::" + enchantment + "::token");
            if (token != null) DataTags.set(data, "ultimate_token", token);
            for (Object line : SkriptBridge.callValues("ultimateLore", enchantment, level)) lore.add(component(line));
            shapeLore(enchantment, lore);
            lore.add(component(drag));
            lore.add(component("&8Whoever has it is its wielder. Returns to the"));
            lore.add(component("&8pool if they're offline for 3 days."));
            lore.add(component("&8Quick Sell: &f" + moneySprite() + number(moneyValue(enchantment, level)) + "&8, &f"
                    + dustSprite() + number(dustValue(enchantment, level)) + " &8(back to the pool)"));
        } else {
            lore.add(component(SkriptBridge.callValue("getDescription", enchantment, level)));
            shapeLore(enchantment, lore);
            lore.add(component(drag));
            lore.add(component("&8Quick Sell: &f" + moneySprite() + number(moneyValue(enchantment, level)) + "&7, &f"
                    + dustSprite() + number(dustValue(enchantment, level)) + " &8(/quicksell)"));
        }
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    /** the shape, drawn in squares under the description */
    private static void shapeLore(String enchantment, List<Component> lore) {
        Shape shape = Shape.of(enchantment);
        lore.add(Component.empty());
        lore.add(component("&7Shape &8(" + shape.size() + (shape.size() == 1 ? " slot)" : " slots)")));
        for (String row : shapeRows(enchantment)) lore.add(component(" " + row));
        lore.add(Component.empty());
    }

    public static ItemStack vanillaBook(String enchantment, long level, String special) {
        ItemStack item = new ItemStack(Material.ENCHANTED_BOOK);
        ItemMeta meta = item.getItemMeta();
        meta.addItemFlags(ItemFlag.values());
        PersistentDataContainer data = meta.getPersistentDataContainer();
        DataTags.set(data, "stored_vanilla_enchantment", enchantment);
        DataTags.set(data, "stored_level", level);
        if (special != null) DataTags.set(data, "special", special);
        meta.displayName(component(display(enchantment, level, special, 0)));
        meta.lore(List.of(component("&r"), component("&r&7Drag onto an item to enchant.")));
        item.setItemMeta(meta);
        return item;
    }

    public static boolean isBook(ItemStack item) {
        return DataTags.has(item, "stored_level");
    }

    // ---------- sale values ----------

    public static double moneyValue(String enchantment, long level) {
        return saleValue(enchantment, level, "money cost", 100_000);
    }

    public static double dustValue(String enchantment, long level) {
        return saleValue(enchantment, level, "dust cost", 250);
    }

    private static double saleValue(String enchantment, long level, String cost, double single) {
        // an ultimate never sells for less than the price set in ultimates.sk. a level 1 one is always that
        double least = ultimate(enchantment) ? SkriptBridge.number(SkriptBridge.get("-ultimate quicksell::" + cost.split(" ")[0]), single) : 0;
        return Math.max(least, level == 1 && least > 0 ? 0 : costValue(enchantment, level, cost, single));
    }

    private static double costValue(String enchantment, long level, String cost, double single) {
        if (ascended(enchantment, level)) level = (long) SkriptBridge.callNumber("legacyOverlevel", level, enchantment);

        long max = maxLevel(enchantment);
        if (max == 1) return single;
        if (level == 1) return Math.round(ceNumber(enchantment, cost + "::2") / 4.0);
        if (level > max) {
            double top = Math.round(ceNumber(enchantment, cost + "::" + max) / 2.0);
            return top * ((level * 2.0) / max);
        }
        return Math.round(ceNumber(enchantment, cost + "::" + level) / 2.0);
    }

    // ---------- applying ----------

    /**
     * Puts a book on {@code target}: the enchanted item, or null if it can't (they're told why).
     * spot: where it goes on the grid ({x, y, rotation}), null for the first place it fits.
     */
    public static ItemStack apply(Player player, ItemStack book, ItemStack target, int[] spot) {
        if (target == null || target.isEmpty()) return null;
        if (!Boolean.TRUE.equals(SkriptBridge.callValue("inSpawn", player))) {
            fail(player, "&cYou can only upgrade items in spawn.");
            return null;
        }
        String custom = DataTags.text(book, "stored_custom_enchantment");
        String vanilla = DataTags.text(book, "stored_vanilla_enchantment");
        Long level = DataTags.number(book, "stored_level");
        if (level == null) return null;
        ItemStack result;
        if (custom != null) result = applyCustom(player, book, custom, level, target, spot);
        else if (vanilla != null) result = applyVanilla(player, vanilla, level, target);
        else return null;
        if (result != null) {
            SkriptBridge.call("tutorialDid", player, "apply");
            player.sendMessage(Texts.parse("&7You successfully applied " + display(custom != null ? custom : vanilla, level, null, 0) + " &7to your tool."));
        }
        return result;
    }

    private static void fail(Player player, String message) {
        player.sendMessage(Texts.parse(message));
    }

    /** whether the enchant is for that kind of item */
    private static boolean fits(String enchantment, ItemStack item) {
        return ce(enchantment, "item") != null && typeOf(item) != null && typeOf(item).equals(ce(enchantment, "type"));
    }

    private static ItemStack applyCustom(Player player, ItemStack book, String enchantment, long level, ItemStack target, int[] spot) {
        if (DataTags.has(target, "stored_custom_enchantment")) {
            fail(player, "&cEnchant merging is disabled. &f(/quicksell)");
            return null;
        }
        if (DataTags.has(target, "stored_vanilla_enchantment")) {
            fail(player, "&cYou can't apply enchantments to enchant books.");
            return null;
        }
        if (!fits(enchantment, target)) {
            fail(player, "&cYou can't apply this enchantment to that item.");
            return null;
        }
        String special = DataTags.text(book, "special");
        long max = maxLevel(enchantment);
        if (level > max && special == null && !ascended(enchantment, level)) {
            fail(player, "&cThe max level for that enchantment is " + max + ".");
            return null;
        }

        // ultimates: only the real copy, and one per item
        Object token = null;
        if (ultimate(enchantment)) {
            token = DataTags.get(book, "ultimate_token");
            String other = SkriptBridge.callText("ultimateOn", target);
            if (!Boolean.TRUE.equals(SkriptBridge.callValue("ultimateCurrent", enchantment, token == null ? null : String.valueOf(token)))) {
                fail(player, "&cThis copy has faded: that ultimate went back to the pool.");
                return null;
            }
            if (!other.isEmpty() && !other.equals(enchantment)) {
                fail(player, "&cAn item can only hold one ultimate.");
                return null;
            }
        }

        EnchantGrid grid = EnchantGrid.of(target);
        Long current = grid.levels.get(enchantment);
        long newLevel = level;
        if (current != null) {
            if (newLevel == current) {
                if (ascended(enchantment, current)) {
                    fail(player, "&cThat enchantment is already ascended.");
                    return null;
                }
                newLevel++;
            }
            if (newLevel > max && special == null && !ascended(enchantment, newLevel)) {
                fail(player, "&cThe max level for that enchantment is " + max + ".");
                return null;
            }
            if (newLevel <= current) {
                fail(player, "&cYou already have this enchantment.");
                return null;
            }
            spot = null;
        } else {
            Shape shape = Shape.of(enchantment);
            if (spot != null && !grid.fits(shape.rotate(spot[2]), spot[0], spot[1], null)) spot = null;
            if (spot == null) spot = grid.firstFit(shape, null);
            if (spot == null) {
                fail(player, "&cNo room on the grid for that. Upgrade the tier, or move things around in &f/upgrade&c.");
                return null;
            }
        }

        // everything checks out: now it happens
        ItemStack copy = target.clone();
        ItemMeta meta = copy.getItemMeta();
        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (special != null) DataTags.set(data, "special_" + enchantment, special);
        Object serial = DataTags.get(book, "serial");
        if (serial != null) DataTags.set(data, "serial_" + enchantment, serial);
        if (token != null) DataTags.set(data, "ultimate_token_" + enchantment, token);
        copy.setItemMeta(meta);
        if (token != null) SkriptBridge.call("ultimateTake", player, enchantment);

        ItemStack result = SkriptBridge.callItem("enchantItem", copy, enchantment, newLevel, player);
        if (result == null) return null;
        if (spot != null) {
            EnchantGrid after = EnchantGrid.of(result);
            after.place(enchantment, spot[0], spot[1], spot[2]);
            after.save(result);
        }
        return result;
    }

    private static ItemStack applyVanilla(Player player, String name, long level, ItemStack target) {
        Enchantment enchantment = vanilla(name);
        if (enchantment == null) {
            fail(player, "&cInvalid enchantment.");
            return null;
        }
        if (DataTags.has(target, "stored_vanilla_enchantment")) {
            fail(player, "&cEnchant merging is disabled. &f(/quicksell)");
            return null;
        }
        if (DataTags.has(target, "stored_custom_enchantment")) {
            fail(player, "&cYou can't apply enchantments to enchant books.");
            return null;
        }
        if (!enchantment.canEnchantItem(target)) {
            fail(player, "&cYou can't apply this enchantment to this item.");
            return null;
        }
        int current = target.getEnchantmentLevel(enchantment);
        long max = (long) SkriptBridge.number(SkriptBridge.get("-vanilla enchantment::" + name + "::max level"), enchantment.getMaxLevel());
        // a book from when the max was higher only goes on at today's max
        long newLevel = Math.min(level, max);
        if (current > 0) {
            if (newLevel == current) newLevel++;
            if (newLevel > max) {
                fail(player, "&cThis enchantment is already at maximum level.");
                return null;
            }
            if (newLevel <= current) {
                fail(player, "&cYou already have this enchantment.");
                return null;
            }
        }
        ItemStack result = target.clone();
        result.addUnsafeEnchantment(enchantment, (int) newLevel);
        return result;
    }
}
