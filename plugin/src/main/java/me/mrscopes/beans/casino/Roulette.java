package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * European roulette (one zero). Chips go on spots, nothing is charged until the spin. The wheel,
 * the chips and the spots with their payouts are set in casino/roulette.sk. In spawn it's a table
 * with a wheel in front of them ({@link RouletteTable}), anywhere else a chest menu. Main thread only.
 */
final class Roulette {
    private static final Map<UUID, Roulette> GAMES = new HashMap<>();

    record Spot(int slot, String key, ItemStack item, String name, String type, int arg, double multiplier, String description) {}

    /** what roulette.sk set, read when they open it */
    static final class Settings {
        final Set<Integer> reds = new HashSet<>();
        final List<Integer> wheel = new ArrayList<>();
        List<Double> chips = new ArrayList<>();
        int defaultChip = 1;
        final Map<String, Spot> spots = new LinkedHashMap<>();
        final Map<Integer, String> slots = new HashMap<>();

        static Settings read() {
            Settings settings = new Settings();
            for (double red : Casino.numbers("-roulette reds::*")) settings.reds.add((int) red);
            for (double pocket : Casino.numbers("-roulette wheel::*")) settings.wheel.add((int) pocket);
            settings.chips = Casino.numbers("-roulette chips::*");
            if (settings.chips.isEmpty()) settings.chips.add(10.0);
            settings.defaultChip = (int) SkriptBridge.number(SkriptBridge.get("-roulette default chip"), 1);
            for (Map.Entry<String, Object> entry : Casino.map("-roulette slots::*").entrySet()) {
                String key = Casino.string(entry.getValue());
                String base = "-roulette spot::" + key + "::";
                int slot = Integer.parseInt(entry.getKey());
                settings.spots.put(key, new Spot(slot, key, Casino.stack(SkriptBridge.get(base + "item")),
                        Casino.string(SkriptBridge.get(base + "name")), Casino.string(SkriptBridge.get(base + "type")),
                        (int) SkriptBridge.number(SkriptBridge.get(base + "arg"), 0), SkriptBridge.number(SkriptBridge.get(base + "multiplier"), 0),
                        Casino.string(SkriptBridge.get(base + "description"))));
                settings.slots.put(slot, key);
            }
            return settings;
        }

        String color(int number) {
            if (number == 0) return "green";
            return reds.contains(number) ? "red" : "black";
        }

        String pocketName(int number) {
            return switch (color(number)) {
                case "green" -> "&a&l0";
                case "red" -> "&c&l" + number;
                default -> "&7&l" + number;
            };
        }

        ItemStack pocket(int number) {
            String color = color(number);
            Material material = color.equals("green") ? Material.LIME_CONCRETE : color.equals("red") ? Material.RED_CONCRETE : Material.BLACK_CONCRETE;
            ItemStack item = Casino.item(material, pocketName(number), "&7" + capital(color));
            if (number > 0) item.setAmount(number);
            return item;
        }

        boolean wins(String key, int result) {
            Spot spot = spots.get(key);
            if (spot == null) return false;
            if (spot.type.equals("number")) return result == spot.arg;
            // every outside bet loses on 0
            if (result == 0) return false;
            return switch (spot.type) {
                case "red" -> reds.contains(result);
                case "black" -> !reds.contains(result);
                case "odd" -> result % 2 == 1;
                case "even" -> result % 2 == 0;
                case "low" -> result <= 18;
                case "high" -> result >= 19;
                case "dozen" -> result > 12 * (spot.arg - 1) && result <= 12 * spot.arg;
                case "col" -> (result - 1) % 3 + 1 == spot.arg;
                default -> false;
            };
        }

        /** where {@code result} sits on the wheel, 1 based */
        int wheelIndex(int result) {
            int index = wheel.indexOf(result);
            return index < 0 ? 1 : index + 1;
        }
    }

