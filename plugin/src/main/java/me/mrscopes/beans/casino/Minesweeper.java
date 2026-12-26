package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minesweeper: 25 tiles, some of them bombs. The first few safe ones only get them going, every one after that
 * multiplies the bet more. Cash out any time from there, or hit a bomb and lose it. The bets, bombs and payback are set in
 * casino/minesweeper.sk. It's a minefield in front of them that only they see ({@link Board}), wherever they are.
 * Main thread only.
 */
final class Minesweeper {
    static final int TILES = 25;
    private static final Map<UUID, Minesweeper> GAMES = new HashMap<>();

    final Player player;
    List<Double> bets = List.of(100.0), bombCounts = List.of(5.0);
    double payback = 0.95, most = 1000;
    int warmup = 2;
    int betIndex = -1, bombIndex = -1;
    Double customBet;

    final boolean[] bombs = new boolean[TILES], open = new boolean[TILES];
    /** the multiplier each safe tile got them to */
    final double[] worth = new double[TILES];
    boolean playing;
    /** the tile that ended it, -1: none did */
    int blown = -1;
    double stake, won;
    int bombsIn, found;
    /** null: not up */
    Board board;

    private Minesweeper(Player player) {
        this.player = player;
    }

    // ---------- from minesweeper.sk ----------

    /** /minesweeper [bet]: bet 0 for none */
    static void open(Player player, double bet) {
        Minesweeper game = GAMES.computeIfAbsent(player.getUniqueId(), uuid -> new Minesweeper(player));
        if (!game.playing) {
            game.read();
            if (bet > 0) game.customBet = bet;
            // not the last game again
            game.stake = game.won = 0;
            game.blown = -1;
            Arrays.fill(game.open, false);
        }
        Board made = Board.create(game);
        if (made == null) {
            Casino.message(player, "&8[&aMinesweeper&8] &7There's no room for the board here, face somewhere more open.");
            return;
        }
        if (game.board != null) game.board.close(true);
        game.board = made;
        game.render();
        made.flush();
    }

    private void read() {
        bets = Casino.numbers("-minesweeper bets::*");
        if (bets.isEmpty()) bets = List.of(100.0);
        bombCounts = Casino.numbers("-minesweeper bombs::*");
        if (bombCounts.isEmpty()) bombCounts = List.of(5.0);
        payback = SkriptBridge.number(SkriptBridge.get("-minesweeper payback"), 0.95);
        most = SkriptBridge.number(SkriptBridge.get("-minesweeper most"), 1000);
        warmup = (int) SkriptBridge.number(SkriptBridge.get("-minesweeper warmup"), 2);
        if (betIndex < 0) betIndex = (int) SkriptBridge.number(SkriptBridge.get("-minesweeper default bet"), 1) - 1;
        if (bombIndex < 0) bombIndex = (int) SkriptBridge.number(SkriptBridge.get("-minesweeper default bombs"), 1) - 1;
        betIndex = Math.clamp(betIndex, 0, bets.size() - 1);
        bombIndex = Math.clamp(bombIndex, 0, bombCounts.size() - 1);
    }

    /** a game that's going pays what it's worth right now: nobody loses their bet to leaving */
    static void quit(Player player) {
        Minesweeper game = GAMES.remove(player.getUniqueId());
        if (game == null) return;
        game.leave();
        if (game.board != null) game.board.close(false);
    }

    static void closeAll() {
        for (Minesweeper game : new ArrayList<>(GAMES.values())) {
            game.leave();
            if (game.board != null) game.board.close(true);
        }
        GAMES.clear();
    }

    // ---------- the game ----------

    double bet() {
        return customBet != null ? customBet : bets.get(Math.clamp(betIndex, 0, bets.size() - 1));
    }

    int bombCount() {
        return Math.clamp((long) bombCounts.get(Math.clamp(bombIndex, 0, bombCounts.size() - 1)).doubleValue(), 1, TILES - 1);
    }

    /**
     * What this many safe tiles pay. The chance to get there, turned around, less what the house keeps: it's as fair at the
     * third tile as at the last. Only the first few (warmup) pay the bet back and no more.
     */
    double multiplier(int safe, int count) {
        if (safe <= warmup) return 1;
        double times = payback;
        for (int i = 0; i < safe; i++) times *= (TILES - i) / (double) (TILES - count - i);
        return Math.clamp(Math.floor(times * 100) / 100, 1, most);
    }

