package me.mrscopes.beans.trade;

import ch.njol.skript.aliases.ItemType;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * /trade: two players swap items, money and beacons. All on the main thread.
 * <p>
 * What's offered leaves the player's inventory right away and is written on the player ({@link #KEY}), so it's
 * saved in the same file as their inventory: a crash can't save an item in both places, or in neither. The menus only
 * show copies and are never read. Every way out ends the trade first, then moves things once.
 * <p>
 * Any change unreadies both and locks ready for a moment, and both ready starts a countdown. Who may trade, the
 * buttons, messages and the amount dialog are the script's (core/trade.sk).
 */
public final class Trades implements Listener {
    /** items a side can offer: 4 wide, 5 high */
    private static final int OFFERS = 20;
    private static final int READY = 45, MONEY = 46, BEACONS = 47, CANCEL = 49;
    /** the amount dialog was never answered: don't leave the other one waiting (ticks) */
    private static final int DIALOG_TIMEOUT = 20 * 60;
    private static final NamespacedKey KEY = new NamespacedKey("beans", "trade_escrow");

    private static Plugin plugin;
    private static final Map<UUID, Trade> TRADES = new HashMap<>();
    private static long next;

    private Trades() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Trades(), owner);
    }

    public static void disable() {
        for (Trade trade : List.copyOf(TRADES.values())) trade.cancel("The server is restarting.", null);
    }

    /** what's in the menu's top half belongs to nobody: whatever happens to the trade, it can't be touched */
    private static final class Menu implements InventoryHolder {
        final Inventory inventory;

        Menu(String title) {
            inventory = Bukkit.createInventory(this, 54, Component.text(title));
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class Side {
        final Player player;
        final Menu menu;
        final ItemStack[] items = new ItemStack[OFFERS];
        double money, beacons;
        boolean ready;
        /** counts up with every dialog, 0 while there's none */
        long dialog;
        Object[] valuables;

        Side(Player player, Player other) {
            this.player = player;
            menu = new Menu("Trade with " + other.getName());
        }

        List<ItemStack> offered() {
            return Arrays.stream(items).filter(Objects::nonNull).toList();
        }

        void store() {
            keep(player, offered());
            valuables = null;
        }

        /** what needs a second click to give away */
        Object[] valuables() {
            if (valuables == null) valuables = offered().isEmpty() ? new Object[0] : SkriptBridge.callValues("tradeValuables", (Object) types(offered()));
            return valuables;
        }

        double offer(String currency) {
            return currency.equals("beacons") ? beacons : money;
        }

        boolean affords() {
            return balance(player, "money") >= money && balance(player, "beacons") >= beacons;
        }
    }

    // ---------- a player's offered items ----------

    private static void keep(Player player, List<ItemStack> items) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        if (items.isEmpty()) data.remove(KEY);
        else data.set(KEY, PersistentDataType.BYTE_ARRAY, ItemStack.serializeItemsAsBytes(items));
    }

    /** gives back what a trade still holds of theirs */
    private static void giveBack(Player player) {
        byte[] kept = player.getPersistentDataContainer().get(KEY, PersistentDataType.BYTE_ARRAY);
        if (kept != null) {
            ItemStack[] items;
            try {
                items = ItemStack.deserializeItemsFromBytes(kept);
            } catch (RuntimeException unreadable) {
                // left where it is, so it isn't lost
                Bukkit.getLogger().log(Level.SEVERE, "[beans] " + player.getName() + "'s traded items couldn't be read", unreadable);
                return;
            }
            player.getPersistentDataContainer().remove(KEY);
            for (ItemStack item : items) give(player, item);
        }
        // from when the script kept them
        String old = "trade escrow::" + player.getUniqueId() + "::*";
        Map<String, Object> before = SkriptBridge.copy(old);
        if (before.isEmpty()) return;
        SkriptBridge.delete(old);
        for (Object each : before.values()) {
            ItemStack item = each instanceof ItemType type ? type.getRandom() : each instanceof ItemStack stack ? stack : null;
            if (item != null) give(player, item);
        }
    }

    /** into their inventory, what doesn't fit into a vault or on the ground */
    private static void give(Player player, ItemStack item) {
        if (item == null || item.isEmpty()) return;
        // whoever gets the real copy of an ultimate is its wielder
        if (SkriptBridge.has("ultimateHandOver")) SkriptBridge.call("ultimateHandOver", player, new ItemType(item));
        for (ItemStack left : player.getInventory().addItem(item.clone()).values()) {
            if (SkriptBridge.has("giveORvaultORdrop")) SkriptBridge.call("giveORvaultORdrop", player, new ItemType(left));
            else player.getWorld().dropItem(player.getLocation(), left);
        }
    }

    private static boolean fits(Player player, ItemStack item) {
        int left = item.getAmount();
        for (ItemStack slot : player.getInventory().getStorageContents()) {
            if (slot == null || slot.isEmpty()) return true;
            if (slot.isSimilar(item)) left -= Math.max(0, slot.getMaxStackSize() - slot.getAmount());
            if (left <= 0) return true;
        }
        return false;
    }

    private static ItemType[] types(List<ItemStack> items) {
        return items.stream().map(ItemType::new).toArray(ItemType[]::new);
    }

    private static double balance(Player player, String currency) {
        return SkriptBridge.number(SkriptBridge.get(currency + "::" + player.getUniqueId()), 0);
    }

    private static void sound(Player player, String sound, double pitch) {
        player.playSound(player.getLocation(), sound, 1, (float) pitch);
    }

    private static void notice(Player player, Player other, String what) {
        SkriptBridge.call("tradeNotice", player, other, what);
    }

    // ---------- a trade ----------

    private static final class Trade {
        final String id = String.valueOf(++next);
        final Side first, second;
        long changedAt = System.currentTimeMillis(), changes;
        int countdown;
        BukkitTask counting;
        boolean over;

        Trade(Player first, Player second) {
            this.first = new Side(first, second);
            this.second = new Side(second, first);
        }

        Side side(Player player) {
            return first.player.getUniqueId().equals(player.getUniqueId()) ? first : second;
        }

        Side other(Side side) {
            return side == first ? second : first;
        }

        String confirming() {
            return "trade " + id + " " + changes;
        }

        // ---------- the menu ----------

        void open(Side side) {
            render(side);
            side.player.openInventory(side.menu.inventory);
            // after opening: that closes whatever the dialog left open, which isn't leaving the trade
            side.dialog = 0;
        }

        void render() {
            render(first);
            render(second);
        }

        void render(Side side) {
            Side other = other(side);
            for (int i = 0; i < OFFERS; i++) {
                int slot = i / 4 * 9 + i % 4;
                side.menu.inventory.setItem(slot, side.items[i] == null ? null : side.items[i].clone());
                side.menu.inventory.setItem(slot + 5, other.items[i] == null ? null : other.items[i].clone());
            }
            boolean confirm = !side.ready && Boolean.TRUE.equals(SkriptBridge.callValue("ultimateConfirming", side.player, confirming()));
            SkriptBridge.call("tradeButtons", side.menu.inventory, side.player, other.player, countdown > 0 ? "countdown" : side.ready ? "ready" : confirm ? "confirm" : "waiting",
                    (long) countdown, other.ready, side.money, other.money, side.beacons, other.beacons, confirm ? side.valuables() : null);
        }

        // ---------- offers ----------

        void changed(Side by) {
            changedAt = System.currentTimeMillis();
            changes++;
            first.ready = second.ready = false;
            stopCounting();
            Side other = other(by);
            notice(other.player, by.player, "changed");
            render();
        }

        boolean offer(Side side, int slot) {
            ItemStack item = side.player.getInventory().getItem(slot);
            if (item == null || item.isEmpty()) return false;
            for (int i = 0; i < OFFERS; i++) {
                if (side.items[i] != null) continue;
                side.player.getInventory().setItem(slot, null);
                side.items[i] = item.clone();
                side.store();
                changed(side);
                return true;
            }
            notice(side.player, other(side).player, "full");
            return false;
        }

        void takeBack(Side side, int index) {
            ItemStack item = side.items[index];
            if (item == null) return;
            if (!fits(side.player, item)) {
                notice(side.player, other(side).player, "no room");
                return;
            }
            side.items[index] = null;
            side.store();
            give(side.player, item);
            changed(side);
        }

        void amount(Side side, String currency, double amount) {
            if (amount == side.offer(currency)) return;
            if (currency.equals("beacons")) side.beacons = amount;
            else side.money = amount;
            changed(side);
        }

        void dialog(Side side, String currency, String problem) {
            long opened = side.dialog = ++next;
            SkriptBridge.call("tradeAmountDialog", side.player, id, currency, side.offer(currency), problem);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!over && side.dialog == opened) cancel(side.player.getName() + " took too long.", null);
            }, DIALOG_TIMEOUT);
        }

        // ---------- ready ----------

        void toggleReady(Side side) {
            if (side.ready) {
                side.ready = false;
                stopCounting();
                render();
            } else if (System.currentTimeMillis() - changedAt < SkriptBridge.number(SkriptBridge.get("-trade::ready lock"), 2) * 1000) {
                notice(side.player, other(side).player, "locked");
            } else if (side.valuables().length > 0 && !Boolean.TRUE.equals(SkriptBridge.callValue("ultimateConfirm", side.player, confirming()))) {
                notice(side.player, other(side).player, "confirm");
                render(side);
            } else {
                side.ready = true;
                sound(side.player, "block.note_block.pling", 1.4);
                if (other(side).ready) startCounting();
                else render();
            }
        }

        void stopCounting() {
            countdown = 0;
            if (counting != null) counting.cancel();
            counting = null;
        }

        void startCounting() {
            stopCounting();
            countdown = (int) Math.max(1, SkriptBridge.number(SkriptBridge.get("-trade::countdown"), 3)) + 1;
            counting = Bukkit.getScheduler().runTaskTimer(plugin, this::count, 0, 20);
        }

        void count() {
            if (--countdown <= 0) {
                complete();
                return;
            }
            render();
            for (Side side : new Side[]{first, second}) sound(side.player, "block.note_block.hat", 1.6);
        }

        // ---------- the end ----------

        /** from here on nothing can change it, and the menus hold nothing */
        void end() {
            over = true;
            stopCounting();
            for (Side side : new Side[]{first, second}) {
                TRADES.remove(side.player.getUniqueId());
                side.menu.inventory.clear();
            }
        }

        /** hold: they're dying, so theirs waits on them until they respawn */
        void cancel(String reason, Player hold) {
            if (over) return;
            end();
            for (Side side : new Side[]{first, second}) {
                if (!side.player.isOnline()) continue;
                if (side.player != hold) giveBack(side.player);
                close(side);
                sound(side.player, "block.chest.close", 0.8);
                SkriptBridge.call("tradeCancelled", side.player, reason);
            }
        }

        void close(Side side) {
            if (side.dialog != 0) side.player.closeDialog();
            if (side.player.getOpenInventory().getTopInventory().getHolder(false) == side.menu) side.player.closeInventory();
        }

        void complete() {
            if (over) return;
            // last checks, right before anything moves
            for (Side side : new Side[]{first, second}) {
                if (!side.player.isOnline() || side.player.isDead()) {
                    cancel(side.player.getName() + " left.", null);
                    return;
                }
                if (!side.affords()) {
                    cancel(side.player.getName() + " doesn't have what they offered anymore.", null);
                    return;
                }
            }
            end();
            List<ItemStack> firstGave = first.offered(), secondGave = second.offered();
            keep(first.player, List.of());
            keep(second.player, List.of());
            pay(first, second);
            pay(second, first);
            for (ItemStack item : firstGave) give(second.player, item);
            for (ItemStack item : secondGave) give(first.player, item);
            // both files now, so a crash can't undo only one half
            first.player.saveData();
            second.player.saveData();

            Bukkit.getLogger().info("[trade] " + gave(first, firstGave) + " to " + second.player.getName() + " for " + gave(second, secondGave));
            for (Side side : new Side[]{first, second}) {
                Side other = other(side);
                close(side);
                SkriptBridge.call("tradeCompleted", side.player, other.player, side.money, side.beacons, other.money, other.beacons,
                        types(side == first ? firstGave : secondGave), types(side == first ? secondGave : firstGave));
            }
        }

        private static void pay(Side from, Side to) {
            for (String currency : List.of("money", "beacons")) {
                double amount = from.offer(currency);
                if (amount <= 0) continue;
                SkriptBridge.add(currency + "::" + from.player.getUniqueId(), -amount);
                SkriptBridge.add(currency + "::" + to.player.getUniqueId(), amount);
            }
        }

        private static String gave(Side side, List<ItemStack> items) {
            List<String> names = new ArrayList<>();
            for (ItemStack item : items) names.add(item.getAmount() + "x " + net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(item.effectiveName()));
            return side.player.getName() + ": $" + String.format("%,.0f", side.money) + ", " + (long) side.beacons + " beacons, " + names;
        }
    }

    // ---------- for scripts ----------

    /** both must be free (tradeCanStart in the script) */
    public static boolean start(Player first, Player second) {
        if (!first.isOnline() || !second.isOnline() || first.getUniqueId().equals(second.getUniqueId()) || of(first) != null || of(second) != null) return false;
        // anything left from a crash goes back first, so only this trade's is ever kept
        giveBack(first);
        giveBack(second);
        Trade trade = new Trade(first, second);
        TRADES.put(first.getUniqueId(), trade);
        TRADES.put(second.getUniqueId(), trade);
        for (Side side : new Side[]{trade.first, trade.second}) {
            trade.open(side);
            sound(side.player, "block.chest.open", 1.2);
        }
        return true;
    }

    private static Trade of(Player player) {
        return TRADES.get(player.getUniqueId());
    }

    /** the trade they're in, or null */
    public static String id(Player player) {
        Trade trade = of(player);
        return trade == null ? null : trade.id;
    }

    /** back to the menu. id: only if it's still that trade */
    public static void open(Player player, String id) {
        Trade trade = of(player);
        if (trade != null && (id == null || id.equals(trade.id))) trade.open(trade.side(player));
    }

    public static void cancel(Player player, String reason) {
        Trade trade = of(player);
        if (trade != null) trade.cancel(reason, null);
    }

    /** the amount they typed, null if it isn't one. shows the dialog again if it's no good, otherwise the menu */
    public static void amount(Player player, String id, String currency, Number typed) {
        Trade trade = of(player);
        if (trade == null || !trade.id.equals(id) || !currency.equals("money") && !currency.equals("beacons")) return;
        Side side = trade.side(player);
        double amount = typed == null ? Double.NaN : Math.floor(typed.doubleValue());
        if (!Double.isFinite(amount) || amount < 0) trade.dialog(side, currency, "invalid");
        else if (amount > balance(player, currency)) trade.dialog(side, currency, "too much");
        else {
            trade.amount(side, currency, amount);
            trade.open(side);
        }
    }

    /** offers what's in a slot of their inventory, like clicking it */
    public static boolean offerSlot(Player player, int slot) {
        Trade trade = of(player);
        return trade != null && slot >= 0 && slot < 36 && trade.offer(trade.side(player), slot);
    }

    public static void toggleReady(Player player) {
        Trade trade = of(player);
        if (trade != null) trade.toggleReady(trade.side(player));
    }

    public static boolean ready(Player player) {
        Trade trade = of(player);
        return trade != null && trade.side(player).ready;
    }

    /** milliseconds since an offer changed */
    public static long quietFor(Player player) {
        Trade trade = of(player);
        return trade == null ? 0 : System.currentTimeMillis() - trade.changedAt;
    }

    // ---------- clicks ----------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null) return;
        Trade trade = of(player);
        if (trade == null || trade.side(player).menu != menu) return;
        ClickType click = event.getClick();
        // a double click already came as two clicks
        if (click != ClickType.LEFT && click != ClickType.RIGHT && click != ClickType.SHIFT_LEFT && click != ClickType.SHIFT_RIGHT) return;
        Side side = trade.side(player);
        int slot = event.getSlot();
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            if (slot >= 0 && slot < 36) trade.offer(side, slot);
            return;
        }
        if (slot % 9 < 4 && slot / 9 < 5) trade.takeBack(side, slot / 9 * 4 + slot % 9);
        else if (slot == READY) trade.toggleReady(side);
        else if (slot == MONEY || slot == BEACONS) {
            String currency = slot == MONEY ? "money" : "beacons";
            if (click.isRightClick()) trade.amount(side, currency, 0);
            else trade.dialog(side, currency, "");
        } else if (slot == CANCEL) trade.cancel(player.getName() + " cancelled the trade.", null);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menu) event.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Menu menu) || !(event.getPlayer() instanceof Player player)) return;
        Trade trade = of(player);
        // something else opening over it (the dialog too) isn't leaving the trade: /trade brings it back
        if (trade == null || trade.side(player).menu != menu || trade.side(player).dialog != 0 || event.getReason() == InventoryCloseEvent.Reason.OPEN_NEW) return;
        trade.cancel(player.getName() + " closed the trade.", null);
    }

    // ---------- leaving ----------

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer(), event.getPlayer().getName() + " left.");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Trade trade = of(event.getPlayer());
        // given now it would be lost with their inventory
        if (trade != null) trade.cancel(event.getPlayer().getName() + " died.", trade.side(event.getPlayer()).player);
    }

    private static void giveBackLater(Player player, int ticks) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline() && !player.isDead() && of(player) == null) giveBack(player);
        }, ticks);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        giveBackLater(event.getPlayer(), 1);
    }

    /** from a crash */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        giveBackLater(event.getPlayer(), 20);
    }
}
