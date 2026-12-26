package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;

/**
 * Brings every item in an inventory up to date with the enchants as they are now ({@link ItemLore}).
 * <p>
 * Items are copied on the main thread, rebuilt on one other thread, and put back on the main thread only where the
 * slot still holds exactly what was copied: an item that was moved, split, sold or changed meanwhile is never written
 * over, so nothing is duplicated or lost. Those are looked at again a second later.
 */
public final class ItemUpdates implements Listener {
    /** how often items that kept changing are tried again, and how long after (ticks) */
    private static final int TRIES = 3, AGAIN = 20;
    /** a player's inventory, armor and offhand */
    private static final int OWN_SLOTS = 41;

    private static Plugin plugin;
    private static ExecutorService worker;
    /** players whose inventory is being updated. true: asked for again meanwhile */
    private static final Map<UUID, Boolean> BUSY = new HashMap<>();

    private ItemUpdates() {}

    private static final class Slot {
        final int index;
        final ItemStack copy;
        ItemLore.Rebuilt rebuilt = ItemLore.Rebuilt.LATER;

        Slot(int index, ItemStack copy) {
            this.index = index;
            this.copy = copy;
        }
    }

    private record Job(Inventory inventory, Player player, boolean own, int tries, List<Slot> slots) {}

    public static void enable(Plugin owner) {
        plugin = owner;
        worker = Executors.newSingleThreadExecutor(run -> {
            Thread thread = new Thread(run, "beans item updates");
            thread.setDaemon(true);
            return thread;
        });
        Bukkit.getPluginManager().registerEvents(new ItemUpdates(), owner);
    }

    /** nothing is lost by stopping halfway: items only change when they're put back */
    public static void disable() {
        if (worker != null) worker.shutdownNow();
        BUSY.clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        update(event.getPlayer().getInventory(), event.getPlayer());
    }

    /** player: whose binds and settings the lore goes by, null for whoever holds the inventory. main thread */
    public static void update(Inventory inventory, Player player) {
        if (player == null && inventory.getHolder(false) instanceof HumanEntity holder && holder instanceof Player holding) player = holding;
        boolean own = player != null && inventory.equals(player.getInventory());
        // one at a time for a player. asked for again meanwhile: once more after it
        if (own && BUSY.putIfAbsent(player.getUniqueId(), false) != null) {
            BUSY.put(player.getUniqueId(), true);
            return;
        }
        start(inventory, player, own, 0);
    }

    private static void start(Inventory inventory, Player player, boolean own, int tries) {
        List<Slot> slots = new ArrayList<>();
        int size = own ? OWN_SLOTS : inventory.getSize();
        for (int i = 0; i < size; i++) {
            ItemStack item = inventory.getItem(i);
            if (item == null || item.isEmpty()) continue;
            if (Books.typeOf(item.getType()) != null || Books.isBook(item)) slots.add(new Slot(i, item.clone()));
        }
        Job job = new Job(inventory, player, own, tries, slots);
        if (slots.isEmpty()) {
            finish(job, false);
            return;
        }
        try {
            worker.execute(() -> {
                for (Slot slot : slots) rebuild(slot, player);
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> putBack(job));
            });
        } catch (RejectedExecutionException stopping) {
            BUSY.clear();
        }
    }

    private static void rebuild(Slot slot, Player player) {
        try {
            slot.rebuilt = ItemLore.update(slot.copy, player);
        } catch (RuntimeException failed) {
            // left as it is, and the rest still go through
            slot.rebuilt = ItemLore.Rebuilt.SAME;
            Bukkit.getLogger().log(Level.WARNING, "[beans] an item's lore couldn't be updated", failed);
        }
    }

    private static void putBack(Job job) {
        Player player = job.player;
        boolean missed = false, faded = false;
        if (player == null || player.isOnline()) {
            for (Slot slot : job.slots) {
                ItemStack now = job.inventory.getItem(slot.index);
                if (now == null || !now.equals(slot.copy)) {
                    missed = true;
                    continue;
                }
                // what has to be done here: a new ascended number, an enchant that's gone
                if (slot.rebuilt.later()) rebuild(slot, player);
                ItemStack made = slot.rebuilt.item();
                if (made != null) {
                    job.inventory.setItem(slot.index, made.isEmpty() ? null : made);
                    if (player != null) for (ItemLore.Faded each : slot.rebuilt.faded()) {
                        faded = true;
                        each.tell(player);
                    }
                }
                // the real copy of an ultimate in their own inventory makes them its wielder
                if (job.own && holdsUltimate(slot.copy)) SkriptBridge.call("ultimateHandOver", player, new ch.njol.skript.aliases.ItemType(slot.copy));
            }
            if (faded) Enchants.cache(player);
        }
        finish(job, missed);
    }

    private static boolean holdsUltimate(ItemStack item) {
        String stored = DataTags.text(item, "stored_custom_enchantment");
        if (stored != null) return Enchants.definition(stored).ultimate;
        for (String name : Enchants.on(item).keySet()) if (Enchants.definition(name).ultimate) return true;
        return false;
    }

    private static void finish(Job job, boolean missed) {
        boolean online = job.player == null || job.player.isOnline();
        if (online && missed && job.tries < TRIES && !(job.own && Boolean.TRUE.equals(BUSY.get(job.player.getUniqueId())))) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> start(job.inventory, job.player, job.own, job.tries + 1), AGAIN);
            return;
        }
        if (job.own && Boolean.TRUE.equals(BUSY.remove(job.player.getUniqueId())) && online) update(job.inventory, job.player);
    }
}
