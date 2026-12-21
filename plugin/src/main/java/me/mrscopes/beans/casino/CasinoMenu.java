package me.mrscopes.beans.casino;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * A casino chest menu. Its clicks and closes come straight here ({@link CasinoEvents}), so no other
 * inventory on the server pays for it. Items are only written when they changed.
 */
abstract class CasinoMenu implements InventoryHolder {
    final Player player;
    final Inventory inventory;

    CasinoMenu(Player player, int rows, String title) {
        this.player = player;
        this.inventory = Bukkit.createInventory(this, rows * 9, Casino.text(title));
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** a click in this menu (clicks in their own inventory below are cancelled and never come here) */
    abstract void click(int slot, ClickType type);

    /** they closed it (or it was closed for them) */
    void closed() {}

    final void open() {
        player.openInventory(inventory);
    }

    final boolean isOpen() {
        return player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == this;
    }

    /** sets a slot, unless it already holds that exact item */
    final void set(int slot, ItemStack item) {
        ItemStack current = inventory.getItem(slot);
        if (item == null ? current == null : item.equals(current)) return;
        inventory.setItem(slot, item);
    }
}
