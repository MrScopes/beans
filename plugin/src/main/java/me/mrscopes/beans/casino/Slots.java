package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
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
 * Slots: 3 reels x 3 rows, 5 paylines (the rows and both diagonals). The symbols, their weights and
 * payouts, the bets and the lines are set in casino/slots.sk. In spawn it's a machine in front of
 * them ({@link Machine}), anywhere else a chest menu ({@link Gui}). Main thread only.
 */
final class Slots {
    private static final Map<UUID, Slots> GAMES = new HashMap<>();

    record Symbol(String id, ItemStack item, String name, double weight, double three, double two) {}

    /** what slots.sk set, read when they open it */
    static final class Settings {
        final Map<String, Symbol> symbols = new LinkedHashMap<>();
        double totalWeight;
        List<Double> bets = new ArrayList<>();
        int defaultBet = 1;
        /** per line, the row (1 = top) it crosses on each reel */
        int[][] lines = new int[5][3];

        static Settings read() {
            Settings settings = new Settings();
            for (Object id : Casino.values("-slots ids::*")) {
                String key = Casino.string(id);
                String base = "-slots sym::" + key + "::";
                Symbol symbol = new Symbol(key, Casino.stack(SkriptBridge.get(base + "item")), Casino.string(SkriptBridge.get(base + "name")),
                        SkriptBridge.number(SkriptBridge.get(base + "weight"), 0), SkriptBridge.number(SkriptBridge.get(base + "three"), 0),
                        SkriptBridge.number(SkriptBridge.get(base + "two"), 0));
                settings.symbols.put(key, symbol);
                settings.totalWeight += symbol.weight;
            }
            settings.bets = Casino.numbers("-slots bets::*");
            if (settings.bets.isEmpty()) settings.bets.add(100.0);
            settings.defaultBet = (int) SkriptBridge.number(SkriptBridge.get("-slots default bet"), 1);
            for (int line = 0; line < 5; line++) {
                List<Double> rows = Casino.numbers("-slots line::" + (line + 1) + "::*");
                for (int reel = 0; reel < 3; reel++) settings.lines[line][reel] = reel < rows.size() ? rows.get(reel).intValue() : 2;
            }
            return settings;
        }

        String random() {
            double roll = ThreadLocalRandom.current().nextDouble() * totalWeight;
            for (Symbol symbol : symbols.values()) {
                roll -= symbol.weight;
                if (roll <= 0) return symbol.id;
            }
            return symbols.keySet().iterator().next();
        }

        Symbol symbol(String id) {
            Symbol symbol = symbols.get(id);
            return symbol != null ? symbol : symbols.values().iterator().next();
        }
    }

    final Player player;
    Settings settings;
    Integer betIndex;
    Double customBet;
    boolean spinning, paid, auto, jackpot;
    /** [reel][row], 0 based */
    String[][] grid = new String[3][3], shown;
    final Map<Integer, Double> wins = new HashMap<>();
    final Set<String> winCells = new HashSet<>();
    Double payout;
    double spinBet, lastWin;
    int round;
    /** "table", "gui" or null (nothing up) */
    String mode;
    Machine machine;
    Gui gui;

    private Slots(Player player) {
        this.player = player;
    }

    // ---------- from slots.sk ----------

