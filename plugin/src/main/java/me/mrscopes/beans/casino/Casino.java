package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The casino (slots, blackjack, roulette, coinflip, minesweeper): the games, their chest menus and their tables
 * in the world (made of packets, see {@link Table}). The scripts in scripts/casino keep the settings
 * (odds, payouts, bets), the commands and the money ({money::<uuid>}); this runs the games.
 * Main thread only.
 */
public final class Casino {
    static Plugin plugin;
    private static BukkitTask ticker;

    private Casino() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new CasinoEvents(), owner);
        ticker = Bukkit.getScheduler().runTaskTimer(owner, Casino::tick, 1, 1);
    }

    /** server stop / plugin reload (the scripts normally close it all first, as they unload) */
    public static void disable() {
        closeAll();
        if (ticker != null) ticker.cancel();
    }

    /**
     * Every game ends: spins and hands in progress are refunded, tables come down, the chest menus
     * close. For the scripts' "on unload" (they go before the plugin does).
     */
    public static void closeAll() {
        Slots.closeAll();
        Blackjack.closeAll();
        Roulette.closeAll();
        Coinflip.closeAll();
        Minesweeper.closeAll();
    }

    /** reset() in core.sk: every game of theirs ends the way logging off ends it */
    public static void reset(Player player) {
        player.closeInventory();
        Slots.quit(player);
        Blackjack.quit(player);
        Blackjack.forgetShoe(player);
        Roulette.quit(player);
        Minesweeper.quit(player);
    }

    private static void tick() {
        Table.tickAll();
    }

    // ---------- settings ----------

    static double minBet() {
        return SkriptBridge.number(SkriptBridge.get("-casino min bet"), 10);
    }

    /** 0: no cap */
    static double maxBet() {
        return SkriptBridge.number(SkriptBridge.get("-casino max bet"), 0);
    }

    static boolean overMax(double amount) {
        double max = maxBet();
        return max > 0 && amount > max;
    }

    /** the "spawn" bound (in spawn the games come as tables, anywhere else as chest menus) */
    static boolean inSpawn(Player player) {
        return SkriptBridge.has("casinoInSpawn") && Boolean.TRUE.equals(SkriptBridge.callValue("casinoInSpawn", player));
    }

    // ---------- money ----------

    static double balance(OfflinePlayer player) {
        return SkriptBridge.number(SkriptBridge.get("money::" + SkriptBridge.key(player)), 0);
    }

    static void addMoney(OfflinePlayer player, double amount) {
        if (amount == 0) return;
        double total = balance(player) + amount;
        // whole amounts stay whole numbers, like "add" in a script leaves them
        Object value = total == Math.rint(total) && Math.abs(total) < 9.0E15 ? (Object) (long) total : (Object) total;
        SkriptBridge.set("money::" + SkriptBridge.key(player), value);
    }

    static void takeMoney(OfflinePlayer player, double amount) {
        addMoney(player, -amount);
    }

    /** wagered = what they put in, returned = what they got back (0 on a loss): casinoStat in _casino.sk */
    static void stat(OfflinePlayer player, String game, double wagered, double returned) {
        if (SkriptBridge.has("casinoStat")) SkriptBridge.call("casinoStat", player, game, number(wagered), number(returned));
    }

    private static Number number(double value) {
        return value == Math.rint(value) && Math.abs(value) < 9.0E15 ? (Number) (long) value : (Number) value;
    }

    // ---------- text ----------

    private static final String[][] SUFFIXES = {{"QT", "18"}, {"Q", "15"}, {"T", "12"}, {"B", "9"}, {"M", "6"}, {"k", "3"}};

    /** kNumber in utilities.sk: 1500 → "1.5k" (2 decimals at most, like the scripts print numbers) */
    static String kNumber(double number) {
        for (String[] suffix : SUFFIXES) {
            double size = Math.pow(10, Integer.parseInt(suffix[1]));
            if (number >= size) return plain(number / size) + suffix[0];
        }
        return plain(number);
    }

    /** a number the way Skript prints it: at most 2 decimals, no trailing zeros */
    static String plain(double number) {
        double rounded = Math.round(number * 100) / 100.0;
        if (rounded == Math.rint(rounded) && Math.abs(rounded) < 9.0E15) return Long.toString((long) rounded);
        String text = Double.toString(rounded);
        if (text.contains("E")) text = new java.math.BigDecimal(rounded).stripTrailingZeros().toPlainString();
        return text;
    }

    static String money(double amount) {
        return "$" + kNumber(amount);
    }

    static String signed(double amount) {
        return amount >= 0 ? "&a+$" + kNumber(amount) : "&c-$" + kNumber(Math.abs(amount));
    }

    static Component text(String text) {
        return Texts.parse(text);
    }

    static void message(Player player, String text) {
        player.sendMessage(text(text));
    }

    static void actionBar(Player player, String text) {
        player.sendActionBar(text(text));
    }

    static void subtitle(Player player, String text, int seconds) {
        player.showTitle(Title.title(Component.empty(), text(text),
                Title.Times.times(Duration.ofMillis(500), Duration.ofSeconds(seconds), Duration.ofSeconds(1))));
    }

    static void broadcast(String text) {
        Bukkit.broadcast(text(text));
    }

    static void sound(Player player, String sound, float volume, float pitch) {
        player.playSound(player.getLocation(), sound, SoundCategory.MASTER, volume, pitch);
    }

    // ---------- items ----------

    /** a menu item: name and lore are script-style text ("&a&lSPIN") */
    static ItemStack item(Material material, String name, String... lore) {
        return item(new ItemStack(material), name, List.of(lore));
    }

    static ItemStack item(ItemStack base, String name, List<String> lore) {
        ItemStack item = base.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        meta.displayName(plainText(name));
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) lines.add(plainText(line));
        meta.lore(lines);
        item.setItemMeta(meta);
        return item;
    }

    /** not italic (item names and lore are, unless told otherwise) */
    private static Component plainText(String text) {
        return text(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /** a pane with no tooltip, for the empty slots */
    static ItemStack filler(Material pane) {
        ItemStack item = new ItemStack(pane);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setHideTooltip(true);
            item.setItemMeta(meta);
        }
        return item;
    }

    static ItemStack head(OfflinePlayer owner) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        meta.setOwningPlayer(owner);
        head.setItemMeta(meta);
        return head;
    }

    static String name(OfflinePlayer player) {
        String name = player.getName();
        return name == null ? "?" : name;
    }

    // ---------- reading settings the scripts set ----------

    /** a script's list ("-roulette chips::*") in order, as numbers */
    static List<Double> numbers(String list) {
        List<Double> values = new ArrayList<>();
        for (Object value : SkriptBridge.list(list).values()) values.add(SkriptBridge.number(value, 0));
        return values;
    }

    static List<Object> values(String list) {
        return new ArrayList<>(SkriptBridge.list(list).values());
    }

    static Map<String, Object> map(String list) {
        return SkriptBridge.list(list);
    }

    static String string(Object value) {
        return value == null ? "" : value instanceof String text ? text : ch.njol.skript.registrations.Classes.toString(value);
    }

    /** an item a script stored (an item type gives one of its items) */
    static ItemStack stack(Object value) {
        if (value instanceof ItemStack item) return item.clone();
        if (value instanceof ch.njol.skript.aliases.ItemType type) return type.getRandom();
        return new ItemStack(Material.BARRIER);
    }
}
