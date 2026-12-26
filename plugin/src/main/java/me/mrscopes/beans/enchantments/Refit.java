package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * An enchant's shape can change while it's on someone's item. If there's still room for it, it's moved. If there
 * isn't, it comes off and they get it back as a book. Checked when an enchant (re)loads, whenever someone's enchants
 * are looked up (joining, leaving spawn, ...) and when the upgrade menu opens.
 */
public final class Refit {

    private Refit() {}

    /** everything they have on them */
    static void all(Player player) {
        int slots = player.getInventory().getSize();
        for (int slot = 0; slot < slots; slot++) check(player, slot, false);
    }

    /**
     * One slot of their inventory. tidy: also gives enchants that never had a spot one, and writes down spots that
     * aren't up to date (the upgrade menu). Without it only items with an enchant that lost its spot are touched.
     */
    public static void check(Player player, int slot, boolean tidy) {
        ItemStack tool = player.getInventory().getItem(slot);
        if (tool == null || tool.isEmpty() || Books.typeOf(tool) == null) return;
        EnchantGrid grid = EnchantGrid.of(tool);
        if (!tidy && grid.lost.isEmpty()) return;
        Map<String, EnchantGrid.Placement> before = Map.copyOf(grid.placed);
        List<String> changed = new ArrayList<>(grid.changed);
        for (String each : grid.lost.keySet()) if (!changed.contains(each)) changed.add(each);
        boolean write = grid.autoPlace() | (tidy && grid.stale);

        List<String> messages = new ArrayList<>();
        for (String each : changed) {
            if (grid.placed.containsKey(each) && !grid.placed.get(each).equals(before.get(each)))
                messages.add(name(grid, each) + " &7has a new shape, so it was moved.");
        }
        ItemStack result = tool.clone();
        List<ItemStack> books = new ArrayList<>();
        for (String each : new ArrayList<>(grid.lost.keySet())) {
            // its script is gone, or a faded ultimate: neither works, and there's no book to give for it
            if (!Books.exists(each) || Books.ultimate(each) && !Boolean.TRUE.equals(SkriptBridge.callValue("ultimateCurrent", each, DataTags.text(tool, "ultimate_token_" + each)))) continue;
            Long serial = DataTags.number(tool, "serial_" + each);
            ItemStack book = Books.custom(each, grid.levels.get(each), DataTags.text(tool, "special_" + each), serial == null ? 0 : serial);
            ItemStack without = ItemLore.enchant(result, each, 0, player);
            messages.add(name(grid, each) + " &7has a new shape that doesn't fit anymore, so you got it back as a book.");
            result = without;
            books.add(book);
            grid.forget(each);
        }
        if (!write && books.isEmpty()) return;
        grid.save(result);
        // off the item first, then handed out
        player.getInventory().setItem(slot, result);
        for (ItemStack book : books) {
            if (SkriptBridge.has("giveORvaultORdrop")) SkriptBridge.call("giveORvaultORdrop", player, book);
            else for (ItemStack left : player.getInventory().addItem(book).values()) player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
        for (String message : messages) player.sendMessage(Texts.parse(message));
    }

    private static String name(EnchantGrid grid, String enchantment) {
        return Books.display(enchantment, grid.levels.get(enchantment), null, 0);
    }
}