    /** /slots [bet]: {@code bet} 0 for none */
    static void open(Player player, double bet) {
        Slots game = GAMES.computeIfAbsent(player.getUniqueId(), uuid -> new Slots(player));
        if (game.spinning) {
            if (bet > 0) game.customBet = bet;
            if ("gui".equals(game.mode) && game.gui != null) game.gui.open();
            else Casino.message(player, "&cWait for the reels to stop first.");
            return;
        }
        game.settings = Settings.read();
        if (game.settings.symbols.isEmpty()) return;
        if (bet > 0) game.customBet = bet;
        if (game.shown == null) {
            game.shown = new String[3][3];
            for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) game.shown[reel][row] = game.settings.random();
        }
        boolean table = false;
        if (Casino.inSpawn(player)) {
            if (game.machine != null) game.machine.close(true);
            game.machine = Machine.create(game);
            if (game.machine != null) table = true;
            else Casino.message(player, "&8[&dSlots&8] &7There's no room for a machine here, opening the menu instead.");
        }
        if (table) {
            game.mode = "table";
            game.render();
            game.machine.flush();
        } else {
            if (game.machine != null) {
                game.machine.close(true);
                game.machine = null;
            }
            game.mode = "gui";
            if (game.gui == null) game.gui = new Gui(game);
            game.render();
            game.gui.open();
        }
    }

    /** like clicking auto spin. False if slots isn't open */
    static boolean toggleAuto(Player player) {
        Slots game = GAMES.get(player.getUniqueId());
        if (game == null || game.mode == null) return false;
        game.toggleAuto();
        return true;
    }

    static void quit(Player player) {
        Slots game = GAMES.remove(player.getUniqueId());
        if (game == null) return;
        if (game.spinning) game.settle();
        if (game.machine != null) game.machine.close(false);
        game.round++;
    }

    /** scripts unloading: a spin in progress is refunded, everything comes down */
    static void closeAll() {
        for (Slots game : new ArrayList<>(GAMES.values())) {
            if (game.spinning && !game.paid) {
                game.paid = true;
                Casino.addMoney(game.player, game.spinBet);
                Casino.message(game.player, "&8[&dSlots&8] &7Your spin was refunded (&f$" + Casino.plain(game.spinBet) + "&7) because the casino reloaded.");
            }
            game.round++;
            if (game.gui != null && game.gui.isOpen()) game.player.closeInventory();
            if (game.machine != null) game.machine.close(true);
        }
        GAMES.clear();
    }

    // ---------- betting ----------

    double bet() {
        if (customBet != null) return customBet;
        int index = betIndex != null ? betIndex : settings.defaultBet;
        index = Math.max(1, Math.min(index, settings.bets.size()));
        return settings.bets.get(index - 1);
    }

    void betStep(int direction) {
        if (spinning) return;
        int index = betIndex != null ? betIndex : settings.defaultBet;
        // a custom /slots bet: step from the closest preset below it
        if (customBet != null) {
            index = 1;
            for (int n = 1; n <= settings.bets.size(); n++) {
                if (settings.bets.get(n - 1) <= customBet) index = n;
            }
            customBet = null;
        }
        betIndex = Math.max(1, Math.min(index + direction, settings.bets.size()));
        Casino.sound(player, "minecraft:block.note_block.hat", 1, (float) (0.8 + betIndex * 0.1));
        render();
    }

    static String times(double pays) {
        return Casino.plain(pays / 5) + "x";
    }

    // ---------- spinning ----------

    void spin() {
        double bet = bet();
        if (spinning) {
            // pressing spin during auto spin stops it after this spin
            if (auto) toggleAuto();
        } else if (Casino.balance(player) < bet) {
            Casino.actionBar(player, "&cYou can't afford a " + Casino.money(bet) + " spin.");
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.5f);
            auto = false;
            render();
        } else if (Casino.overMax(bet)) {
            Casino.actionBar(player, "&cThe maximum bet is " + Casino.money(Casino.maxBet()) + ".");
        } else {
            Casino.takeMoney(player, bet);
            // the result is decided now, the animation just shows it
            for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) grid[reel][row] = settings.random();
            evaluate(bet);
            round++;
            spinBet = bet;
            paid = false;
            spinning = true;
            Casino.sound(player, "minecraft:block.lever.click", 1, 0.8f);
            render();
            animate();
        }
    }

    /** every winning line of the grid */
    private void evaluate(double bet) {
        wins.clear();
        winCells.clear();
        jackpot = false;
        double total = 0;
        for (int line = 0; line < 5; line++) {
            int[] rows = settings.lines[line];
            String a = grid[0][rows[0] - 1], b = grid[1][rows[1] - 1], c = grid[2][rows[2] - 1];
            double pays = 0;
            int count = 0;
            if (a.equals(b) && b.equals(c)) {
                pays = settings.symbol(a).three;
                count = 3;
                if (a.equals("star")) jackpot = true;
            } else if (a.equals(b)) {
                pays = settings.symbol(a).two;
                count = 2;
            }
            if (pays > 0) {
                double won = Math.floor(bet * pays / 5);
                total += won;
                wins.put(line + 1, won);
                for (int reel = 0; reel < count; reel++) winCells.add((reel + 1) + "-" + rows[reel]);
            }
        }
        payout = total;
    }

    /**
     * The reels scroll down a symbol every 2 ticks and stop one by one (steps 10, 15, 20). The
     * result scrolls in over each reel's last 3 steps, so it stops exactly on it.
     */
    private void animate() {
        int spinRound = round;
        String[][] show = new String[3][3];
        for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) {
            show[reel][row] = shown != null && shown[reel][row] != null ? shown[reel][row] : settings.random();
        }
        step(spinRound, 1, show);
    }

    private static final int[] STOPS = {10, 15, 20};

    private void step(int spinRound, int step, String[][] show) {
        for (int reel = 0; reel < 3; reel++) {
            int stop = STOPS[reel];
            if (step > stop) continue;
            int left = stop - step;
            String next = left < 3 ? grid[reel][left] : settings.random();
            show[reel][2] = show[reel][1];
            show[reel][1] = show[reel][0];
            show[reel][0] = next;
            showReel(reel, show[reel], left == 0);
            if (left == 0) {
                Casino.sound(player, "minecraft:block.wooden_button.click_on", 1, 0.6f);
                Casino.sound(player, "minecraft:block.note_block.basedrum", 0.8f, 1);
            }
        }
        Casino.sound(player, "minecraft:block.note_block.hat", 0.35f, 1.6f);
        if ("table".equals(mode) && machine != null) {
            machine.marquee(step);
            machine.flush();
        }
        Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
            if (!player.isOnline() || round != spinRound || !spinning) return;
            if (step < 20) step(spinRound, step + 1, show);
            else settle();
        }, 2);
    }

    private void showReel(int reel, String[] symbols, boolean stop) {
        if ("table".equals(mode)) {
            if (machine != null) machine.showReel(reel, symbols, stop);
        } else if (gui != null) {
            for (int row = 0; row < 3; row++) gui.set(9 * (row + 1) + 2 * (reel + 1), symbolItem(symbols[row]));
        }
    }

    /** pays the spin exactly once (also when they close it or leave mid-spin) */
    void settle() {
        if (!spinning || paid) return;
        paid = true;
        spinning = false;
        shown = new String[3][3];
        for (int reel = 0; reel < 3; reel++) shown[reel] = grid[reel].clone();
        double bet = spinBet, won = payout == null ? 0 : payout;
        if (won > 0) Casino.addMoney(player, won);
        Casino.stat(player, "slots", bet, won);
        lastWin = won;

        if (jackpot) {
            Casino.broadcast("&6&lJACKPOT! &e" + Casino.name(player) + " &7lined up &e&l3 stars &7on the slots for &a+" + Casino.money(won) + "&7!");
            Casino.subtitle(player, "&6&lJACKPOT &8» &a+" + Casino.money(won), 3);
            Casino.sound(player, "minecraft:ui.toast.challenge_complete", 1, 1);
            Casino.sound(player, "minecraft:entity.firework_rocket.twinkle", 1, 1);
        } else if (won >= bet * 5) {
            Casino.subtitle(player, "&a&lBIG WIN &8» &a+" + Casino.money(won), 2);
            Casino.message(player, "&8[&dSlots&8] &a&lBIG WIN &7on a &f" + Casino.money(bet) + " &7spin: &a+" + Casino.money(won));
            Casino.sound(player, "minecraft:entity.player.levelup", 1, 1.2f);
            Casino.sound(player, "minecraft:entity.firework_rocket.twinkle", 1, 1);
        } else if (won > 0) {
            Casino.subtitle(player, "&a&lWIN &8» &a+" + Casino.money(won), 1);
            Casino.sound(player, "minecraft:entity.experience_orb.pickup", 1, 1);
        }
        if (!player.isOnline()) return;
        render();
        if (won > 0 && !"table".equals(mode) && gui != null) gui.blink(round, 0);
        autoNext();
    }

    /** auto spin: the next spin after a short look at the result */
    private void autoNext() {
        if (!auto) return;
        int spinRound = round;
        Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
            if (!player.isOnline() || !auto || round != spinRound || spinning) return;
            if ("table".equals(mode)) {
                if (machine != null && !machine.closed()) spin();
            } else if (gui != null && gui.isOpen()) {
                spin();
            }
        }, payout != null && payout > 0 ? 30 : 15);
    }

    void toggleAuto() {
        if (auto) {
            auto = false;
            Casino.sound(player, "minecraft:block.stone_button.click_off", 0.8f, 1);
            render();
        } else {
            auto = true;
            Casino.sound(player, "minecraft:block.stone_button.click_on", 0.8f, 1.3f);
            render();
            if (!spinning) spin();
        }
    }

    // ---------- drawing ----------

    void render() {
        if ("table".equals(mode)) {
            if (machine != null && !machine.closed()) machine.render();
        } else if (gui != null) {
            gui.render();
        }
    }

    ItemStack symbolItem(String id) {
        Symbol symbol = settings.symbol(id);
        List<String> lore = new ArrayList<>();
        lore.add("&73 in a line: &f" + times(symbol.three) + " &7your bet");
        if (symbol.two > 0) lore.add("&72 in a line: &f" + times(symbol.two) + " &7your bet");
        return Casino.item(symbol.item, symbol.name, lore);
    }

    List<String> paytable() {
        List<String> lines = new ArrayList<>();
        for (Symbol symbol : settings.symbols.values()) {
            String line = symbol.name + " &8» &f" + times(symbol.three);
            if (symbol.two > 0) line += " &8(&72: &f" + times(symbol.two) + "&8)";
            lines.add(line);
        }
        return lines;
    }

    // ---------- the chest menu ----------

    static final class Gui extends CasinoMenu {
        private final Slots game;

        Gui(Slots game) {
            super(game.player, 6, "&8Slots");
            this.game = game;
        }

        private ItemStack line(int number, String arrow) {
            Double won = game.wins.get(number);
            if (won != null && !game.spinning) {
                return Casino.item(Material.LIME_STAINED_GLASS_PANE, "&a&l" + arrow + " Line " + number + " &8» &a+" + Casino.money(won), "");
            }
            return Casino.item(Material.YELLOW_STAINED_GLASS_PANE, "&e" + arrow + " Line " + number, "");
        }

        void render() {
            ItemStack black = Casino.filler(Material.BLACK_STAINED_GLASS_PANE);
            ItemStack gray = Casino.filler(Material.GRAY_STAINED_GLASS_PANE);
            for (int slot = 0; slot < 54; slot++) {
                boolean inner = (slot >= 10 && slot <= 16) || (slot >= 19 && slot <= 25) || (slot >= 28 && slot <= 34);
                set(slot, inner ? gray : black);
            }
            for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) {
                set(9 * (row + 1) + 2 * (reel + 1), game.symbolItem(game.shown[reel][row]));
            }
            // paylines: rows on both edges, diagonals in the corners
            ItemStack line2 = line(2, "→"), line1 = line(1, "→"), line3 = line(3, "→"), line4 = line(4, "↘"), line5 = line(5, "↗");
            set(9, line2);
            set(17, line2);
            set(18, line1);
            set(26, line1);
            set(27, line3);
            set(35, line3);
            set(0, line4);
            set(44, line4);
            set(36, line5);
            set(8, line5);

            double bet = game.bet();
            set(4, Casino.item(Material.GOLD_BLOCK, "&6&lSLOTS", "&7Last win: &a" + Casino.money(game.lastWin)));
            List<String> info = new ArrayList<>(List.of("&7Your bet is split over &f5 lines&7:", "&7the 3 rows and both diagonals.",
                    "&7Lines count from the left reel.", "", "&7Pays (x your bet):"));
            info.addAll(game.paytable());
            set(45, Casino.item(new ItemStack(Material.BOOK), "&f&lPaytable", info));
            set(46, Casino.item(Material.SUNFLOWER, "&6Balance", "&f" + Casino.money(Casino.balance(player))));
            set(47, Casino.item(Material.RED_STAINED_GLASS_PANE, "&c&l- &7Lower bet", ""));
            set(48, Casino.item(Material.GOLD_NUGGET, "&e&lBet: &f" + Casino.money(bet), "&7per spin, split over 5 lines"));
            set(49, Casino.item(Material.LIME_STAINED_GLASS_PANE, "&a&l+ &7Raise bet", ""));
            if (game.spinning) set(51, Casino.item(Material.CLOCK, "&7&lSPINNING...", ""));
            else set(51, Casino.item(Material.EMERALD_BLOCK, "&a&lSPIN &7(" + Casino.money(bet) + ")", "&eClick to pull the lever!"));
            if (game.auto) {
                set(52, Casino.item(Material.LIME_DYE, "&a&lAUTO SPIN: ON", "&7Keeps spinning until you", "&7turn it off or run out.", "", "&eClick to turn off"));
            } else {
                set(52, Casino.item(Material.GRAY_DYE, "&7&lAUTO SPIN: OFF", "&7Keeps spinning until you", "&7turn it off or run out.", "", "&eClick to turn on"));
            }
        }

        /** the winning symbols flash 3 times */
        void blink(int spinRound, int time) {
            if (time >= 3 || game.round != spinRound) return;
            ItemStack lime = Casino.filler(Material.LIME_STAINED_GLASS_PANE);
            for (String cell : game.winCells) {
                String[] parts = cell.split("-");
                set(9 * Integer.parseInt(parts[1]) + 2 * Integer.parseInt(parts[0]), lime);
            }
            Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
                if (game.round != spinRound) return;
                render();
                Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> blink(spinRound, time + 1), 4);
            }, 4);
        }

        @Override
        void click(int slot, ClickType type) {
            switch (slot) {
                case 47 -> game.betStep(-1);
                case 49 -> game.betStep(1);
                case 51 -> game.spin();
                case 52 -> game.toggleAuto();
                default -> {}
            }
        }

        @Override
        void closed() {
            if (!"gui".equals(game.mode)) return;
            game.auto = false;
            // skip the animation, still pay out
            if (game.spinning) game.settle();
        }
    }

    // ---------- the machine ----------

    static final class Machine extends Table {
        static final double REEL_GAP = 0.58, ROW_GAP = 0.48;
        static final float SYMBOL_SCALE = 0.38f;
        static final Color PANEL = rgb(0, 0, 0, 130), GREEN = rgb(30, 140, 50, 220), GOLD = rgb(190, 140, 20, 220),
                RED = rgb(170, 35, 35, 220), GRAY = rgb(70, 70, 70, 220);

        private final Slots game;

        private Machine(Slots game, Location origin, Vector forward) {
            super(game.player, origin, forward, 10);
            this.game = game;
        }

        /** null (and nothing built) if there's no room */
        static Machine create(Slots game) {
            Vector forward = snappedForward(game.player);
            Location origin = findOrigin(game.player, forward, new double[]{2.5, 2.2}, 0.2, -2.6, 2.6, -1.8, 1.3, 0.3);
            if (origin == null) return null;
            Machine machine = new Machine(game, origin, forward);
            machine.build();
            return machine;
        }

        static double cellX(int reel) {
            return (reel - 1) * REEL_GAP;
        }

        static double cellY(int row) {
            return (1 - row) * ROW_GAP;
        }

        private void build() {
            // cabinet: gold trim behind a red body, a dark window with 3 white reels
            block("trim", 0, -1.71, 0.16, 2.42, 2.97, Material.GOLD_BLOCK);
            block("body", 0, -1.65, 0.14, 2.3, 2.85, Material.RED_CONCRETE);
            block("window", 0, -0.78, 0.1, 1.86, 1.56, Material.BLACK_CONCRETE);
            for (int reel = 0; reel < 3; reel++) block("reel " + reel, cellX(reel), -0.72, 0.06, 0.52, 1.44, Material.WHITE_CONCRETE);
            for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) {
                itemDisplay("cell " + reel + " " + row, cellX(reel), cellY(row), 0, game.settings.symbol(game.shown[reel][row]).item,
                        SYMBOL_SCALE, Display.Billboard.CENTER);
            }
            text("marquee", 0, 0.86, -0.02, "&6&l★ SLOTS ★", 0.8f, CLEAR);
            List<String> paytable = new ArrayList<>();
            paytable.add("&f&lPAYTABLE &7(x bet)");
            paytable.addAll(game.paytable());
            paytable.add("&75 lines: rows + diagonals");
            panel("paytable", 1.95, 0, -0.02, paytable, 0.4f, PANEL);
            Casino.sound(player, "minecraft:block.chain.place", 1, 0.8f);
        }

        private void button(String key, double x, double y, String label, Color background, String action, float scale, double width) {
            text(key, x, y, -0.03, " " + label + " ", scale, background);
            box("box " + key, x, y - 0.02, -0.03, width, 0.3 * scale / 0.6, action, key);
        }

        void render() {
            boolean spinning = game.spinning;
            // payline markers on the left: rows 1-3, diagonals in the corners
            for (int number = 1; number <= 5; number++) {
                String text = !spinning && game.wins.containsKey(number) ? "&a&l" + number : "&8&l" + number;
                double y = switch (number) {
                    case 1 -> cellY(1);
                    case 2 -> cellY(0);
                    case 3 -> cellY(2);
                    case 4 -> cellY(0) + 0.3;
                    default -> cellY(2) - 0.3;
                };
                text("line " + number, -1.04, y - 0.07, -0.02, text, 0.5f, CLEAR);
            }
            // winning symbols pop, the rest shrink back
            for (int reel = 0; reel < 3; reel++) for (int row = 0; row < 3; row++) {
                float scale = SYMBOL_SCALE;
                if (!spinning && !game.winCells.isEmpty()) {
                    scale = game.winCells.contains((reel + 1) + "-" + (row + 1)) ? SYMBOL_SCALE * 1.35f : SYMBOL_SCALE * 0.75f;
                }
                FakeEntity cell = entity("cell " + reel + " " + row);
                if (cell != null) scaleTo(cell, scale, 2);
            }
            String result;
            double won = game.payout == null ? 0 : game.payout;
            if (spinning) result = "&7Good luck!";
            else if (game.jackpot) result = "&6&lJACKPOT! &a+" + Casino.money(won);
            else if (won > 0) result = "&a&lWIN &a+" + Casino.money(won);
            else if (game.payout != null) result = "&7No win";
            else result = "&7Pull the lever!";
            text("result", 0, -0.98, -0.02, result, 0.5f, CLEAR);

            button("bet down", -0.62, -1.24, "&f&l-", GRAY, "bet-", 0.6f, 0.3);
            text("bet", 0, -1.24, -0.03, " &7Bet &e" + Casino.money(game.bet()) + " ", 0.55f, PANEL);
            button("bet up", 0.62, -1.24, "&f&l+", GRAY, "bet+", 0.6f, 0.3);

            button("auto", -0.72, -1.54, game.auto ? "&f&lAUTO" : "&7&lAUTO", game.auto ? GREEN : GRAY, "auto", 0.5f, 0.5);
            if (spinning) {
                if (game.auto) button("spin", 0, -1.54, "&f&lSTOP", GOLD, "spin", 0.6f, 0.6);
                else button("spin", 0, -1.54, "&7&l....", GRAY, "spin", 0.6f, 0.6);
            } else {
                button("spin", 0, -1.54, "&f&lSPIN", GREEN, "spin", 0.6f, 0.6);
            }
            button("leave", 0.72, -1.54, "&f&lLEAVE", RED, "leave", 0.5f, 0.55);
            panel("balance", -1.85, 0, -0.02, List.of("&7Balance", "&f" + Casino.money(Casino.balance(player)), "&7Last win",
                    "&a" + Casino.money(game.lastWin)), 0.45f, PANEL);
        }

        /** a reel moved: new symbols slid down from a bit higher. When it stops it dips and settles */
        void showReel(int reel, String[] symbols, boolean stop) {
            for (int row = 0; row < 3; row++) {
                FakeEntity cell = entity("cell " + reel + " " + row);
                if (cell == null) continue;
                cell.item(game.settings.symbol(symbols[row]).item);
                float dy = stop ? -0.07f : 0.2f;
                int ticks = stop ? 4 : 2;
                cell.glide(0);
                cell.translation(0, dy, 0);
                later(1, () -> {
                    cell.glide(ticks);
                    cell.translation(0, 0, 0);
                });
            }
        }

        /** the sign blinks while the reels spin */
        void marquee(int step) {
            FakeEntity sign = entity("marquee");
            if (sign != null) sign.text(step % 4 < 2 ? "&e&l★ &6&lSLOTS &e&l★" : "&6&l★ &e&lSLOTS &6&l★");
        }

        @Override
        void click(String action) {
            Casino.sound(player, "minecraft:ui.button.click", 0.5f, 1.2f);
            switch (action) {
                case "spin" -> game.spin();
                case "auto" -> game.toggleAuto();
                case "bet-" -> game.betStep(-1);
                case "bet+" -> game.betStep(1);
                case "leave" -> {
                    if (game.spinning) {
                        Casino.actionBar(player, "&cWait for the reels to stop.");
                        return;
                    }
                    game.auto = false;
                    close(true);
                    game.machine = null;
                    game.mode = null;
                    Casino.sound(player, "minecraft:block.chain.break", 1, 0.8f);
                    Casino.message(player, "&8[&dSlots&8] &7You left the machine. Type &f/slots &7to play again.");
                }
                default -> {}
            }
        }

        @Override
        void walkedAway() {
            game.machine = null;
            game.auto = false;
            if (game.spinning) game.settle();
            game.mode = null;
            Casino.message(player, "&8[&dSlots&8] &eYou walked away from the machine. Type &f/slots &eto play again.");
        }
    }
}
