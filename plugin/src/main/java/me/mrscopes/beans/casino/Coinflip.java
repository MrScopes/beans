package me.mrscopes.beans.casino;

import me.mrscopes.beans.menu.FakeEntity;
import me.mrscopes.beans.menu.FakeScene;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Coinflip: someone posts an amount (taken right away), someone else matches it and the winner takes
 * the pot. Posted flips ({coinflips::<uuid>::...}) and decided ones not paid out yet ({coinflip
 * pending::<id>::...}) stay in the scripts' variables, so a restart loses nothing. Players in spawn
 * watch a floating head "coin" land on the winner. Main thread only.
 */
final class Coinflip {
    private static final List<Flip> FLIPS = new ArrayList<>();

    private Coinflip() {}

    static double tax() {
        return SkriptBridge.number(SkriptBridge.get("-coinflip tax"), 0);
    }

    static double announce() {
        return SkriptBridge.number(SkriptBridge.get("-coinflip announce"), 10000);
    }

    static double headRotation() {
        return SkriptBridge.number(SkriptBridge.get("-coinflip head rotation"), 180);
    }

    // ---------- from coinflip.sk ----------

    /** /coinflip [amount | cancel | help] */
    static void command(Player player, String input) {
        if (input == null || input.isEmpty()) {
            new Gui(player).open();
            return;
        }
        if (input.equalsIgnoreCase("cancel")) {
            cancel(player);
            return;
        }
        if (input.equalsIgnoreCase("help")) {
            Casino.message(player, "&e/cf <amount> &8- &7post a coinflip");
            Casino.message(player, "&e/cf &8- &7browse coinflips");
            Casino.message(player, "&e/cf cancel &8- &7cancel your coinflip");
            return;
        }
        String key = SkriptBridge.key(player);
        Object posted = SkriptBridge.get("coinflips::" + key + "::amount");
        if (posted != null) {
            Casino.message(player, "&cYou already have a coinflip up for &f" + Casino.money(SkriptBridge.number(posted, 0)) + "&c. Use &f/cf cancel &cfirst.");
            return;
        }
        double bet = SkriptBridge.callNumber("casinoParseBet", -1, player, input);
        if (bet <= 0) return;
        Casino.takeMoney(player, bet);
        SkriptBridge.set("coinflips::" + key + "::player", player);
        SkriptBridge.set("coinflips::" + key + "::amount", bet == Math.rint(bet) ? (Object) (long) bet : (Object) bet);
        SkriptBridge.set("coinflips::" + key + "::created", new ch.njol.skript.util.Date());
        Casino.message(player, "&8[&eCoinflip&8] &7You posted a coinflip for &f" + Casino.money(bet) + "&7. Cancel it with &f/cf cancel&7.");
        if (bet >= announce()) Casino.broadcast("&8[&eCoinflip&8] &b" + Casino.name(player) + " &7posted a &f" + Casino.money(bet) + " &7coinflip! &e/cf");
        refreshAll();
    }

    static void cancel(Player player) {
        String key = SkriptBridge.key(player);
        Object posted = SkriptBridge.get("coinflips::" + key + "::amount");
        if (posted == null) {
            Casino.message(player, "&cYou don't have an active coinflip.");
            return;
        }
        double amount = SkriptBridge.number(posted, 0);
        deletePosted(key);
        Casino.addMoney(player, amount);
        Casino.message(player, "&8[&eCoinflip&8] &7Your coinflip was cancelled and &f" + Casino.money(amount) + " &7was refunded.");
        refreshAll();
    }

    private static void deletePosted(String key) {
        SkriptBridge.delete("coinflips::" + key + "::*");
    }

