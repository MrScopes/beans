package me.mrscopes.beans.skript;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.lang.function.Functions;
import me.mrscopes.beans.enchantments.Books;
import me.mrscopes.beans.enchantments.EnchantGrid;
import me.mrscopes.beans.enchantments.Shape;
import me.mrscopes.beans.enchantments.Tiers;
import me.mrscopes.beans.menu.Menus;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.Parameter.Modifier;

/** Books, tiers and the upgrade grid (me.mrscopes.beans.enchantments) for the scripts. */
public final class EnchantFunctions {

    private EnchantFunctions() {}

    private static Material material(Object item) {
        if (item instanceof ItemType type) return type.getMaterial();
        if (item instanceof ItemStack stack) return stack.getType();
        return null;
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number number ? number.longValue() : fallback;
    }

    public static void register(SkriptAddon addon) {
        Functions.register(DefaultFunction.builder(addon, "createStoredCustomBook", ItemStack.class)
                .description("A custom enchant book. serial: an ascended book's number, 0 hands out a new one.")
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("special", String.class, Modifier.OPTIONAL)
                .parameter("serial", Number.class, Modifier.OPTIONAL)
                .build(arguments -> Books.custom(arguments.get("enchantment"), number(arguments.get("level"), 1),
                        arguments.get("special"), number(arguments.get("serial"), 0))));

        Functions.register(DefaultFunction.builder(addon, "createStoredVanillaBook", ItemStack.class)
                .description("A vanilla enchant book.")
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("special", String.class, Modifier.OPTIONAL)
                .build(arguments -> Books.vanillaBook(arguments.get("enchantment"), number(arguments.get("level"), 1), arguments.get("special"))));

        Functions.register(DefaultFunction.builder(addon, "enchantmentTypeFromItem", String.class)
                .description("pickaxe, sword, armor or bow: what custom enchants an item takes (none for anything else).")
                .parameter("item", ItemType.class)
                .build(arguments -> Books.typeOf(material(arguments.get("item")))));

        Functions.register(DefaultFunction.builder(addon, "enchantmentTypeSprite", String.class)
                .description("The sprite of a tool type, for lore.")
                .parameter("type", String.class)
                .build(arguments -> Books.typeSprite(arguments.get("type"))));

        Functions.register(DefaultFunction.builder(addon, "moneySaleValue", Number.class)
                .description("What a book sells for with /quicksell (money).")
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .build(arguments -> Books.moneyValue(arguments.get("enchantment"), number(arguments.get("level"), 1))));

        Functions.register(DefaultFunction.builder(addon, "dustSaleValue", Number.class)
                .description("What a book sells for with /quicksell (dust).")
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .build(arguments -> Books.dustValue(arguments.get("enchantment"), number(arguments.get("level"), 1))));

        Functions.register(DefaultFunction.builder(addon, "customEnchantLevel", Long.class)
                .description("The level of a custom enchant on an item, none if it doesn't have it.")
                .parameter("item", ItemStack.class)
                .parameter("enchantment", String.class)
                .build(arguments -> EnchantGrid.levels(arguments.get("item")).get(arguments.<String>get("enchantment"))));

        Functions.register(DefaultFunction.builder(addon, "customEnchantsAmong", String[].class)
                .description("Every custom enchant found on the items, or in them when they're books.")
                .parameter("items", ItemStack[].class)
                .build(arguments -> {
                    java.util.Set<String> found = new java.util.LinkedHashSet<>();
                    for (ItemStack item : (ItemStack[]) arguments.get("items")) {
                        found.addAll(EnchantGrid.levels(item).keySet());
                        String stored = me.mrscopes.beans.enchantments.DataTags.text(item, "stored_custom_enchantment");
                        if (stored != null) found.add(stored);
                    }
                    return found.toArray(new String[0]);
                }));

        Functions.register(DefaultFunction.builder(addon, "openUpgradeGui", Boolean.class)
                .description("Puts the upgrade grid up for the item in the player's hand. False if it can't be upgraded.")
                .parameter("player", Player.class)
                .build(arguments -> Menus.openUpgrade(arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "upgradeMenuClose", Boolean.class)
                .description("Takes the player's upgrade grid down.")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Menus.closeUpgrade(arguments.get("player"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "openEnchantmentsMenu", Boolean.class)
                .description("Puts every enchantment up in front of the player, on a type's tab (\"\": the one for what they hold). While they use an enchantment voucher it's where they choose.")
                .parameter("player", Player.class)
                .parameter("type", String.class)
                .build(arguments -> {
                    Menus.openEnchantments(arguments.get("player"), arguments.get("type"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "tierLevelRequirement", Long.class)
                .description("The level an item tier needs.")
                .parameter("tier", Number.class)
                .build(arguments -> (long) Tiers.level((int) number(arguments.get("tier"), 0))));

        Functions.register(DefaultFunction.builder(addon, "enchantmentShapeSize", Long.class)
                .description("How many grid slots an enchant's shape takes.")
                .parameter("enchantment", String.class)
                .build(arguments -> (long) Shape.of(arguments.get("enchantment")).size()));

        Functions.register(DefaultFunction.builder(addon, "enchantmentShapeLines", String[].class)
                .description("An enchant's shape for lore: a 'Shape (n slots)' line, then a row of squares per line.")
                .parameter("enchantment", String.class)
                .build(arguments -> {
                    String enchantment = arguments.get("enchantment");
                    Shape shape = Shape.of(enchantment);
                    java.util.List<String> lines = new java.util.ArrayList<>();
                    lines.add("&7Shape &8(" + shape.size() + (shape.size() == 1 ? " slot)" : " slots)"));
                    for (String row : Books.shapeRows(enchantment)) lines.add(" " + row);
                    return lines.toArray(new String[0]);
                }));

        Functions.register(DefaultFunction.builder(addon, "applyStoredBook", ItemStack.class)
                .description("Puts a book on an item where it first fits on the grid: the enchanted item, none if it can't (the player is told why).")
                .parameter("player", Player.class)
                .parameter("book", ItemStack.class)
                .parameter("target", ItemStack.class)
                .build(arguments -> Books.apply(arguments.get("player"), arguments.get("book"), arguments.get("target"), null)));
    }
}