    static String capital(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    final Player player;
    Settings settings;
    Integer chip;
    final Map<String, Double> bets = new LinkedHashMap<>(), last = new LinkedHashMap<>();
    final List<Integer> history = new ArrayList<>();
    boolean spinning, paid;
    int result, round;
    double spinTotal;
    String mode;
    RouletteTable table;
    Gui gui;
    SpinGui spinGui;

    private Roulette(Player player) {
        this.player = player;
    }

    // ---------- from roulette.sk ----------

    static void open(Player player) {
        Roulette game = GAMES.computeIfAbsent(player.getUniqueId(), uuid -> new Roulette(player));
        if (game.spinning) {
            if ("gui".equals(game.mode) && game.spinGui != null) game.spinGui.open();
            else Casino.message(player, "&cWait for the ball to land first.");
            return;
        }
        game.settings = Settings.read();
        if (game.chip == null) game.chip = game.settings.defaultChip;
        // in spawn a whole table in front of them, anywhere else the menu
        if (Casino.inSpawn(player)) {
            if (game.table != null) game.table.close(true);
            game.table = RouletteTable.create(game);
            if (game.table != null) {
                game.mode = "table";
                game.render();
                game.table.flush();
                return;
            }
            Casino.message(player, "&8[&cRoulette&8] &7There's no room for a table here, opening the menu instead.");
        }
        if (game.table != null) {
            game.table.close(true);
            game.table = null;
        }
        game.mode = "gui";
        if (game.gui == null) game.gui = new Gui(game);
        game.render();
        game.gui.open();
    }

    static void quit(Player player) {
        Roulette game = GAMES.remove(player.getUniqueId());
        if (game == null) return;
        if (game.spinning) game.settle();
        if (game.table != null) game.table.close(false);
        game.round++;
    }

    static void closeAll() {
        for (Roulette game : new ArrayList<>(GAMES.values())) {
            if (game.spinning && !game.paid) {
                game.paid = true;
                game.spinning = false;
                Casino.addMoney(game.player, game.spinTotal);
                Casino.message(game.player, "&8[&cRoulette&8] &7Your spin was refunded (&f$" + Casino.plain(game.spinTotal) + "&7) because the casino reloaded.");
            }
            game.round++;
            boolean open = (game.gui != null && game.gui.isOpen()) || (game.spinGui != null && game.spinGui.isOpen());
            if (game.table != null) game.table.close(true);
            if (open) game.player.closeInventory();
        }
        GAMES.clear();
    }

    // ---------- betting ----------

    double total() {
        double total = 0;
        for (double bet : bets.values()) total += bet;
        return total;
    }

    double lastTotal() {
        double total = 0;
        for (double bet : last.values()) total += bet;
        return total;
    }

    double chipValue() {
        int index = Math.max(1, Math.min(chip == null ? settings.defaultChip : chip, settings.chips.size()));
        return settings.chips.get(index - 1);
    }

    /** how: add, remove or clear */
    void changeBet(String key, String how) {
        if (spinning) return;
        double chipValue = chipValue();
        double bet = bets.getOrDefault(key, 0.0);
        switch (how) {
            case "clear" -> {
                bets.remove(key);
                Casino.sound(player, "minecraft:block.wooden_button.click_off", 1, 0.8f);
            }
            case "remove" -> {
                if (bet <= 0) return;
                if (bet - chipValue > 0) bets.put(key, bet - chipValue);
                else bets.remove(key);
                Casino.sound(player, "minecraft:block.wooden_button.click_off", 1, 1.2f);
            }
            default -> {
                double newTotal = total() + chipValue;
                if (newTotal > Casino.balance(player)) {
                    Casino.actionBar(player, "&cYou can't afford another " + Casino.money(chipValue) + " chip.");
                    Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.5f);
                    return;
                }
                if (Casino.overMax(newTotal)) {
                    Casino.actionBar(player, "&cThe table limit is " + Casino.money(Casino.maxBet()) + ".");
                    return;
                }
                bets.put(key, bet + chipValue);
                Casino.sound(player, "minecraft:block.stone_button.click_on", 1, 1.5f);
                Casino.sound(player, "minecraft:block.chain.hit", 0.6f, 1.6f);
            }
        }
        render();
    }

    void chipStep(int direction) {
        int index = chip == null ? settings.defaultChip : chip;
        chip = Math.max(1, Math.min(index + direction, settings.chips.size()));
        Casino.sound(player, "minecraft:block.note_block.hat", 1, (float) (1 + chip * 0.1));
        render();
    }

    void rebet() {
        if (spinning) return;
        double lastTotal = lastTotal();
        if (lastTotal <= 0) return;
        if (lastTotal > Casino.balance(player)) {
            Casino.message(player, "&cYou can't afford your last bets (&f" + Casino.money(lastTotal) + "&c).");
            return;
        }
        bets.clear();
        bets.putAll(last);
        Casino.sound(player, "minecraft:block.stone_button.click_on", 1, 1.5f);
        render();
    }

