package me.mrscopes.beans.casino;

import com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Clicks on the tables' boxes, the chest menus, and players leaving. */
final class CasinoEvents implements Listener {

    /** a click on a fake entity: a table's button */
    @EventHandler
    public void onUseUnknown(PlayerUseUnknownEntityEvent event) {
        Table table = Table.byBox(event.getPlayer(), event.getEntityId());
        if (table != null) table.clicked();
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof CasinoMenu menu)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        if (!(event.getWhoClicked() instanceof Player)) return;
        menu.click(event.getSlot(), event.getClick());
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof CasinoMenu) event.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof CasinoMenu menu) menu.closed();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        Slots.quit(player);
        Blackjack.quit(player);
        Blackjack.forgetShoe(player);
        Roulette.quit(player);
        Coinflip.quit(player);
        Minesweeper.quit(player);
    }
}
