package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Blackjack against the dealer: a 6 deck shoe per player (reshuffled at 75%), blackjack pays 3:2,
 * the dealer stands on all 17s and peeks with an Ace or a 10 showing, insurance pays 2:1, double on
 * any first two cards, split up to 4 hands, split aces get one card each.
 * <p>
 * Cards are 0-51: rank = card % 13 + 1 (1 = Ace, 11-13 = J/Q/K), suit = card / 13. In spawn it's a
 * table in front of them ({@link BlackjackTable}), anywhere else a chest menu. Main thread only.
 */
final class Blackjack {
    private static final Map<UUID, Blackjack> GAMES = new HashMap<>();
    private static final Map<UUID, Shoe> SHOES = new HashMap<>();

    static final String[] RANKS = {"A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K"};
    static final String[] RANK_NAMES = {"Ace", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten", "Jack", "Queen", "King"};
    static final String[] SUITS = {"♠", "♥", "♦", "♣"};
    static final String[] SUIT_NAMES = {"Spades", "Hearts", "Diamonds", "Clubs"};

    private static final class Shoe {
        final List<Integer> cards = new ArrayList<>();
        int position;
    }

    static final class Hand {
        final List<Integer> cards = new ArrayList<>();
        double bet;
        /** playing, stood, doubled, bust, blackjack */
        String status = "playing";
        boolean splitAces;
        String result;
    }

    final Player player;
    int round;
    double bet, staked, net;
    final List<Hand> hands = new ArrayList<>();
    /** 0 based */
    int current;
    final List<Integer> dealer = new ArrayList<>();
    /** dealing, insurance, playing, dealer, done; null: no hand */
    String phase;
    boolean busy, reveal;
    Double insurance;
    /** "table", "gui" or null */
    String mode;
    BlackjackTable table;
    Gui gui;

    private Blackjack(Player player) {
        this.player = player;
    }

    // ---------- from blackjack.sk ----------

    /** /blackjack [bet] */
    static void command(Player player, String input) {
        Blackjack game = GAMES.get(player.getUniqueId());
        String phase = game == null ? null : game.phase;
        if (input == null || input.isEmpty()) {
            if (phase != null && !phase.equals("done")) {
                game.show();
                return;
            }
            Casino.message(player, "&e/blackjack <bet> &8- &7play a hand of blackjack");
            return;
        }
        if (phase != null && !phase.equals("done")) {
            Casino.message(player, "&cFinish your current hand first.");
            game.show();
            return;
        }
        double bet = SkriptBridge.callNumber("casinoParseBet", -1, player, input);
        if (bet <= 0) return;
        // the last finished hand goes, so the table or menu is picked fresh
        if (game != null) game.cleanup();
        game = GAMES.computeIfAbsent(player.getUniqueId(), uuid -> new Blackjack(player));
        game.start(bet);
    }

    static void quit(Player player) {
        Blackjack game = GAMES.get(player.getUniqueId());
        if (game == null) return;
        if (game.phase != null && !game.phase.equals("done")) game.forceFinish();
        game.cleanup();
    }

    static void forgetShoe(Player player) {
        SHOES.remove(player.getUniqueId());
    }

    /** scripts unloading: unfinished hands are refunded */
    static void closeAll() {
        for (Blackjack game : new ArrayList<>(GAMES.values())) {
            if (game.phase != null && !game.phase.equals("done")) {
                Casino.addMoney(game.player, game.staked);
                Casino.message(game.player, "&8[&6Blackjack&8] &7Your hand was refunded (&f$" + Casino.plain(game.staked) + "&7) because the casino reloaded.");
            }
            game.phase = null;
            boolean open = game.gui != null && game.gui.isOpen();
            game.cleanup();
            if (open) game.player.closeInventory();
        }
        GAMES.clear();
    }

    // ---------- cards ----------

    int draw() {
        Shoe shoe = SHOES.computeIfAbsent(player.getUniqueId(), uuid -> new Shoe());
        if (shoe.cards.isEmpty() || shoe.position >= 234) {
            shoe.cards.clear();
            for (int i = 0; i < 312; i++) shoe.cards.add(i % 52);
            Collections.shuffle(shoe.cards);
            shoe.position = 0;
            Casino.message(player, "&8[&6Blackjack&8] &7The dealer shuffles a fresh 6-deck shoe.");
        }
        return shoe.cards.get(shoe.position++);
    }

    static int rank(int card) {
        return card % 13 + 1;
    }

    static int value(int card) {
        return Math.min(rank(card), 10);
    }

    static int total(List<Integer> cards) {
        int sum = 0;
        boolean ace = false;
        for (int card : cards) {
            if (rank(card) == 1) ace = true;
            sum += value(card);
        }
        return ace && sum <= 11 ? sum + 10 : sum;
    }

    static boolean soft(List<Integer> cards) {
        int sum = 0;
        boolean ace = false;
        for (int card : cards) {
            if (rank(card) == 1) ace = true;
            sum += value(card);
        }
        return ace && sum <= 11;
    }

    static String totalText(List<Integer> cards) {
        int total = total(cards);
        if (total > 21) return "&c" + total + " (bust)";
        if (cards.size() == 2 && total == 21) return "&6&l21 (blackjack)";
        if (soft(cards) && total < 21) return "&fsoft " + total;
        return "&f" + total;
    }

    static ItemStack cardItem(int card) {
        int rank = rank(card), suit = card / 13;
        String color = suit == 1 || suit == 2 ? "&c" : "&f";
        ItemStack item = Casino.item(Material.PAPER, color + "&l" + RANKS[rank - 1] + SUITS[suit], "&7" + RANK_NAMES[rank - 1] + " of " + SUIT_NAMES[suit]);
        if (rank >= 2 && rank <= 10) item.setAmount(rank);
        return item;
    }

    Hand hand() {
        return hands.get(current);
    }

    // ---------- flow ----------

    private void later(int ticks, Runnable run) {
        int at = round;
        Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
            if (round == at && player.isOnline()) run.run();
        }, ticks);
    }

    void start(double newBet) {
        if (Casino.balance(player) < newBet) {
            Casino.message(player, "&cYou don't have enough money for a &f" + Casino.money(newBet) + " &cbet.");
            return;
        }
        Casino.takeMoney(player, newBet);
        round++;
        hands.clear();
        dealer.clear();
        insurance = null;
        reveal = false;
        net = 0;
        bet = newBet;
        staked = newBet;
        Hand first = new Hand();
        first.bet = newBet;
        hands.add(first);
        current = 0;
        phase = "dealing";
        busy = true;

        // in spawn a table in front of them, anywhere else the menu
        if (mode == null) mode = Casino.inSpawn(player) ? "table" : "gui";
        if (mode.equals("table") && (table == null || table.closed())) {
            table = BlackjackTable.create(this);
            if (table == null) {
                Casino.message(player, "&8[&6Blackjack&8] &7There's no room for a table here, opening the menu instead.");
                mode = "gui";
            }
        }
        if (mode.equals("table")) {
            render();
        } else {
            if (gui == null) gui = new Gui(this);
            render();
            if (!gui.isOpen()) gui.open();
        }
        // player, dealer, player, dealer (the hole card)
        deal(1);
    }

    private void deal(int number) {
        later(6, () -> {
            if (number % 2 == 1) hands.getFirst().cards.add(draw());
            else dealer.add(draw());
            render();
            Casino.sound(player, "minecraft:item.book.page_turn", 1, 1.2f);
            if (number < 4) {
                deal(number + 1);
                return;
            }
            busy = false;
            if (rank(dealer.getFirst()) == 1) {
                phase = "insurance";
                render();
                Casino.message(player, "&8[&6Blackjack&8] &eThe dealer is showing an Ace. Insurance?");
                Casino.sound(player, "minecraft:block.note_block.bell", 1, 1);
                return;
            }
            afterInsurance();
        });
    }

    private void afterInsurance() {
        int up = value(dealer.getFirst());
        boolean dealerBlackjack = total(dealer) == 21;
        boolean playerBlackjack = total(hands.getFirst().cards) == 21;
        if (playerBlackjack) hands.getFirst().status = "blackjack";
        // the dealer peeks with an Ace or a 10 showing
        if (up == 1 || up == 10) {
            if (dealerBlackjack) {
                Casino.message(player, "&8[&6Blackjack&8] &cThe dealer peeks... &lBLACKJACK!");
                reveal = true;
                settle();
                return;
            }
            if (insurance != null) Casino.message(player, "&8[&6Blackjack&8] &7The dealer doesn't have blackjack. Insurance lost.");
        }
        if (playerBlackjack) {
            Casino.sound(player, "minecraft:entity.player.levelup", 1, 1.5f);
            dealerTurn();
            return;
        }
        phase = "playing";
        busy = false;
        render();
    }

    /** on to the next unfinished hand, or the dealer if there are none */
    private void next() {
        for (int h = current + 1; h < hands.size(); h++) {
            Hand hand = hands.get(h);
            if (!hand.status.equals("playing")) continue;
            if (total(hand.cards) == 21) {
                hand.status = "stood";
                continue;
            }
            current = h;
            render();
            Casino.sound(player, "minecraft:block.note_block.pling", 0.6f, 1.4f);
            return;
        }
        dealerTurn();
    }

    private void dealerTurn() {
        phase = "dealer";
        busy = true;
        reveal = true;
        render();
        Casino.sound(player, "minecraft:item.book.page_turn", 1, 0.9f);
        // the dealer only draws if one of their hands still needs beating
        boolean contest = false;
        for (Hand hand : hands) if (hand.status.equals("stood") || hand.status.equals("doubled")) contest = true;
        if (contest) later(12, this::dealerDraw);
        else later(8, this::settle);
    }

    private void dealerDraw() {
        if (total(dealer) >= 17) {
            settle();
            return;
        }
        dealer.add(draw());
        render();
        Casino.sound(player, "minecraft:item.book.page_turn", 1, 1.2f);
        later(12, this::dealerDraw);
    }

    private void settle() {
        reveal = true;
        int dealerTotal = total(dealer);
        boolean dealerBlackjack = dealer.size() == 2 && dealerTotal == 21;
        double returned = 0;
        for (Hand hand : hands) {
            int total = total(hand.cards);
            double back = 0;
            String result;
            if (hand.status.equals("bust")) {
                result = "&c&lBUST";
            } else if (hand.status.equals("blackjack")) {
                if (dealerBlackjack) {
                    back = hand.bet;
                    result = "&e&lPUSH";
                } else {
                    back = hand.bet * 2.5;
                    result = "&6&lBLACKJACK! &a+" + Casino.money(hand.bet * 1.5);
                }
            } else if (dealerBlackjack) {
                result = "&c&lLOSE &7(dealer blackjack)";
            } else if (dealerTotal > 21) {
                back = hand.bet * 2;
                result = "&a&lWIN &a+" + Casino.money(hand.bet) + " &7(dealer bust)";
            } else if (total > dealerTotal) {
                back = hand.bet * 2;
                result = "&a&lWIN &a+" + Casino.money(hand.bet);
            } else if (total == dealerTotal) {
                back = hand.bet;
                result = "&e&lPUSH";
            } else {
                result = "&c&lLOSE";
            }
            hand.result = result;
            returned += back;
        }
        String insuranceText = null;
        if (insurance != null && dealerBlackjack) {
            returned += insurance * 3;
            insuranceText = "&aInsurance paid &f" + Casino.money(insurance * 2) + "&a.";
        }
        if (returned > 0) Casino.addMoney(player, returned);
        net = returned - staked;
        Casino.stat(player, "blackjack", staked, returned);

        phase = "done";
        busy = false;
        if (!player.isOnline()) return;
        render();

        Casino.message(player, "&8[&6Blackjack&8] &7Dealer: " + totalText(dealer));
        for (int h = 0; h < hands.size(); h++) {
            String label = hands.size() > 1 ? "Hand " + (h + 1) : "Your hand";
            Casino.message(player, "&8[&6Blackjack&8] &7" + label + ": " + totalText(hands.get(h).cards) + " &8- " + hands.get(h).result);
        }
        if (insuranceText != null) Casino.message(player, "&8[&6Blackjack&8] " + insuranceText);
        Casino.message(player, "&8[&6Blackjack&8] &7Net: " + Casino.signed(net));
        if (net > 0) {
            Casino.subtitle(player, "&a&lYOU WIN &8» " + Casino.signed(net), 2);
            Casino.sound(player, "minecraft:entity.player.levelup", 1, 1.2f);
        } else if (net == 0) {
            Casino.subtitle(player, "&e&lPUSH &8» &7Bet returned", 2);
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 1);
        } else {
            Casino.subtitle(player, "&c&lDEALER WINS &8» " + Casino.signed(net), 2);
            Casino.sound(player, "minecraft:entity.villager.no", 1, 0.8f);
        }
    }

    /** finishes the hand at once, no animations (they're leaving) */
    private void forceFinish() {
        round++;
        while (dealer.size() < 2) dealer.add(draw());
        boolean contest = false;
        for (Hand hand : hands) {
            while (hand.cards.size() < 2) hand.cards.add(draw());
            if (hand.status.equals("playing")) {
                hand.status = "stood";
                if (hands.size() == 1 && total(hand.cards) == 21) hand.status = "blackjack";
            }
            if (hand.status.equals("stood") || hand.status.equals("doubled")) contest = true;
        }
        if (dealer.size() == 2 && total(dealer) == 21) contest = false;
        if (contest) while (total(dealer) < 17) dealer.add(draw());
        settle();
    }

    void cleanup() {
        round++;
        phase = null;
        GAMES.remove(player.getUniqueId());
        if (table != null) {
            table.close(player.isOnline());
            table = null;
        }
        mode = null;
    }

    /** back to a hand in progress: the menu, or a fresh table in front of them */
    void show() {
        if ("table".equals(mode)) {
            if (table != null) table.close(true);
            table = BlackjackTable.create(this);
            if (table != null) {
                render();
                return;
            }
            Casino.message(player, "&8[&6Blackjack&8] &7There's no room for a table here, opening the menu instead.");
            mode = "gui";
        }
        if (gui == null) gui = new Gui(this);
        render();
        gui.open();
    }

    /** every button, from the menu or the table */
    void action(String action) {
        if (busy || phase == null) return;
        switch (phase) {
            case "playing" -> {
                switch (action) {
                    case "hit" -> hit();
                    case "stand" -> stand();
                    case "double" -> {
                        if (canDouble()) doubleDown();
                    }
                    case "split" -> {
                        if (canSplit()) split();
                    }
                    default -> {}
                }
            }
            case "insurance" -> {
                if (action.equals("insure")) insurance(true);
                else if (action.equals("no insurance")) insurance(false);
            }
            case "done" -> {
                double next = bet;
                switch (action) {
                    case "half" -> next = Math.max(Math.floor(bet / 2), Casino.minBet());
                    case "double bet" -> next = bet * 2;
                    case "leave" -> {
                        if ("gui".equals(mode)) player.closeInventory();
                        else cleanup();
                        return;
                    }
                    case "again" -> {}
                    default -> {
                        return;
                    }
                }
                if (Casino.overMax(next)) {
                    Casino.message(player, "&cThe maximum bet is &f" + Casino.money(Casino.maxBet()) + "&c.");
                    return;
                }
                start(next);
            }
            default -> {}
        }
    }

    // ---------- actions ----------

    boolean canDouble() {
        Hand hand = hand();
        return hand.cards.size() == 2 && !hand.splitAces && Casino.balance(player) >= hand.bet;
    }

    boolean canSplit() {
        Hand hand = hand();
        return hands.size() < 4 && hand.cards.size() == 2 && value(hand.cards.get(0)) == value(hand.cards.get(1))
                && !hand.splitAces && Casino.balance(player) >= hand.bet;
    }

    private void hit() {
        Hand hand = hand();
        hand.cards.add(draw());
        Casino.sound(player, "minecraft:item.book.page_turn", 1, 1.2f);
        int total = total(hand.cards);
        if (total > 21) {
            hand.status = "bust";
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.6f);
            next();
        } else if (total == 21) {
            hand.status = "stood";
            next();
        } else {
            render();
        }
    }

    private void stand() {
        hand().status = "stood";
        Casino.sound(player, "minecraft:block.wooden_button.click_on", 1, 1);
        next();
    }

    private void doubleDown() {
        Hand hand = hand();
        Casino.takeMoney(player, hand.bet);
        staked += hand.bet;
        hand.bet *= 2;
        hand.cards.add(draw());
        Casino.sound(player, "minecraft:block.note_block.chime", 1, 1);
        if (total(hand.cards) > 21) {
            hand.status = "bust";
            Casino.sound(player, "minecraft:block.note_block.bass", 1, 0.6f);
        } else {
            hand.status = "doubled";
        }
        next();
    }

    private void split() {
        Hand hand = hand();
        Casino.takeMoney(player, hand.bet);
        staked += hand.bet;
        busy = true;
        Hand second = new Hand();
        second.bet = hand.bet;
        second.cards.add(hand.cards.remove(1));
        hands.add(second);
        boolean aces = rank(hand.cards.getFirst()) == 1;
        if (aces) {
            hand.splitAces = true;
            second.splitAces = true;
        }
        render();
        Casino.sound(player, "minecraft:block.note_block.chime", 1, 1.4f);
        later(6, () -> {
            hand.cards.add(draw());
            render();
            Casino.sound(player, "minecraft:item.book.page_turn", 1, 1.2f);
            later(6, () -> {
                second.cards.add(draw());
                Casino.sound(player, "minecraft:item.book.page_turn", 1, 1.2f);
                busy = false;
                if (aces) {
                    hand.status = "stood";
                    second.status = "stood";
                    next();
                } else if (total(hand.cards) == 21) {
                    hand.status = "stood";
                    next();
                } else {
                    render();
                }
            });
        });
    }

    private void insurance(boolean take) {
        if (take) {
            double cost = bet / 2;
            if (Casino.balance(player) < cost) {
                Casino.message(player, "&cYou can't afford insurance.");
                return;
            }
            Casino.takeMoney(player, cost);
            staked += cost;
            insurance = cost;
            Casino.message(player, "&8[&6Blackjack&8] &7You took insurance for &f" + Casino.money(cost) + "&7.");
        }
        afterInsurance();
    }

    // ---------- drawing ----------

    void render() {
        if ("table".equals(mode)) {
            if (table != null && !table.closed()) table.render();
        } else if (gui != null) {
            gui.render();
        }
    }

    String statusText(int h) {
        Hand hand = hands.get(h);
        if (hand.result != null) return hand.result;
        return switch (hand.status) {
            case "bust" -> "&c&lBUST";
            case "blackjack" -> "&6&lBLACKJACK!";
            case "doubled" -> "&6Doubled";
            case "stood" -> "&7Standing";
            default -> h == current ? "&aYour turn" : "&7Waiting";
        };
    }

    // ---------- the chest menu ----------

    static final class Gui extends CasinoMenu {
        private final Blackjack game;

        Gui(Blackjack game) {
            super(game.player, 6, "&8Blackjack");
            this.game = game;
        }

        void render() {
            ItemStack[] slots = new ItemStack[54];
            ItemStack filler = Casino.filler(Material.GRAY_STAINED_GLASS_PANE);
            java.util.Arrays.fill(slots, filler);

            String dealerText;
            if (game.reveal) dealerText = "&7Total: " + totalText(game.dealer);
            else if (!game.dealer.isEmpty()) dealerText = "&7Showing: &f" + total(List.of(game.dealer.getFirst()));
            else dealerText = "&7Dealing...";
            slots[0] = Casino.item(Material.WITHER_SKELETON_SKULL, "&c&lDealer", dealerText, "&8Stands on all 17s");
            for (int n = 1; n <= Math.min(7, game.dealer.size()); n++) {
                slots[1 + n] = n == 2 && !game.reveal
                        ? Casino.item(Material.BLUE_STAINED_GLASS, "&9&l?", "&7The dealer's hole card.")
                        : cardItem(game.dealer.get(n - 1));
            }

            for (int h = 0; h < game.hands.size(); h++) {
                Hand hand = game.hands.get(h);
                int row = 9 * (h + 1);
                String name = game.hands.size() > 1 ? "&b&lHand " + (h + 1) : "&b&lYour Hand";
                slots[row] = Casino.item(Casino.head(player), name, List.of("&7Total: " + totalText(hand.cards),
                        "&7Bet: &f" + Casino.money(hand.bet), "", game.statusText(h)));
                if ("playing".equals(game.phase) && h == game.current) {
                    slots[row + 1] = Casino.item(Material.LIME_STAINED_GLASS_PANE, "&a&l▶ Playing this hand", "");
                }
                for (int n = 1; n <= Math.min(7, hand.cards.size()); n++) slots[row + 1 + n] = cardItem(hand.cards.get(n - 1));
            }

            slots[45] = Casino.item(Material.GOLD_INGOT, "&6&lTotal Bet: &f" + Casino.money(game.staked), "&7Balance: &f" + Casino.money(Casino.balance(player)));
            slots[53] = Casino.item(Material.BOOK, "&f&lRules", "&7Blackjack pays &f3:2", "&7Dealer stands on &fall 17s", "&7Insurance pays &f2:1",
                    "&7Double down on any two cards", "&7Split pairs up to &f4 &7hands", "&7Split aces get one card each");

            String phase = game.phase == null ? "" : game.phase;
            switch (phase) {
                case "playing" -> {
                    double bet = game.hand().bet;
                    slots[47] = Casino.item(Material.LIME_CONCRETE, "&a&lHIT", "&7Take another card.");
                    slots[48] = Casino.item(Material.RED_CONCRETE, "&c&lSTAND", "&7Keep this hand.");
                    if (game.canDouble()) slots[49] = Casino.item(Material.GOLD_BLOCK, "&6&lDOUBLE DOWN", "&7Double your bet and take",
                            "&7exactly one more card.", "", "&7Costs &f" + Casino.money(bet));
                    if (game.canSplit()) slots[50] = Casino.item(Material.SHEARS, "&d&lSPLIT", "&7Split your pair into two hands.", "", "&7Costs &f" + Casino.money(bet));
                }
                case "insurance" -> {
                    slots[48] = Casino.item(Material.EMERALD, "&a&lTAKE INSURANCE", "&7The dealer is showing an Ace.",
                            "&7Pays &f2:1 &7if they have blackjack.", "", "&7Costs &f" + Casino.money(game.bet / 2));
                    slots[50] = Casino.item(Material.BARRIER, "&c&lNO INSURANCE", "&7Play on without insurance.");
                }
                case "done" -> {
                    double bet = game.bet, half = Math.max(Math.floor(bet / 2), Casino.minBet());
                    slots[47] = Casino.item(Material.LIME_DYE, "&a&lPLAY AGAIN &7(½ bet)", "&7Bet: &f" + Casino.money(half));
                    slots[48] = Casino.item(Material.LIME_CONCRETE, "&a&lPLAY AGAIN", "&7Bet: &f" + Casino.money(bet));
                    slots[49] = Casino.item(Material.EMERALD_BLOCK, "&a&lPLAY AGAIN &7(2x bet)", "&7Bet: &f" + Casino.money(bet * 2));
                    slots[51] = Casino.item(Material.OAK_DOOR, "&c&lLEAVE", "&7Close the table.");
                    slots[46] = Casino.item(Material.PAPER, "&f&lResult: " + Casino.signed(game.net), "");
                }
                case "dealer" -> slots[49] = Casino.item(Material.CLOCK, "&7Dealer's turn...", "");
                default -> slots[49] = Casino.item(Material.CLOCK, "&7Dealing...", "");
            }
            for (int slot = 0; slot < 54; slot++) set(slot, slots[slot]);
        }

        @Override
        void click(int slot, ClickType type) {
            if (game.busy || game.phase == null) return;
            String action = null;
            switch (game.phase) {
                case "playing" -> {
                    String[] actions = {"hit", "stand", "double", "split"};
                    if (slot >= 47 && slot <= 50) action = actions[slot - 47];
                }
                case "insurance" -> action = slot == 48 ? "insure" : slot == 50 ? "no insurance" : null;
                case "done" -> {
                    String[] actions = {"half", "again", "double bet", null, "leave"};
                    if (slot >= 47 && slot <= 51) action = actions[slot - 47];
                }
                default -> {}
            }
            if (action != null) game.action(action);
        }

        @Override
        void closed() {
            if (game.gui != this) return;
            if ("done".equals(game.phase)) game.cleanup();
            else if (game.phase != null && GAMES.get(player.getUniqueId()) == game) {
                Casino.message(player, "&8[&6Blackjack&8] &eYour hand is still on the table. Type &f/blackjack &eto get back to it.");
            }
        }
    }

    // ---------- the table ----------

    static final class BlackjackTable extends Table {
        static final double CARD_X = -0.9, CARD_SPACING = 0.42, LABEL_X = -1.85, BUTTON_X = 2.2, DEALER_Y = 0.68, HAND_Y = 0,
                HAND_SPACING = 0.75, TITLE_Y = 1.62, BUTTON_TOP = 0.88, BUTTON_SPACING = 0.3, LINE_HEIGHT = 0.25;
        static final float CARD_SCALE = 0.8f;
        /** cards are 2 lines at card scale: panels are centered on their middle */
        static final double CARD_MID = LINE_HEIGHT * CARD_SCALE;
        static final Color PANEL = rgb(0, 0, 0, 110), CARD = rgb(245, 245, 245, 255), HIDDEN = rgb(40, 70, 190, 255),
                GREEN = rgb(30, 140, 50, 200), RED = rgb(170, 35, 35, 200), GOLD = rgb(190, 140, 20, 200),
                PURPLE = rgb(120, 50, 160, 200), GRAY = rgb(70, 70, 70, 200);

        private final Blackjack game;
        private double lift;

        private BlackjackTable(Blackjack game, Location origin, Vector forward) {
            super(game.player, origin, forward, 12);
            this.game = game;
        }

        /** null (nothing built) if there's no room */
        static BlackjackTable create(Blackjack game) {
            Vector forward = forward(game.player.getLocation().getYaw());
            // it only grows upward (split hands lift it): check from the lowest hand up to the title with all 4 hands
            double top = TITLE_Y + 0.45 + 3 * HAND_SPACING;
            Location origin = findOrigin(game.player, forward, new double[]{3.6, 3.2, 2.8}, -0.6, -2.45, 2.85, -0.4, top, 0.85);
            if (origin == null) return null;
            BlackjackTable table = new BlackjackTable(game, origin, forward);
            Casino.sound(game.player, "minecraft:block.chain.place", 1, 0.8f);
            return table;
        }

        /** a text display that glides when it moves */
        private FakeEntity text(String key, double x, double y, String text, float scale, Color background, boolean slide) {
            boolean fresh = !has(key);
            if (fresh && slide) {
                // new cards fly in from the shoe (top right)
                FakeEntity entity = text(key, BUTTON_X, 1.4, 0, text, scale, background);
                entity.display().setTeleportDuration(5);
                Location target = pos(x, y, 0);
                later(1, () -> entity.moveTo(target));
                return entity;
            }
            FakeEntity entity = text(key, x, y, 0, text, scale, background);
            if (fresh) entity.display().setTeleportDuration(5);
            return entity;
        }

        private void panel(String key, double x, double mid, List<String> lines, float scale) {
            boolean fresh = !has(key);
            FakeEntity entity = panel(key, x, mid, 0, lines, scale, PANEL);
            if (fresh) entity.display().setTeleportDuration(5);
        }

        private void button(int slot, String action, String label, Color background) {
            double y = BUTTON_TOP - (slot - 1) * BUTTON_SPACING;
            text("button " + slot, BUTTON_X, y, " " + label + " ", 0.9f, background, false);
            box("box " + slot, BUTTON_X, y - 0.02, 0, 0.8, 0.26, action, "button " + slot);
        }

        private void noButton(int slot) {
            remove("button " + slot);
            remove("box " + slot);
        }

        private static String cardLines(int card) {
            int rank = rank(card), suit = card / 13;
            String color = suit == 1 || suit == 2 ? "&4" : "&0";
            return color + "&l" + RANKS[rank - 1] + "\n" + color + SUITS[suit];
        }

        /** one text display per card in a row: new ones are added, extra ones taken away */
        private void cards(String row, List<Integer> cards, double y, boolean hideSecond) {
            int n = 0;
            for (int card : cards) {
                n++;
                double x = CARD_X + (n - 1) * CARD_SPACING;
                if (hideSecond && n == 2) text("card " + row + " " + n, x, y, "&f&l?\n&f&l?", CARD_SCALE, HIDDEN, true);
                else text("card " + row + " " + n, x, y, cardLines(card), CARD_SCALE, CARD, true);
            }
            for (int extra = n + 1; extra <= n + 12; extra++) remove("card " + row + " " + extra);
        }

        void render() {
            String phase = game.phase == null ? "" : game.phase;
            int hands = game.hands.size();
            // split hands go under the first one and the whole table moves up to make room
            double newLift = (Math.max(hands, 1) - 1) * HAND_SPACING;
            if (newLift != lift) {
                shiftAll(newLift - lift);
                lift = newLift;
            }
            panel("title", 0, TITLE_Y, List.of("&6&lBLACKJACK", "&7Total bet: &f" + Casino.money(game.staked) + " &8| &7Balance: &f"
                    + Casino.money(Casino.balance(player))), 0.8f);

            String dealerText;
            if (game.reveal) dealerText = totalText(game.dealer);
            else if (!game.dealer.isEmpty()) dealerText = "&7showing &f" + total(List.of(game.dealer.getFirst()));
            else dealerText = "&7...";
            panel("label dealer", LABEL_X, DEALER_Y + CARD_MID, List.of("&c&lDEALER", dealerText), 0.6f);
            cards("dealer", game.dealer, DEALER_Y, !game.reveal);

            for (int h = 1; h <= 4; h++) {
                double y = HAND_Y - (h - 1) * HAND_SPACING;
                if (h > hands) {
                    remove("label " + h);
                    for (int c = 1; c <= 12; c++) remove("card " + h + " " + c);
                    continue;
                }
                Hand hand = game.hands.get(h - 1);
                String status = game.statusText(h - 1);
                // the dealer's label already says bust / blackjack: keep the hand's narrow
                if (hand.result != null) status = status.replace(" &7(dealer bust)", "").replace(" &7(dealer blackjack)", "");
                String name = hands > 1 ? "&b&lHAND " + h : "&b&lYOU";
                if (phase.equals("playing") && h - 1 == game.current) name = "&a▶ " + name;
                String totalText = switch (hand.status) {
                    case "blackjack" -> "&6&l" + total(hand.cards);
                    case "bust" -> "&c" + total(hand.cards);
                    default -> totalText(hand.cards);
                };
                panel("label " + h, LABEL_X, y + CARD_MID, List.of(name + " &7" + Casino.money(hand.bet), totalText, status), 0.55f);
                cards(String.valueOf(h), hand.cards, y, false);
            }

            switch (phase) {
                case "playing" -> {
                    double bet = game.hand().bet;
                    button(1, "hit", "&f&lHIT", GREEN);
                    button(2, "stand", "&f&lSTAND", RED);
                    if (game.canDouble()) button(3, "double", "&f&lDOUBLE &7(" + Casino.money(bet) + ")", GOLD);
                    else noButton(3);
                    if (game.canSplit()) button(4, "split", "&f&lSPLIT &7(" + Casino.money(bet) + ")", PURPLE);
                    else noButton(4);
                    noButton(5);
                }
                case "insurance" -> {
                    button(1, "insure", "&f&lINSURANCE &7(" + Casino.money(game.bet / 2) + ")", GREEN);
                    button(2, "no insurance", "&f&lNO INSURANCE", RED);
                    for (int slot = 3; slot <= 5; slot++) noButton(slot);
                }
                case "done" -> {
                    double bet = game.bet;
                    button(1, "again", "&f&lPLAY AGAIN &7(" + Casino.money(bet) + ")", GREEN);
                    button(2, "double bet", "&f&l2x BET &7(" + Casino.money(bet * 2) + ")", GOLD);
                    button(3, "half", "&f&l½ BET &7(" + Casino.money(Math.max(Math.floor(bet / 2), Casino.minBet())) + ")", GRAY);
                    noButton(4);
                    button(5, "leave", "&f&lLEAVE", RED);
                }
                default -> {
                    for (int slot = 1; slot <= 5; slot++) noButton(slot);
                }
            }
        }

        @Override
        void click(String action) {
            Casino.sound(player, "minecraft:ui.button.click", 0.5f, 1.2f);
            game.action(action);
        }

        @Override
        void walkedAway() {
            game.table = null;
            if ("done".equals(game.phase)) {
                game.cleanup();
            } else {
                Casino.message(player, "&8[&6Blackjack&8] &eYou walked away from the table. Type &f/blackjack &eto bring it back.");
            }
        }
    }
}