    void clear() {
        if (spinning) return;
        bets.clear();
        Casino.sound(player, "minecraft:block.wooden_button.click_off", 1, 0.8f);
        render();
    }

    // ---------- spinning ----------

    void spin() {
        double total = total();
        if (total <= 0) {
            Casino.message(player, "&cPlace some chips on the board first.");
            return;
        }
        if (Casino.balance(player) < total) {
            Casino.message(player, "&cYou don't have enough money to cover your bets.");
            return;
        }
        Casino.takeMoney(player, total);
        last.clear();
        last.putAll(bets);
        result = ThreadLocalRandom.current().nextInt(37);
        round++;
        spinTotal = total;
        paid = false;
        spinning = true;

        if ("table".equals(mode) && table != null && !table.closed()) {
            table.spin();
            return;
        }
        spinGui = new SpinGui(this);
        spinGui.start();
    }

    /** pays the spin exactly once (also when they close it or leave mid-spin). What came back */
    double settle() {
        if (!spinning || paid) return 0;
        paid = true;
        spinning = false;
        double returned = 0;
        List<String> winners = new ArrayList<>();
        for (Map.Entry<String, Double> bet : bets.entrySet()) {
            if (!settings.wins(bet.getKey(), result)) continue;
            Spot spot = settings.spots.get(bet.getKey());
            double won = bet.getValue() * spot.multiplier;
            returned += won;
            winners.add(spot.name + " &a+" + Casino.money(won));
        }
        bets.clear();
        if (returned > 0) Casino.addMoney(player, returned);
        double net = returned - spinTotal;
        Casino.stat(player, "roulette", spinTotal, returned);
        history.addFirst(result);
        while (history.size() > 10) history.removeLast();

        String name = settings.pocketName(result) + " " + capital(settings.color(result));
        Casino.message(player, "&8[&cRoulette&8] &7The ball landed on " + name + "&7.");
        if (!winners.isEmpty()) Casino.message(player, "&8[&cRoulette&8] &7Winning bets: " + String.join("&7, ", winners));
        Casino.message(player, "&8[&cRoulette&8] &7Bet &f" + Casino.money(spinTotal) + "&7, got back &f" + Casino.money(returned)
                + " &8(" + Casino.signed(net) + "&8)");
        if (net > 0) {
            Casino.subtitle(player, name + "&7, " + Casino.signed(net), 2);
            Casino.sound(player, "minecraft:entity.player.levelup", 1, 1.2f);
            Casino.sound(player, "minecraft:entity.firework_rocket.twinkle", 1, 1);
        } else if (returned > 0) {
            Casino.subtitle(player, name + "&7, " + Casino.signed(net), 2);
            Casino.sound(player, "minecraft:block.note_block.chime", 1, 1);
        } else {
            Casino.subtitle(player, name + "&7, no winning bets", 2);
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.6f);
        }
        return returned;
    }

    void render() {
        if ("table".equals(mode)) {
            if (table != null && !table.closed()) table.render();
        } else if (gui != null) {
            gui.render();
        }
    }

    // ---------- the betting board ----------

    static final class Gui extends CasinoMenu {
        private final Roulette game;

        Gui(Roulette game) {
            super(game.player, 6, "&8Roulette");
            this.game = game;
        }

        private ItemStack spotItem(Spot spot) {
            double bet = game.bets.getOrDefault(spot.key, 0.0);
            ItemStack base = spot.item;
            // spots with chips on them turn to gold
            if (bet > 0) base = new ItemStack(Material.GOLD_BLOCK, spot.item.getAmount());
            List<String> lore = new ArrayList<>();
            lore.add(spot.description);
            lore.add("&7Pays &f" + Casino.plain(spot.multiplier - 1) + ":1");
            lore.add("");
            if (bet > 0) {
                lore.add("&7Your bet: &e" + Casino.money(bet));
                lore.add("&7Pays out: &a" + Casino.money(bet * spot.multiplier));
                lore.add("");
            }
            lore.add("&eLeft-click &7to add a &f" + Casino.money(game.chipValue()) + " &7chip");
            lore.add("&eRight-click &7to remove a chip");
            lore.add("&eShift-click &7to clear this spot");
            return Casino.item(base, spot.name, lore);
        }

        void render() {
            for (Spot spot : game.settings.spots.values()) set(spot.slot, spotItem(spot));
            double total = game.total(), balance = Casino.balance(player);

            List<String> chips = new ArrayList<>();
            int index = game.chip == null ? game.settings.defaultChip : game.chip;
            for (int i = 1; i <= game.settings.chips.size(); i++) {
                chips.add((i == index ? "&e▶ " : "&8  ") + Casino.money(game.settings.chips.get(i - 1)));
            }
            chips.add("");
            chips.add("&eLeft-click &7for a bigger chip");
            chips.add("&eRight-click &7for a smaller chip");
            set(49, Casino.item(new ItemStack(Material.SUNFLOWER), "&e&lChip: &f" + Casino.money(game.chipValue()), chips));

            if (total > 0) set(50, Casino.item(Material.EMERALD_BLOCK, "&a&lSPIN", "&7Total bet: &f" + Casino.money(total),
                    "&7Balance: &f" + Casino.money(balance), "", "&eClick to spin the wheel!"));
            else set(50, Casino.item(Material.GRAY_CONCRETE, "&7&lSPIN", "&7Place some chips first.", "&7Balance: &f" + Casino.money(balance)));

            double lastTotal = game.lastTotal();
            if (lastTotal > 0) set(51, Casino.item(Material.REPEATER, "&e&lREBET", "&7Place your last bets again.", "&7Total: &f" + Casino.money(lastTotal)));
            else set(51, Casino.filler(Material.BLACK_STAINED_GLASS_PANE));
            set(52, Casino.item(Material.BARRIER, "&c&lCLEAR BETS", "&7Take all your chips off the table."));

            List<String> info = new ArrayList<>(List.of("&7Single number pays &f35:1", "&7Dozens & columns pay &f2:1",
                    "&7Red/Black, Odd/Even, Low/High pay &f1:1", "&8Outside bets lose on 0."));
            if (!game.history.isEmpty()) {
                info.add("");
                info.add("&7Last results &8(newest first)&7:");
                List<String> names = new ArrayList<>();
                for (int pocket : game.history) names.add(game.settings.pocketName(pocket));
                info.add(String.join(" &8| ", names));
            }
            set(53, Casino.item(new ItemStack(Material.BOOK), "&f&lRoulette", info));
        }

        @Override
        void click(int slot, ClickType type) {
            if (game.spinning) return;
            String key = game.settings.slots.get(slot);
            if (key != null) {
                if (type.isShiftClick()) game.changeBet(key, "clear");
                else if (type.isRightClick()) game.changeBet(key, "remove");
                else game.changeBet(key, "add");
                return;
            }
            switch (slot) {
                case 49 -> game.chipStep(type.isRightClick() ? -1 : 1);
                case 50 -> game.spin();
                case 51 -> game.rebet();
                case 52 -> game.clear();
                default -> {}
            }
        }
    }

    /** the spin in the menu: 9 pockets of the wheel scroll past and slow down */
    static final class SpinGui extends CasinoMenu {
        private final Roulette game;
        private int start, steps;

        SpinGui(Roulette game) {
            super(game.player, 3, "&8Roulette - Spinning...");
            this.game = game;
        }

        /** ticks between pockets, by how many are left */
        private static int delay(int remaining) {
            if (remaining > 25) return 1;
            if (remaining > 15) return 2;
            if (remaining > 9) return 3;
            if (remaining > 5) return 4;
            if (remaining > 2) return 6;
            return 9;
        }

        /** the middle slot (13) is wheel position {@code position} */
        private void strip(int position) {
            for (int n = 1; n <= 9; n++) {
                int index = Math.floorMod(position + n - 5, 37);
                set(8 + n, game.settings.pocket(game.settings.wheel.get(index)));
            }
        }

        void start() {
            ItemStack black = Casino.filler(Material.BLACK_STAINED_GLASS_PANE);
            for (int slot = 0; slot < 27; slot++) set(slot, black);
            set(4, Casino.item(Material.YELLOW_STAINED_GLASS_PANE, "&e&l▼", ""));
            set(22, Casino.item(Material.YELLOW_STAINED_GLASS_PANE, "&e&l▲", ""));
            int target = game.settings.wheelIndex(game.result);
            // a random start and enough steps to land exactly on the result
            start = ThreadLocalRandom.current().nextInt(37);
            steps = 55 + Math.floorMod(target - 1 - start - 55, 37);
            strip(start);
            open();
            Casino.sound(player, "minecraft:block.note_block.bell", 1, 0.8f);
            step(game.round, 1);
        }

        private void step(int spinRound, int number) {
            Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
                if (game.round != spinRound || !game.spinning || !player.isOnline()) return;
                strip(start + number);
                Casino.sound(player, "minecraft:block.note_block.hat", 0.7f, (float) (0.6 + 1.2 * number / steps));
                if (number < steps) {
                    step(spinRound, number + 1);
                    return;
                }
                game.settle();
                String color = game.settings.color(game.result);
                Material pane = color.equals("green") ? Material.LIME_STAINED_GLASS_PANE
                        : color.equals("red") ? Material.RED_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE;
                ItemStack lit = Casino.filler(pane);
                for (int slot = 0; slot < 9; slot++) set(slot, lit);
                for (int slot = 18; slot < 27; slot++) set(slot, lit);
                set(4, Casino.item(Material.YELLOW_STAINED_GLASS_PANE, "&e&l▼", ""));
                set(22, Casino.item(Material.YELLOW_STAINED_GLASS_PANE, "&e&l▲", ""));
                Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
                    if (game.round == spinRound && isOpen()) Roulette.open(player);
                }, 50);
            }, delay(steps - number));
        }

        @Override
        void click(int slot, ClickType type) {}

        @Override
        void closed() {
            // skip the animation, still pay out
            if (game.spinning && game.spinGui == this) game.settle();
        }
    }

    // ---------- the table ----------

    static final class RouletteTable extends Table {
        static final double CELL = 0.32, BOARD_X = -1.76, WHEEL_Y = 1.65, WHEEL_RADIUS = 0.9, LINE_HEIGHT = 0.25;
        static final float SPOT_SCALE = 0.45f;
        static final int SPIN_TICKS = 150;
        static final Color RED = rgb(185, 30, 30, 235), BLACK = rgb(25, 25, 25, 235), GREEN = rgb(20, 135, 55, 235),
                PANEL = rgb(0, 0, 0, 120), BUTTON_GREEN = rgb(30, 140, 50, 210), BUTTON_GOLD = rgb(190, 140, 20, 210),
                BUTTON_RED = rgb(170, 35, 35, 210), BUTTON_GRAY = rgb(70, 70, 70, 210);

        /** where a spot sits on the board: y is the tile's bottom edge */
        record Layout(String key, double x, double y, double width, String label, String tile) {}

        static final Map<String, Layout> LAYOUT = layout();

        private static Map<String, Layout> layout() {
            Map<String, Layout> layout = new LinkedHashMap<>();
            double top = -0.05, mid = top - CELL, bottom = top - 2 * CELL;
            for (int n = 1; n <= 36; n++) {
                double x = BOARD_X + (Math.ceil(n / 3.0) - 1) * CELL;
                double y = n % 3 == 0 ? top : n % 3 == 2 ? mid : bottom;
                layout.put("n" + n, new Layout("n" + n, x, y, CELL - 0.03, "&f&l" + n, null));
            }
            layout.put("n0", new Layout("n0", BOARD_X - CELL * 1.25, mid, CELL - 0.03, "&f&l0", "green"));
            double right = BOARD_X + 11 * CELL + CELL * 1.25;
            layout.put("col3", new Layout("col3", right, top, CELL - 0.03, "&f&l2:1", "felt"));
            layout.put("col2", new Layout("col2", right, mid, CELL - 0.03, "&f&l2:1", "felt"));
            layout.put("col1", new Layout("col1", right, bottom, CELL - 0.03, "&f&l2:1", "felt"));
            String[] dozens = {"1st 12", "2nd 12", "3rd 12"};
            for (int i = 1; i <= 3; i++) {
                layout.put("dozen" + i, new Layout("dozen" + i, BOARD_X + (4 * i - 2.5) * CELL, top - 3 * CELL, 4 * CELL - 0.03, "&f&l" + dozens[i - 1], "felt"));
            }
            String[] keys = {"low", "even", "red", "black", "odd", "high"};
            String[] labels = {"1-18", "EVEN", "RED", "BLACK", "ODD", "19-36"};
            for (int i = 1; i <= 6; i++) {
                String tile = i == 3 ? "red" : i == 4 ? "black" : "felt";
                layout.put(keys[i - 1], new Layout(keys[i - 1], BOARD_X + (2 * i - 1.5) * CELL, top - 4 * CELL, 2 * CELL - 0.03, "&f&l" + labels[i - 1], tile));
            }
            return layout;
        }

        private final Roulette game;
        private int ballIndex = 1;
        private final Set<String> highlight = new HashSet<>();
        private String hoverSpot;
        /** the ball's run: ticks into it (0: not spinning) */
        private int spinTick;
        private int spinStart, spinSteps, spinTarget, spinPassed;

        private RouletteTable(Roulette game, Location origin, Vector forward) {
            super(game.player, origin, forward, 12);
            this.game = game;
        }

        static RouletteTable create(Roulette game) {
            Vector forward = snappedForward(game.player);
            Location origin = findOrigin(game.player, forward, new double[]{4.2, 3.7, 3.2}, 0.4, -3.0, 3.0, -2.1, 2.95, 0.7);
            if (origin == null) return null;
            RouletteTable table = new RouletteTable(game, origin, forward);
            table.build();
            return table;
        }

        private static Material material(String kind) {
            return switch (kind) {
                case "wood" -> Material.DARK_OAK_PLANKS;
                case "felt" -> Material.GREEN_WOOL;
                case "red" -> Material.RED_CONCRETE;
                case "black" -> Material.BLACK_CONCRETE;
                case "green" -> Material.LIME_CONCRETE;
                case "gold" -> Material.GOLD_BLOCK;
                case "tile" -> Material.GREEN_CONCRETE;
                default -> Material.GREEN_TERRACOTTA;
            };
        }

        /** on the wheel, pocket {@code index} (1-37 in wheel order, clockwise from the top) */
        private Location wheelPos(double index, double radius, double depth) {
            double angle = Math.toRadians(90 - (index - 1) * 360 / 37);
            return pos(radius * Math.cos(angle), WHEEL_Y + radius * Math.sin(angle), depth);
        }

        private void build() {
            // the spots run from x -2.31 to 2.31 and y -1.33 to 0.24
            block("board frame", 0, -1.5, 0.14, 4.95, 1.91, material("wood"));
            block("board felt", 0, -1.43, 0.1, 4.8, 1.77, material("felt"));
            block("wheel frame", 0, WHEEL_Y - 1.2, 0.14, 2.4, 2.4, material("wood"));
            block("wheel center", 0, WHEEL_Y - 0.6, 0.1, 1.2, 1.2, material("terracotta"));
            List<Integer> wheel = game.settings.wheel;
            for (int index = 1; index <= wheel.size(); index++) {
                int number = wheel.get(index - 1);
                double angle = Math.toRadians(90 - (index - 1) * 360.0 / 37);
                Color color = switch (game.settings.color(number)) {
                    case "green" -> GREEN;
                    case "red" -> RED;
                    default -> BLACK;
                };
                text("pocket " + index, WHEEL_RADIUS * Math.cos(angle), WHEEL_Y + WHEEL_RADIUS * Math.sin(angle) - 0.07, 0,
                        "&f&l" + number, 0.38f, color);
            }
            text("hub", 0, WHEEL_Y - 0.12, -0.02, "&6&lROULETTE", 0.6f, CLEAR);
            // the ball rests in the last result's pocket
            FakeEntity ball = itemDisplay("ball", 0, 0, 0, new ItemStack(Material.SNOWBALL), 0.22f, Display.Billboard.CENTER);
            ball.moveTo(wheelPos(ballIndex, WHEEL_RADIUS - 0.18, -0.06));
            Casino.sound(player, "minecraft:block.chain.place", 1, 0.8f);
        }

        private void button(String key, double x, double y, String label, Color background, String action) {
            text(key, x, y, 0, " " + label + " ", 0.8f, background);
            box("box " + key, x, y - 0.02, 0, labelWidth(" " + label + " ", 0.8f), 0.3, action, key);
        }

        void render() {
            boolean spinning = game.spinning;
            double total = game.total();
            for (Layout spot : LAYOUT.values()) {
                if (!game.settings.spots.containsKey(spot.key)) continue;
                double bet = game.bets.getOrDefault(spot.key, 0.0);
                String betLine = bet > 0 ? "&6● &e" + Casino.money(bet) : " ";
                String tile = spot.tile == null ? game.settings.color(Integer.parseInt(spot.key.substring(1))) : spot.tile;
                if (tile.equals("felt")) tile = "tile";
                if (highlight.contains(spot.key)) tile = "gold";
                double height = CELL - 0.03;
                block("tile " + spot.key, spot.x, spot.y, 0.04, spot.width, height, material(tile));
                // 2 lines of text, centered on the tile
                text("spot " + spot.key, spot.x, spot.y + (height - 2 * LINE_HEIGHT * SPOT_SCALE) / 2, 0, spot.label + "\n" + betLine, SPOT_SCALE, CLEAR);
                box("box spot " + spot.key, spot.x, spot.y, 0, spot.width, height, "bet:" + spot.key, "spot " + spot.key);
            }
            // the middle of the wheel is a spin button too
            if (!spinning && highlight.isEmpty()) {
                FakeEntity hub = entity("hub");
                if (hub != null) hub.text("&6&lROULETTE\n" + (total > 0 ? "&a▶ click to spin" : "&7place your chips"));
            }
            box("box hub", 0, WHEEL_Y - 0.35, 0, 1.0, 0.7, "spin", null);

            panel("balance", -2.2, 2.45, 0, List.of("&7Balance", "&f" + Casino.money(Casino.balance(player)), "&7On the table: &e" + Casino.money(total)), 0.55f, PANEL);
            panel("chip", -2.2, 1.7, 0, List.of("&e&lCHIP", "&f" + Casino.money(game.chipValue())), 0.7f, PANEL);
            button("chip down", -2.5, 0.95, "&f&l-", BUTTON_GRAY, "chip-");
            button("chip up", -1.9, 0.95, "&f&l+", BUTTON_GRAY, "chip+");

            if (spinning) button("spin", 2.2, 2.3, "&7&lSPINNING...", BUTTON_GRAY, "spin");
            else if (total > 0) button("spin", 2.2, 2.3, "&f&lSPIN &7(" + Casino.money(total) + ")", BUTTON_GREEN, "spin");
            else button("spin", 2.2, 2.3, "&7&lSPIN", BUTTON_GRAY, "spin");
            double lastTotal = game.lastTotal();
            if (lastTotal > 0) button("rebet", 2.2, 1.9, "&f&lREBET &7(" + Casino.money(lastTotal) + ")", BUTTON_GOLD, "rebet");
            else button("rebet", 2.2, 1.9, "&7&lREBET", BUTTON_GRAY, "rebet");
            button("clear", 2.2, 1.5, "&f&lCLEAR", BUTTON_GRAY, "clear");
            button("leave", 2.2, 1.1, "&f&lLEAVE", BUTTON_RED, "leave");

            String history;
            if (game.history.isEmpty()) {
                history = "&8-";
            } else {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < Math.min(6, game.history.size()); i++) names.add(game.settings.pocketName(game.history.get(i)));
                history = String.join(" ", names);
            }
            hint();
            panel("history", 2.2, 0.75, 0, List.of("&7Last results", history), 0.5f, PANEL);
        }

        /** under the board: what the spot they aim at pays, or how to bet */
        private void hint() {
            List<String> lines;
            Spot spot = hoverSpot == null ? null : game.settings.spots.get(hoverSpot);
            if (spot != null) {
                double pays = spot.multiplier - 1;
                double bet = game.bets.getOrDefault(spot.key, 0.0);
                if (bet <= 0) bet = game.chipValue();
                lines = List.of(spot.name + " &8» &7pays &a" + Casino.plain(pays) + ":1",
                        "&7Bet &e" + Casino.money(bet) + " &8» &7win &a+" + Casino.money(bet * pays));
            } else {
                lines = List.of("&7Right-click a spot to place a chip", "&7Sneak + right-click to take one off");
            }
            panel("hint", 0, -1.82, 0, lines, 0.5f, PANEL);
        }

        @Override
        void hoverChanged(Box box) {
            hoverSpot = box != null && box.key().startsWith("box spot ") ? box.key().substring("box spot ".length()) : null;
            hint();
        }

        void spin() {
            int target = game.settings.wheelIndex(game.result);
            spinTarget = target;
            spinStart = ballIndex;
            // the ball goes against the numbering (counter-clockwise) and does 2 laps at least
            spinSteps = 74 + Math.floorMod(spinStart - target - 74, 37);
            spinPassed = 0;
            render();
            FakeEntity hub = entity("hub");
            if (hub != null) hub.text("&7&lNO MORE BETS");
            Casino.sound(player, "minecraft:block.note_block.bell", 1, 0.8f);
            Casino.sound(player, "minecraft:entity.experience_orb.pickup", 0.6f, 0.6f);
            // moved a little every tick with a 3 tick glide: always mid-glide, smooth even when a tick runs late
            FakeEntity ball = entity("ball");
            if (ball != null) ball.display().setTeleportDuration(3);
            spinTick = 1;
        }

        @Override
        void tick() {
            if (spinTick <= 0) return;
            if (!game.spinning) {
                spinTick = 0;
                return;
            }
            if (spinTick <= SPIN_TICKS) {
                double progress = (double) spinTick / SPIN_TICKS;
                // one ease-out curve: fast at first, rolling to a stop on the pocket
                double moved = spinSteps * (1 - Math.pow(1 - progress, 3));
                double remaining = spinSteps - moved;
                // rides the rim, then drops in over the last 12 pockets
                double radius = remaining > 12 ? WHEEL_RADIUS + 0.2 : WHEEL_RADIUS - 0.18 + 0.38 * remaining / 12;
                FakeEntity ball = entity("ball");
                if (ball != null) ball.moveTo(wheelPos(spinStart - moved, radius, -0.06));
                if (Math.floor(moved) > spinPassed) {
                    spinPassed = (int) Math.floor(moved);
                    if (remaining <= 12) Casino.sound(player, "minecraft:block.bamboo_wood.hit", 0.8f, (float) (1.6 - remaining * 0.05));
                    else if (spinPassed % 2 == 0) Casino.sound(player, "minecraft:block.note_block.hat", 0.4f, 1.6f);
                }
                spinTick++;
                return;
            }
            // let the last glide finish
            if (spinTick < SPIN_TICKS + 4) {
                spinTick++;
                return;
            }
            spinTick = 0;
            land();
        }

        private void land() {
            int spinRound = game.round;
            ballIndex = spinTarget;
            Casino.sound(player, "minecraft:block.stone_button.click_on", 1, 0.7f);
            FakeEntity pocket = entity("pocket " + spinTarget), hub = entity("hub");
            if (pocket != null) scaleTo(pocket, 0.6f, 6);
            if (hub != null) {
                scaleTo(hub, 1.4f, 6);
                hub.text(game.settings.pocketName(game.result));
            }
            // every winning spot lights up while the bets are still on it
            for (String key : LAYOUT.keySet()) if (game.settings.wins(key, game.result)) highlight.add(key);
            render();

            double total = game.spinTotal;
            double returned = game.settle();
            double net = returned - total;
            String name = game.settings.pocketName(game.result) + " " + capital(game.settings.color(game.result));
            String outcome;
            Color banner;
            if (net > 0) {
                outcome = "&7You won " + Casino.signed(net);
                banner = rgb(20, 110, 40, 230);
                if (pocket != null) player.spawnParticle(Particle.TOTEM_OF_UNDYING, pocket.location(), 40, 0, 0, 0, 0.3);
            } else if (returned > 0) {
                outcome = "&7Got back &e" + Casino.money(returned) + " &7(" + Casino.signed(net) + "&7)";
                banner = rgb(120, 95, 20, 230);
            } else {
                outcome = "&cNo win &7(" + Casino.signed(net) + "&7)";
                banner = rgb(110, 25, 25, 230);
            }
            text("banner", 0, -0.75, -0.2, name + "\n" + outcome, 1.1f, banner);
            render();

            later(60, () -> {
                if (game.round != spinRound) return;
                highlight.clear();
                remove("banner");
                if (pocket != null) scaleTo(pocket, 0.38f, 6);
                if (hub != null) {
                    scaleTo(hub, 0.6f, 6);
                    hub.text("&6&lROULETTE");
                }
                render();
            });
        }

        @Override
        void click(String action) {
            if (game.spinning) {
                Casino.actionBar(player, "&cWait for the ball to land.");
                return;
            }
            if (action.startsWith("bet:")) {
                game.changeBet(action.substring(4), player.isSneaking() ? "remove" : "add");
                hint();
                return;
            }
            switch (action) {
                case "chip-" -> game.chipStep(-1);
                case "chip+" -> game.chipStep(1);
                case "spin" -> game.spin();
                case "rebet" -> game.rebet();
                case "clear" -> game.clear();
                case "leave" -> {
                    game.bets.clear();
                    close(true);
                    game.table = null;
                    game.mode = null;
                    Casino.sound(player, "minecraft:block.chain.break", 1, 0.8f);
                    Casino.message(player, "&8[&cRoulette&8] &7You left the table. Type &f/roulette &7to play again.");
                }
                default -> {}
            }
        }

        @Override
        void walkedAway() {
            game.table = null;
            if (game.spinning) game.settle();
            game.mode = null;
            Casino.message(player, "&8[&cRoulette&8] &eYou walked away from the table. Your chips are still there, type &f/roulette &eto come back.");
        }
    }
}
