package me.mrscopes.beans.enchantments;

import io.papermc.paper.command.brigadier.Commands;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;

/** Books can't be used as tools, drag one onto an item to put it on, and /quicksell. */
public final class BookEvents implements Listener {
    private static Plugin plugin;

    private BookEvents() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new BookEvents(), owner);
    }

    public static void commands(Commands commands) {
        commands.register(Commands.literal("quicksell").executes(context -> {
            if (context.getSource().getExecutor() instanceof Player player) openQuicksell(player);
            return 1;
        }).build(), "Sell enchant books for money and dust.", List.of("sellenchantments"));
    }

    // ---------- books aren't tools ----------

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL) return;
        if (Books.isBook(event.getItem())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onHit(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && Books.isBook(player.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
        }
    }

    // ---------- drag a book onto an item ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getClickedInventory() instanceof PlayerInventory)) return;
        if (event.getView().getTopInventory().getHolder() instanceof Quicksell) return;
        ItemStack cursor = event.getCursor();
        ItemStack target = event.getCurrentItem();
        if (cursor.isEmpty() || target == null || target.isEmpty()) return;
        if (!Books.isBook(cursor)) return;
        if (!DataTags.has(cursor, "stored_custom_enchantment") && !DataTags.has(cursor, "stored_vanilla_enchantment")) return;
        event.setCancelled(true);
        ItemStack result = Books.apply(player, cursor, target, null);
        if (result == null) return;
        event.setCurrentItem(result);
        ItemStack left = cursor.clone();
        left.setAmount(cursor.getAmount() - 1);
        player.setItemOnCursor(left.getAmount() <= 0 ? null : left);
    }

    // ---------- quicksell ----------

    private static final class Quicksell implements InventoryHolder {
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static void openQuicksell(Player player) {
        Quicksell holder = new Quicksell();
        holder.inventory = Bukkit.createInventory(holder, 54, Component.text("Sell Enchantments"));
        ItemStack pane = named(new ItemStack(Material.BLACK_STAINED_GLASS_PANE), " ", List.of());
        for (int slot = 0; slot < 9; slot++) holder.inventory.setItem(slot, pane);
        holder.inventory.setItem(4, button(player, holder.inventory));
        player.openInventory(holder.inventory);
    }

    private static ItemStack named(ItemStack item, String name, List<String> lore) {
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Books.component(name));
        List<Component> lines = new ArrayList<>();
        for (String line : lore) lines.add(Books.component(line));
        meta.lore(lines);
        item.setItemMeta(meta);
        return item;
    }

    /** false for a faded ultimate book (anything else sells as usual) */
    static boolean sellable(ItemStack item) {
        String stored = DataTags.text(item, "stored_custom_enchantment");
        if (stored == null || !Books.ultimate(stored)) return true;
        Object token = DataTags.get(item, "ultimate_token");
        return Boolean.TRUE.equals(SkriptBridge.callValue("ultimateCurrent", stored, token == null ? null : String.valueOf(token)));
    }

    private static List<ItemStack> books(Inventory inventory) {
        List<ItemStack> books = new ArrayList<>();
        for (int slot = 9; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item != null && !item.isEmpty()) books.add(item);
        }
        return books;
    }

    private static double[] value(Inventory inventory) {
        double money = 0, dust = 0;
        for (ItemStack item : books(inventory)) {
            Long level = DataTags.number(item, "stored_level");
            String stored = DataTags.text(item, "stored_custom_enchantment");
            if (level == null || stored == null || !sellable(item)) continue;
            money += Books.moneyValue(stored, level) * item.getAmount();
            dust += Books.dustValue(stored, level) * item.getAmount();
        }
        return new double[]{money, dust};
    }

    private static List<String> ultimates(Inventory inventory) {
        List<String> found = new ArrayList<>();
        for (ItemStack item : books(inventory)) {
            String ultimate = SkriptBridge.callText("ultimateIn", item);
            if (!ultimate.isEmpty()) found.add(ultimate);
        }
        return found;
    }

    private static List<String> ascended(Inventory inventory) {
        List<String> found = new ArrayList<>();
        for (ItemStack item : books(inventory)) {
            for (Object display : SkriptBridge.callValues("ascendedIn", item)) found.add(String.valueOf(display));
        }
        return found;
    }

    private static ItemStack button(Player player, Inventory inventory) {
        double[] value = value(inventory);
        List<String> lore = new ArrayList<>(List.of(
                "&7Money Value: &b$" + Books.number(value[0]),
                "&7Dust: &f" + Books.dustSprite() + Books.number(value[1])));
        List<String> ultimates = ultimates(inventory);
        List<String> ascended = ascended(inventory);
        boolean warn = !ultimates.isEmpty() || !ascended.isEmpty();
        boolean confirming = warn && Boolean.TRUE.equals(SkriptBridge.callValue("ultimateConfirming", player, "quicksell"));
        for (String ultimate : ultimates) lore.add("&c⚠ " + Books.display(ultimate, 1, null, 0) + " &cgoes back to the pool!");
        for (String display : ascended) lore.add("&c⚠ " + display + " &cis ascended!");
        return confirming
                ? named(new ItemStack(Material.RED_STAINED_GLASS_PANE), "&c&lCLICK AGAIN TO CONFIRM", lore)
                : named(new ItemStack(Material.EMERALD), "&a&lCLICK TO SELL!", lore);
    }

    @EventHandler
    public void onQuicksellClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Quicksell holder)) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory inventory = holder.inventory;
        if (event.getClickedInventory() == inventory && event.getSlot() < 9) {
            event.setCancelled(true);
            if (event.getSlot() == 4) sell(player, inventory);
            return;
        }
        // the value shows once the click has gone through
        Bukkit.getScheduler().runTask(plugin, () -> refresh(player, inventory));
    }

    @EventHandler
    public void onQuicksellDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Quicksell holder)) return;
        for (int slot : event.getRawSlots()) {
            if (slot < 9) {
                event.setCancelled(true);
                return;
            }
        }
        if (event.getWhoClicked() instanceof Player player) Bukkit.getScheduler().runTask(plugin, () -> refresh(player, holder.inventory));
    }

    private static void refresh(Player player, Inventory inventory) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Quicksell)) return;
        inventory.setItem(4, button(player, inventory));
    }

    private static void sell(Player player, Inventory inventory) {
        if ((!ultimates(inventory).isEmpty() || !ascended(inventory).isEmpty())
                && !Boolean.TRUE.equals(SkriptBridge.callValue("ultimateConfirm", player, "quicksell"))) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1, 0.8f);
            refresh(player, inventory);
            return;
        }
        double money = 0, dust = 0;
        List<String> sold = new ArrayList<>();
        for (int slot = 9; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.isEmpty()) continue;
            Long level = DataTags.number(item, "stored_level");
            if (level == null) continue;
            String stored = DataTags.text(item, "stored_custom_enchantment");
            if (stored != null && sellable(item)) {
                money += Books.moneyValue(stored, level) * item.getAmount();
                dust += Books.dustValue(stored, level) * item.getAmount();
                // selling the real copy of an ultimate puts it back in the pool
                if (Books.ultimate(stored)) sold.add(stored);
            }
            inventory.setItem(slot, null);
        }
        String key = SkriptBridge.key(player);
        add("money::" + key, money);
        add("dust::" + key, dust);
        player.sendMessage(Texts.parse("You sold your enchantments for &f$" + Books.number(money) + " &7and &f"
                + Books.dustSprite() + Books.number(dust) + "&7."));
        player.closeInventory();
        for (String ultimate : sold) SkriptBridge.call("ultimateRelease", ultimate, player.getName() + " sold it");
    }

    /** sells one book for what /quicksell gives: what they got, as text */
    public static String sellOne(Player player, ItemStack book) {
        String enchantment = DataTags.text(book, "stored_custom_enchantment");
        long level = DataTags.number(book, "stored_level");
        double money = Books.moneyValue(enchantment, level), dust = Books.dustValue(enchantment, level);
        String key = SkriptBridge.key(player);
        add("money::" + key, money);
        add("dust::" + key, dust);
        return Books.moneySprite() + Books.number(money) + " " + Books.dustSprite() + Books.number(dust);
    }

    /** adds to a number variable, kept a whole number when it is one */
    static void add(String variable, double amount) {
        double total = SkriptBridge.number(SkriptBridge.get(variable), 0) + amount;
        SkriptBridge.set(variable, total == Math.rint(total) ? (Object) (long) total : (Object) total);
    }

    @EventHandler
    public void onQuicksellClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof Quicksell holder)) return;
        if (!(event.getPlayer() instanceof Player player)) return;
        for (ItemStack item : books(holder.inventory)) {
            if (SkriptBridge.has("giveORvaultORdrop")) SkriptBridge.call("giveORvaultORdrop", player, item);
            else for (ItemStack left : player.getInventory().addItem(item).values()) player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
        holder.inventory.clear();
    }
}