    void betStep(int way) {
        if (playing) return;
        if (customBet != null) {
            // from their own bet to the next one on the list
            betIndex = way > 0 ? bets.size() - 1 : 0;
            for (int i = 0; i < bets.size(); i++) {
                if (way > 0 && bets.get(i) > customBet) {
                    betIndex = i;
                    break;
                }
                if (way < 0 && bets.get(i) < customBet) betIndex = i;
            }
            customBet = null;
        } else betIndex = Math.clamp(betIndex + way, 0, bets.size() - 1);
        Casino.sound(player, "minecraft:block.note_block.hat", 1, (float) (0.8 + betIndex * 0.1));
        render();
    }

    void bombStep() {
        if (playing) return;
        bombIndex = (bombIndex + 1) % bombCounts.size();
        Casino.sound(player, "minecraft:block.note_block.hat", 1, (float) (0.8 + bombIndex * 0.2));
        render();
    }

    /** the big button: starts a game, or cashes out of one */
    void main() {
        if (!playing) start();
        else if (found > warmup) cashOut();
        else Casino.actionBar(player, "&7Find &f" + (warmup + 1 - found) + " &7more to cash out.");
    }

    private void start() {
        double bet = bet();
        if (Casino.balance(player) < bet) {
            Casino.actionBar(player, "&cYou can't afford a " + Casino.money(bet) + " bet.");
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.5f);
            return;
        }
        if (Casino.overMax(bet)) {
            Casino.actionBar(player, "&cThe maximum bet is " + Casino.money(Casino.maxBet()) + ".");
            return;
        }
        Casino.takeMoney(player, bet);
        stake = bet;
        bombsIn = bombCount();
        found = 0;
        blown = -1;
        won = 0;
        playing = true;
        Arrays.fill(open, false);
        Arrays.fill(bombs, false);
        List<Integer> tiles = new ArrayList<>();
        for (int i = 0; i < TILES; i++) tiles.add(i);
        Collections.shuffle(tiles, new java.security.SecureRandom());
        for (int i = 0; i < bombsIn; i++) bombs[tiles.get(i)] = true;
        Casino.sound(player, "minecraft:block.gravel.place", 1, 0.8f);
        render();
    }

    void tile(int index) {
        if (!playing) {
            Casino.actionBar(player, "&7Press &astart &7first.");
            return;
        }
        if (open[index]) return;
        open[index] = true;
        if (bombs[index]) {
            blown = index;
            finish(0);
            Casino.sound(player, "minecraft:entity.generic.explode", 0.8f, 1);
            Casino.subtitle(player, "&cBoom! &7You lost &f" + Casino.money(stake), 1);
            return;
        }
        found++;
        Casino.sound(player, "minecraft:block.note_block.bell", 0.8f, (float) Math.min(2, 0.7 + found * 0.09));
        double now = worth[index] = multiplier(found, bombsIn);
        // nothing left to win: every safe tile, or as high as it goes
        if (found >= TILES - bombsIn || now >= most) cashOut();
        else render();
    }

    private void cashOut() {
        double times = multiplier(found, bombsIn), pays = Math.floor(stake * times);
        finish(pays);
        Casino.subtitle(player, "&a+" + Casino.money(pays) + " &8(&f" + Casino.plain(times) + "x&8)", 1);
        if (times >= 5) {
            Casino.sound(player, "minecraft:entity.player.levelup", 1, 1.2f);
            Casino.sound(player, "minecraft:entity.firework_rocket.twinkle", 1, 1);
        } else Casino.sound(player, "minecraft:entity.experience_orb.pickup", 1, 1);
    }

    /** over: pays it once and shows where the bombs were */
    private void finish(double pays) {
        if (!playing) return;
        playing = false;
        won = pays;
        if (pays > 0) Casino.addMoney(player, pays);
        Casino.stat(player, "minesweeper", stake, pays);
        render();
    }

    /** closed, walked off or logged out in the middle of one */
    private void leave() {
        if (!playing) return;
        double pays = Math.floor(stake * multiplier(found, bombsIn));
        finish(pays);
        if (player.isOnline()) Casino.message(player, "&8[&aMinesweeper&8] &7You left your game with &a" + Casino.money(pays) + "&7.");
    }

    // ---------- drawing ----------

    void render() {
        if (board != null && !board.closed()) board.render();
    }

    String status() {
        if (playing && found <= warmup) return "&7Find &f" + (warmup + 1 - found) + " &7more to win";
        if (playing) return "&a" + Casino.plain(multiplier(found, bombsIn)) + "x &8(&a" + Casino.money(Math.floor(stake * multiplier(found, bombsIn))) + "&8)";
        if (blown >= 0) return "&cBoom! &7You lost &f" + Casino.money(stake);
        if (won > 0) return "&7You won &a+" + Casino.money(won);
        return "&7Dig, but dodge the bombs";
    }

    /** what the next few tiles are worth */
    List<String> ahead() {
        int count = playing ? bombsIn : bombCount(), from = playing ? found : 0;
        List<String> lines = new ArrayList<>();
        lines.add("&7Next tiles");
        for (int safe = from + 1; safe <= Math.min(from + 6, TILES - count); safe++) {
            double times = multiplier(safe, count);
            lines.add((safe == from + 1 ? "&a" : "&f") + Casino.plain(times) + "x");
            if (times >= most) break;
        }
        return lines;
    }

    /** a minefield standing in front of them: tiles pop off as they dig, over what was under them */
    static final class Board extends Table {
        static final double GAP = 0.44;
        static final float TILE = 0.4f, PRIZE = 0.26f, BOMB = 0.3f;
        static final Color PANEL = rgb(0, 0, 0, 130), GREEN = rgb(30, 140, 50, 220), GOLD = rgb(190, 140, 20, 220), RED = rgb(170, 35, 35, 220), GRAY = rgb(70, 70, 70, 220);

        /** what a tile shows */
        private enum Shown { HIDDEN, SAFE, BOMB, BLOWN }

        private final Minesweeper game;
        private final Shown[] shown = new Shown[TILES];

        private Board(Minesweeper game, Location origin, Vector forward) {
            super(game.player, origin, forward, 10);
            this.game = game;
        }

        /** null (and nothing built) if there's no room */
        static Board create(Minesweeper game) {
            Vector forward = snappedForward(game.player);
            Location origin = findOrigin(game.player, forward, new double[]{2.6, 2.3, 2}, 0.2, -2.2, 2.2, -1.8, 1.4, 0.3);
            if (origin == null) return null;
            Board board = new Board(game, origin, forward);
            board.build();
            return board;
        }

        static double x(int tile) {
            return (tile % 5 - 2) * GAP;
        }

        static double y(int tile) {
            return (2 - tile / 5) * GAP + 0.08;
        }

        private void build() {
            block("trim", 0, -1.76, 0.32, 2.66, 3.3, Material.STRIPPED_DARK_OAK_WOOD);
            block("body", 0, -1.7, 0.3, 2.54, 3.18, Material.BLACK_CONCRETE);
            text("title", 0, 1.2, -0.02, "&aMinesweeper", 0.7f, CLEAR);
            Arrays.fill(shown, Shown.HIDDEN);
            for (int tile = 0; tile < TILES; tile++) {
                block("hole " + tile, x(tile), y(tile) - 0.21, 0.27, 0.42, 0.42, tile % 2 == 0 ? Material.COARSE_DIRT : Material.DIRT);
                itemDisplay("tile " + tile, x(tile), y(tile), 0.2, new ItemStack(tile % 2 == 0 ? Material.LIME_CONCRETE : Material.GREEN_CONCRETE), TILE, Display.Billboard.FIXED);
                button(tile);
            }
            Casino.sound(player, "minecraft:block.chain.place", 1, 0.8f);
        }

        private void button(int tile) {
            box("box " + tile, x(tile), y(tile) - 0.21, 0, 0.42, 0.42, "tile " + tile, "tile " + tile);
        }

        private void button(String key, double x, double y, String label, Color background, String action, float scale) {
            text(key, x, y, -0.03, " " + label + " ", scale, background);
            box("box " + key, x, y - 0.02, -0.03, labelWidth(" " + label + " ", scale), 0.5 * scale, action, key);
        }

        void render() {
            boolean over = !game.playing && game.stake > 0;
            for (int tile = 0; tile < TILES; tile++) {
                Shown now = !over && !game.open[tile] ? Shown.HIDDEN : tile == game.blown ? Shown.BLOWN : game.bombs[tile] ? Shown.BOMB : game.open[tile] ? Shown.SAFE : Shown.HIDDEN;
                if (now != shown[tile]) show(tile, now);
            }
            text("status", 0, -1.14, -0.02, game.status(), 0.5f, CLEAR);
            button("bet down", -1.08, -1.38, "&f-", GRAY, "bet-", 0.5f);
            text("bet", -0.55, -1.38, -0.03, " &7Bet &e" + Casino.money(game.playing ? game.stake : game.bet()) + " ", 0.45f, PANEL);
            button("bet up", -0.02, -1.38, "&f+", GRAY, "bet+", 0.5f);
            button("bombs", 0.75, -1.38, "&f" + (game.playing ? game.bombsIn : game.bombCount()) + " bombs", game.playing ? GRAY : RED, "bombs", 0.45f);
            if (game.playing) button("main", -0.55, -1.65, "&fCash out", game.found > game.warmup ? GOLD : GRAY, "main", 0.55f);
            else button("main", -0.55, -1.65, over ? "&fPlay again" : "&fStart", GREEN, "main", 0.55f);
            button("leave", 0.75, -1.65, "&fLeave", GRAY, "leave", 0.45f);
            panel("balance", -1.8, 0.08, -0.02, List.of("&7Balance", "&f" + Casino.money(Casino.balance(player))), 0.45f, PANEL);
            panel("ahead", 1.75, 0.08, -0.02, game.ahead(), 0.45f, PANEL);
        }

        private void show(int tile, Shown now) {
            shown[tile] = now;
            int from = game.blown >= 0 ? game.blown : 12;
            double far = Math.hypot(tile % 5 - from % 5, tile / 5 - from / 5);
            switch (now) {
                case HIDDEN -> {
                    // back from the middle out
                    later(1 + (int) (far * 2), () -> {
                        if (shown[tile] != Shown.HIDDEN) return;
                        remove("prize " + tile);
                        remove("worth " + tile);
                        entity("hole " + tile).block((tile % 2 == 0 ? Material.COARSE_DIRT : Material.DIRT).createBlockData());
                        button(tile);
                        size("tile " + tile, TILE, 4);
                    });
                }
                case SAFE -> {
                    dig(tile, new ItemStack(Material.EMERALD), PRIZE, 0.03);
                    text("worth " + tile, x(tile), y(tile) - 0.19, 0.02, "&f" + Casino.plain(game.worth[tile]) + "x", 0.3f, CLEAR);
                }
                case BLOWN -> {
                    entity("hole " + tile).block(Material.RED_CONCRETE.createBlockData());
                    dig(tile, new ItemStack(Material.TNT), BOMB * 1.2f, 0);
                    Location at = pos(x(tile), y(tile), -0.1);
                    player.spawnParticle(Particle.EXPLOSION, at, 1);
                    player.spawnParticle(Particle.LAVA, at, 12, 0.1, 0.1, 0.1);
                }
                // the rest, one after another from the one they hit
                case BOMB -> later(4 + (int) (far * 3), () -> {
                    if (shown[tile] != Shown.BOMB) return;
                    dig(tile, new ItemStack(Material.TNT), BOMB, 0);
                    Location at = pos(x(tile), y(tile), -0.1);
                    if (game.blown >= 0) {
                        player.spawnParticle(Particle.SMOKE, at, 10, 0.08, 0.08, 0.08, 0.02);
                        Casino.sound(player, "minecraft:entity.generic.explode", 0.25f, 1.6f);
                    } else Casino.sound(player, "minecraft:block.gravel.break", 0.5f, 1.4f);
                });
            }
        }

        /** the tile pops off and what's under it comes up */
        private void dig(int tile, ItemStack under, float scale, double up) {
            remove("box " + tile);
            size("tile " + tile, 0.001f, 3);
            Material dirt = tile % 2 == 0 ? Material.LIME_CONCRETE : Material.GREEN_CONCRETE;
            player.spawnParticle(Particle.BLOCK, pos(x(tile), y(tile), -0.05), 14, 0.12, 0.12, 0.12, 0, dirt.createBlockData());
            itemDisplay("prize " + tile, x(tile), y(tile) + up, 0.1, under, 0.001f, Display.Billboard.CENTER);
            later(1, () -> size("prize " + tile, scale * 1.35f, 4));
            later(5, () -> size("prize " + tile, scale, 3));
        }

        /** to that size, and that's what it is from now on */
        private void size(String key, float scale, int ticks) {
            FakeEntity entity = entity(key);
            if (entity == null) return;
            entity.baseScale = scale;
            scaleTo(entity, scale, ticks);
        }

        @Override
        void click(String action) {
            if (action.startsWith("tile ")) {
                game.tile(Integer.parseInt(action.substring(5)));
                return;
            }
            Casino.sound(player, "minecraft:ui.button.click", 0.5f, 1.2f);
            switch (action) {
                case "bet-" -> game.betStep(-1);
                case "bet+" -> game.betStep(1);
                case "bombs" -> game.bombStep();
                case "main" -> game.main();
                case "leave" -> {
                    away();
                    close(true);
                    Casino.sound(player, "minecraft:block.chain.break", 1, 0.8f);
                }
                default -> {}
            }
        }

        private void away() {
            game.leave();
            game.board = null;
        }

        @Override
        void walkedAway() {
            away();
        }
    }
}