    static void refreshAll() {
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getOpenInventory().getTopInventory().getHolder() instanceof Gui gui) gui.fill();
        }
    }

    static void quit(Player player) {
        // their flips still finish (the scene stops sending once they're gone)
    }

    /** scripts unloading: every flip being animated is paid now (the result was decided already) */
    static void closeAll() {
        for (Flip flip : new ArrayList<>(FLIPS)) flip.finishNow();
        FLIPS.clear();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getOpenInventory().getTopInventory().getHolder() instanceof Gui) online.closeInventory();
        }
    }

    /** pays a decided flip exactly once (safe to call twice) */
    static void payout(String id) {
        Object winner = SkriptBridge.get("coinflip pending::" + id + "::winner");
        if (!(winner instanceof OfflinePlayer player)) return;
        Casino.addMoney(player, SkriptBridge.number(SkriptBridge.get("coinflip pending::" + id + "::amount"), 0));
        SkriptBridge.delete("coinflip pending::" + id + "::*");
    }

    // ---------- browsing ----------

    static final class Gui extends CasinoMenu {
        private int page = 1;
        private final Map<Integer, String> ids = new HashMap<>();

        Gui(Player player) {
            super(player, 6, "&8Coinflips");
            fill();
        }

        void fill() {
            ids.clear();
            ItemStack[] slots = new ItemStack[54];
            ItemStack filler = Casino.filler(Material.BLACK_STAINED_GLASS_PANE);
            for (int slot = 45; slot < 54; slot++) slots[slot] = filler;

            Map<String, Object> posted = Casino.map("coinflips::*");
            List<String> order = new ArrayList<>();
            Map<String, Double> amounts = new HashMap<>();
            for (Map.Entry<String, Object> entry : posted.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> flip)) continue;
                Object amount = flip.get("amount");
                if (amount == null) continue;
                order.add(entry.getKey());
                amounts.put(entry.getKey(), SkriptBridge.number(amount, 0));
            }
            order.sort((a, b) -> Double.compare(amounts.get(b), amounts.get(a)));

            // 45 a page
            int maxPage = Math.max((int) Math.ceil(order.size() / 45.0), 1);
            page = Math.max(1, Math.min(page, maxPage));
            String mine = SkriptBridge.key(player);
            double balance = Casino.balance(player);
            int slot = 0;
            for (int i = (page - 1) * 45; i < order.size() && slot <= 44; i++) {
                String id = order.get(i);
                Object owner = ((Map<?, ?>) posted.get(id)).get("player");
                double amount = amounts.get(id);
                String click = id.equals(mine) ? "&cClick to cancel your coinflip."
                        : balance < amount ? "&cYou can't afford this one." : "&eClick to flip!";
                ItemStack head = owner instanceof OfflinePlayer offline ? Casino.head(offline) : new ItemStack(Material.PLAYER_HEAD);
                String name = owner instanceof OfflinePlayer offline ? Casino.name(offline) : "?";
                slots[slot] = Casino.item(head, "&b&l" + name, List.of("&7Amount: &f" + Casino.money(amount), "&7Pot: &f" + Casino.money(amount * 2), "", click));
                ids.put(slot, id);
                slot++;
            }
            if (page > 1) slots[48] = Casino.item(Material.RED_STAINED_GLASS_PANE, "&cPrevious Page", "&7Page " + (page - 1) + "/" + maxPage);
            if (page < maxPage) slots[50] = Casino.item(Material.GREEN_STAINED_GLASS_PANE, "&aNext Page", "&7Page " + (page + 1) + "/" + maxPage);
            if (slot == 0) slots[22] = Casino.item(Material.GRAY_DYE, "&7No coinflips right now", "&7Start one with &f/cf <amount>&7.");

            String stats = "casino stats::coinflip::" + mine + "::";
            double played = SkriptBridge.number(SkriptBridge.get(stats + "played"), 0), wins = SkriptBridge.number(SkriptBridge.get(stats + "wins"), 0),
                    profit = SkriptBridge.number(SkriptBridge.get(stats + "profit"), 0);
            slots[49] = Casino.item(Material.SUNFLOWER, "&e&lCoinflip", "&7Post a coinflip with &f/cf <amount>&7.", "&7Someone matches it, the coin flips,",
                    "&7and the winner takes the pot.", "", "&7Page &f" + page + "&7/&f" + maxPage + " &8(" + order.size() + " coinflips)", "",
                    "&7Your wins: &a" + Casino.plain(wins), "&7Your losses: &c" + Casino.plain(played - wins), "&7Profit: " + Casino.signed(profit));
            Object own = SkriptBridge.get("coinflips::" + mine + "::amount");
            if (own != null) {
                slots[45] = Casino.item(Casino.head(player), "&eYour coinflip: &f" + Casino.money(SkriptBridge.number(own, 0)), List.of("&cClick to cancel."));
                ids.put(45, mine);
            }
            for (int i = 0; i < 54; i++) set(i, slots[i]);
        }

        @Override
        void click(int slot, ClickType type) {
            if (slot == 48 || slot == 50) {
                page += slot == 48 ? -1 : 1;
                Casino.sound(player, "minecraft:item.book.page_turn", 1, 1);
                fill();
                return;
            }
            String id = ids.get(slot);
            if (id == null) return;
            Object posted = SkriptBridge.get("coinflips::" + id + "::amount");
            if (posted == null) {
                Casino.message(player, "&cThat coinflip is no longer available.");
                fill();
                return;
            }
            if (id.equals(SkriptBridge.key(player))) {
                cancel(player);
                return;
            }
            double amount = SkriptBridge.number(posted, 0);
            if (Casino.balance(player) < amount) {
                Casino.message(player, "&cYou need &f" + Casino.money(amount) + " &cto match this coinflip.");
                return;
            }
            Object creator = SkriptBridge.get("coinflips::" + id + "::player");
            if (!(creator instanceof OfflinePlayer a)) return;
            Casino.takeMoney(player, amount);
            deletePosted(id);
            player.closeInventory();
            refreshAll();
            play(a, player, amount);
        }
    }

    // ---------- the flip ----------

    private static void play(OfflinePlayer a, Player b, double amount) {
        double pot = amount * 2;
        double payout = pot * (1 - tax() / 100);
        boolean aWins = ThreadLocalRandom.current().nextBoolean();
        OfflinePlayer winner = aWins ? a : b, loser = aWins ? b : a;

        // the result is locked in before the animation, so a restart can't eat the pot
        String id = UUID.randomUUID().toString();
        SkriptBridge.set("coinflip pending::" + id + "::winner", winner);
        SkriptBridge.set("coinflip pending::" + id + "::amount", payout == Math.rint(payout) ? (Object) (long) payout : (Object) payout);

        String nameA = Casino.name(a), nameB = Casino.name(b);
        // online players in spawn watch it, anyone else just gets the result in chat
        List<Player> online = new ArrayList<>();
        online.add(b);
        Player onlineA = a.getPlayer();
        if (onlineA != null && onlineA.isOnline() && onlineA != b) online.add(onlineA);
        List<Player> viewers = new ArrayList<>(), chatOnly = new ArrayList<>();
        for (Player player : online) (Casino.inSpawn(player) ? viewers : chatOnly).add(player);

        // the winner isn't watching: nothing to wait for
        boolean winnerWatching = false;
        for (Player viewer : viewers) if (viewer.getUniqueId().equals(winner.getUniqueId())) winnerWatching = true;
        if (!winnerWatching) payout(id);
        Casino.stat(winner, "coinflip", amount, payout);
        Casino.stat(loser, "coinflip", amount, 0);

        for (Player player : chatOnly) {
            if (player == b) Casino.message(player, "&8[&eCoinflip&8] &7You matched &b" + nameA + "&7's &f" + Casino.money(amount) + " &7coinflip.");
            else Casino.message(player, "&8[&eCoinflip&8] &b" + nameB + " &7matched your &f" + Casino.money(amount) + " &7coinflip.");
            if (player.getUniqueId().equals(winner.getUniqueId())) {
                Casino.message(player, "&8[&eCoinflip&8] &aYou won the coinflip against &b" + Casino.name(loser) + "&a and got &f" + Casino.money(payout) + "&a!");
            } else {
                Casino.message(player, "&8[&eCoinflip&8] &cYou lost the &f" + Casino.money(amount) + " &ccoinflip to &b" + Casino.name(winner) + "&c.");
            }
        }
        if (viewers.isEmpty()) {
            payout(id);
            if (amount >= announce()) {
                Casino.broadcast("&8[&eCoinflip&8] &b" + Casino.name(winner) + " &7won a &f" + Casino.money(pot) + " &7coinflip against &b" + Casino.name(loser) + "&7!");
            }
            return;
        }
        Flip flip = new Flip(id, a, b, aWins, amount, payout, viewers);
        FLIPS.add(flip);
        flip.start();
    }

    /** one flip being watched: a scene per viewer */
    private static final class Flip {
        private final String id;
        private final OfflinePlayer winner, loser;
        private final boolean aWins;
        private final double amount, payout;
        private final String[] names = new String[2];
        private final ItemStack[] heads = new ItemStack[2];
        private final List<View> views = new ArrayList<>();
        private boolean finished;
        /** who matched it */
        private final UUID matcher;

        private static final class View {
            final Player viewer;
            final FakeScene scene;
            /** a, b, coin */
            FakeEntity a, b, coin, labelA, labelB, title;

            View(Player viewer) {
                this.viewer = viewer;
                this.scene = new FakeScene(viewer);
            }

            FakeEntity side(int index) {
                return index == 0 ? a : b;
            }
        }

        Flip(String id, OfflinePlayer a, Player b, boolean aWins, double amount, double payout, List<Player> viewers) {
            this.id = id;
            this.aWins = aWins;
            this.matcher = b.getUniqueId();
            this.winner = aWins ? a : b;
            this.loser = aWins ? b : a;
            this.amount = amount;
            this.payout = payout;
            names[0] = Casino.name(a);
            names[1] = Casino.name(b);
            heads[0] = Casino.head(a);
            heads[1] = Casino.head(b);
            for (Player viewer : viewers) views.add(new View(viewer));
        }

        private int winIndex() {
            return aWins ? 0 : 1;
        }

        private Quaternionf turn(double degrees) {
            return new Quaternionf().rotationY((float) Math.toRadians(degrees));
        }

        private FakeEntity head(View view, Location at, ItemStack head, float size) {
            FakeEntity entity = view.scene.item(at);
            entity.item(head);
            entity.display().setBillboard(Display.Billboard.FIXED);
            entity.scale(size);
            if (headRotation() != 0) entity.rotation(turn(headRotation()));
            return entity;
        }

        private FakeEntity text(View view, Location at, String text) {
            FakeEntity entity = view.scene.text(at);
            entity.display().setBillboard(Display.Billboard.FIXED);
            entity.text(text);
            return entity;
        }

        private static String pad(String... lines) {
            StringBuilder text = new StringBuilder(" ");
            for (String line : lines) text.append("\n ").append(line).append(" ");
            return text.append("\n ").toString();
        }

        void start() {
            double pot = amount * 2;
            for (View view : views) {
                Player viewer = view.viewer;
                double yaw = viewer.getLocation().getYaw();
                Vector forward = Table.forward(yaw);
                Vector right = forward.getCrossProduct(new Vector(0, 1, 0));
                Location center = viewer.getEyeLocation().add(forward.clone().multiply(3.5)).add(0, -0.2, 0);
                // upright and facing straight back at them
                center.setYaw((float) yaw + 180);
                center.setPitch(0);
                Location left = center.clone().add(right.clone().multiply(-1.5)), rightPos = center.clone().add(right.clone().multiply(1.5));
                view.a = head(view, left, heads[0], 0.7f);
                view.b = head(view, rightPos, heads[1], 0.7f);
                view.coin = head(view, center.clone().add(0, 0.2, 0), heads[1 - winIndex()], 1.1f);
                view.labelA = text(view, left.clone().add(0, -0.85, 0), "&b" + names[0]);
                view.labelB = text(view, rightPos.clone().add(0, -0.85, 0), "&b" + names[1]);
                view.title = text(view, center.clone().add(0, 0.95, 0), pad("&e&lCOINFLIP", "&f" + Casino.money(pot)));
                view.scene.flush();
                Casino.sound(viewer, "minecraft:block.chain.place", 1, 0.8f);
            }
            for (View view : views) {
                if (view.viewer.getUniqueId().equals(matcher)) Casino.message(view.viewer, "&8[&eCoinflip&8] &7You matched &b" + names[0] + "&7's &f" + Casino.money(amount) + " &7coinflip! Flipping...");
                else Casino.message(view.viewer, "&8[&eCoinflip&8] &b" + names[1] + " &7matched your &f" + Casino.money(amount) + " &7coinflip! Flipping...");
            }
            Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> step(1), 10);
        }

        /** ticks between quarter turns: fast, then slowing down */
        private static int stepTicks(int step) {
            if (step <= 14) return 2;
            if (step <= 22) return 3;
            if (step <= 27) return 4;
            if (step <= 30) return 6;
            return 9;
        }

        /** every step the coin turns 90 degrees and swaps faces: 32 steps, the last face is the winner */
        private void step(int step) {
            if (finished) return;
            int steps = 32;
            int shown = (steps - step) % 2 == 0 ? winIndex() : 1 - winIndex();
            int ticks = stepTicks(step);
            for (View view : views) {
                if (!view.viewer.isOnline()) continue;
                view.coin.item(heads[shown]);
                view.coin.glide(ticks);
                view.coin.rotation(turn(headRotation() + 90.0 * step));
                FakeEntity big = view.side(shown), small = view.side(1 - shown);
                big.glide(2);
                big.scale(0.85f);
                small.glide(2);
                small.scale(0.6f);
                view.scene.flush();
                Casino.sound(view.viewer, "minecraft:block.note_block.hat", 0.7f, (float) (0.8 + step * 0.035));
                Casino.actionBar(view.viewer, "&f" + names[shown]);
            }
            Bukkit.getScheduler().runTaskLater(Casino.plugin, () -> {
                if (step < steps) step(step + 1);
                else land();
            }, ticks);
        }

        private void land() {
            if (finished) return;
            // does nothing if the winner was paid already
            payout(id);
            int win = winIndex();
            for (View view : views) {
                if (!view.viewer.isOnline()) continue;
                FakeEntity w = view.side(win), l = view.side(1 - win);
                w.glide(12);
                w.scale(1.2f);
                w.translation(0, 0.25f, 0);
                l.glide(12);
                l.scale(0.01f);
                view.coin.glide(12);
                view.coin.scale(1.4f);
                view.title.text(pad("&a&l" + names[win] + " WINS!", "&f" + Casino.money(payout)));
                (win == 0 ? view.labelB : view.labelA).text("&8&m" + names[1 - win]);
                view.scene.flush();
                view.viewer.spawnParticle(Particle.TOTEM_OF_UNDYING, w.location(), 40, 0, 0, 0, 0.35);
                if (view.viewer.getUniqueId().equals(winner.getUniqueId())) {
                    Casino.sound(view.viewer, "minecraft:entity.player.levelup", 1, 1);
                    Casino.sound(view.viewer, "minecraft:entity.firework_rocket.twinkle", 1, 1);
                    Casino.subtitle(view.viewer, "&a&lYOU WON! &8» &f+" + Casino.money(payout), 2);
                    Casino.message(view.viewer, "&8[&eCoinflip&8] &aYou won the coinflip against &b" + Casino.name(loser) + "&a and got &f" + Casino.money(payout) + "&a!");
                } else {
                    Casino.sound(view.viewer, "minecraft:entity.villager.no", 1, 0.8f);
                    Casino.subtitle(view.viewer, "&c&lYOU LOST &8» &f" + names[win] + " &7took the pot", 2);
                    Casino.message(view.viewer, "&8[&eCoinflip&8] &cYou lost the &f" + Casino.money(amount) + " &ccoinflip to &b" + Casino.name(winner) + "&c.");
                }
            }
            if (amount >= announce()) {
                Casino.broadcast("&8[&eCoinflip&8] &b" + Casino.name(winner) + " &7won a &f" + Casino.money(amount * 2) + " &7coinflip against &b" + Casino.name(loser) + "&7!");
            }
            finished = true;
            Bukkit.getScheduler().runTaskLater(Casino.plugin, this::takeDown, 60);
        }

        private void takeDown() {
            for (View view : views) view.scene.close(view.viewer.isOnline());
            FLIPS.remove(this);
        }

        /** the scripts are going: pay now and take it all down */
        void finishNow() {
            payout(id);
            finished = true;
            for (View view : views) view.scene.close(view.viewer.isOnline());
        }
    }
}
