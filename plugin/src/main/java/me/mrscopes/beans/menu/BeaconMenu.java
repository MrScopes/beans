package me.mrscopes.beans.menu;

import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Beacon summoning. Floats in front of the player (only they see it):
 * <ul>
 * <li>menu: pick a type (random, pickaxe, sword, armor, bow), the odds are on the left, then
 * Summon 1x, or as many as they hold up to 10 (that button's only there with 2 or more)</li>
 * <li>summon: the beacon spins up while a ring of particles closes in. Halfway the ring takes the
 * color of the best book coming, then it bursts and the books fly out</li>
 * <li>results: the books stay up with their names: summon again or go back</li>
 * </ul>
 * Look at something and click (either button). Sneak to close; while summoning, sneak skips the
 * animation instead (the books show up at once, then "until out" carries on, or it goes back to
 * the menu). "Auto skip" skips every summon and stays on the results.
 * <p>
 * beacon/summon.sk and beacon.sk keep everything that isn't drawing: counting and taking beacons,
 * rolling the books, their rarity and names, handing them out and announcing them, the odds.
 */
final class BeaconMenu extends Menu {
    static final String[] TYPES = {"random", "pickaxe", "sword", "armor", "bow"};
    /** how close to the crosshair a part must be to be aimed at (1 = dead center) */
    static final double AIM = 0.985;
    /** walking this far away closes it */
    static final double LEAVE = 4;

    private enum State { MENU, SUMMON, RESULTS }

    private record Button(FakeEntity entity, double x, double y, float scale) {}

    private Location origin;
    private Vector right, forward;
    private double depth;
    private Location openedAt;
    private String type;

    /** the backing and its decoration: stays up the whole time */
    private final Set<FakeEntity> keep = new HashSet<>();
    private FakeEntity countText;
    private final Map<String, Button> buttons = new LinkedHashMap<>();
    private final Map<String, FakeEntity> typeItems = new LinkedHashMap<>();
    private final Map<String, FakeEntity> typeLabels = new LinkedHashMap<>();
    private FakeEntity oddsText;
    private FakeEntity skipHint;

    private State state = State.MENU;
    private String hover = "none";
    /** the animation that counts (a new one makes older steps stop) */
    private int anim;
    private boolean skipped;
    /** skipped by the auto skip toggle, not a sneak: stays on the results screen */
    private boolean skippedByToggle;
    private int count;
    /** books not handed out yet: given as they show up, or on close */
    private final List<BeaconRolls.Book> pending = new ArrayList<>();
    /** the names of the books handed out by this summon (said in chat when it's skipped) */
    private final List<String> got = new ArrayList<>();

    private BeaconMenu(Player player) {
        super(player);
    }

    static BeaconMenu open(Player player) {
        BeaconMenu menu = new BeaconMenu(player);
        menu.build();
        return menu;
    }

    private static boolean auto(Player player) {
        return Menus.beaconAuto(player);
    }

    /** "auto skip": every summon skips straight to its results (saved, unlike "until out") */
    private static boolean autoSkip(Player player) {
        return Boolean.TRUE.equals(SkriptBridge.get("bsum skip::" + SkriptBridge.key(player)));
    }

    private static void setAutoSkip(Player player, boolean on) {
        SkriptBridge.set("bsum skip::" + SkriptBridge.key(player), on ? Boolean.TRUE : null);
    }

    // ---------- layout ----------

    private Location pos(double x, double y) {
        return origin.clone().add(right.clone().multiply(x)).add(0, y, 0);
    }

    /**
     * The same spot pulled toward the player. Items turn to face them (and the beacon spins), which
     * swings their edges backwards: this keeps them from clipping into the panel. x and y are pulled
     * in by the same ratio so it lines up with the text from where they stand.
     */
    private Location front(double x, double y) {
        double k = (depth - 0.35) / depth;
        return pos(x * k, y * k).add(forward.clone().multiply(-0.35));
    }

    private void build() {
        Location eye = player.getEyeLocation();
        float yaw = player.getLocation().getYaw();
        forward = forward(yaw);
        right = rightOf(forward);
        // a spot that doesn't clip into blocks (the odds panel sticks out to the left)
        for (double distance : new double[]{4.2, 3.6, 3}) {
            Location attempt = eye.clone().add(forward.clone().multiply(distance));
            if (Menus.areaClear(attempt, forward, right, -3.5, 3.5, -1.7, 1.8, 1 - distance, 0.3)) {
                origin = attempt;
                depth = distance;
                break;
            }
        }
        // no room anywhere: put it up anyway
        if (origin == null) {
            origin = eye.clone().add(forward.clone().multiply(3));
            depth = 3;
        }
        origin.setYaw(yaw + 180);
        origin.setPitch(0);
        openedAt = player.getLocation();
        Object saved = SkriptBridge.get("bsum type::" + SkriptBridge.key(player));
        type = saved instanceof String text ? text : "random";

        catcherOn();
        panel();
        menu();
        soundsFor("beacon sounds", -1);
        sound("minecraft:block.beacon.activate", 0.8f, 1.4f);
        // the click that opened it isn't a click on it
        clickCounts(6);
    }

    private FakeEntity text(double x, double y, String text, float scale, Color background) {
        FakeEntity entity = scene.text(pos(x, y));
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(text);
        entity.background(background);
        entity.scale(scale);
        // wide enough that one-line text stays one line
        entity.lineWidth(400);
        return entity;
    }

    private FakeEntity item(double x, double y, ItemStack item, float scale) {
        FakeEntity entity = scene.item(front(x, y));
        entity.item(item);
        // a few items (shields, tridents) have a big held-in-hand model that sits off center: those
        // are drawn like their inventory icon instead (that mode mirrors items and tilts blocks)
        if (item.getType() == Material.SHIELD || item.getType() == Material.TRIDENT) {
            ((ItemDisplay) entity.bukkit).setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GUI);
        }
        entity.display().setBillboard(Display.Billboard.VERTICAL);
        entity.scale(scale);
        return entity;
    }

    /**
     * A solid rectangle: one text display of a single space, stretched. x is its middle, y its
     * bottom. A space's background is 0.119 by 0.2385 blocks at scale 1, and its middle sits 0.0121
     * blocks right of the display (per 1 of x scale), so it's moved back left by that.
     * depth: how far behind the rest it sits (deeper ones are drawn behind)
     */
    private void rect(double x, double y, double width, double height, Color color, double behind) {
        double sx = width / 0.119;
        double sy = height / 0.2385;
        FakeEntity entity = scene.text(pos(x - 0.0121 * sx, y).add(forward.clone().multiply(behind)));
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(" ");
        entity.background(color);
        entity.scale((float) sx, (float) sy, 1);
        keep.add(entity);
    }

    private void button(String id, FakeEntity entity, double x, double y, float scale) {
        buttons.put(id, new Button(entity, x, y, scale));
    }

    private void panel() {
        // glowing border, then the panel on it, and the divider under the title
        rect(0, -1.6, 6.92, 3.32, argb(255, 70, 190, 255), 0.09);
        rect(0, -1.55, 6.8, 3.2, argb(245, 14, 14, 22), 0.07);
        rect(0, 1.19, 3.6, 0.018, argb(200, 70, 190, 255), 0.05);

        countText = text(2.45, -1.48, " ", 0.4f, CLEAR);
        keep.add(countText);
        renderCount();

        // beacons on each side of the title, gems in the corners
        for (int side = -1; side <= 1; side += 2) {
            keep.add(item(2.1 * side, 1.33, new ItemStack(Material.BEACON), 0.3f));
            for (double y : new double[]{1.45, -1.5}) {
                keep.add(text(3.22 * side, y, "&b◆", 0.5f, CLEAR));
            }
        }
    }

    /** total beacons (balance + inventory), bottom right */
    private void renderCount() {
        countText.text(SkriptBridge.callText("bsumCountText", player));
    }

    /** removes everything but the click box and the panel */
    private void clearParts() {
        for (FakeEntity entity : new ArrayList<>(scene.entities())) {
            if (entity != catcher && !keep.contains(entity)) scene.remove(entity);
        }
        buttons.clear();
        typeItems.clear();
        typeLabels.clear();
        oddsText = null;
        skipHint = null;
        hover = "none";
    }

    // ---------- the menu ----------

    private void menu() {
        clearParts();
        state = State.MENU;
        renderCount();
        text(0, 1.25, "&b&lBEACON SUMMONING", 0.7f, CLEAR);
        for (int i = 0; i < TYPES.length; i++) {
            String kind = TYPES[i];
            // centered on the panel (the odds sit lower, beside the buttons). items are drawn
            // around their middle: the picked one (0.7) reaches 0.35 down, the label is under that
            double x = -1.6 + i * 0.8;
            ItemStack icon = SkriptBridge.callItem("bsumTypeItem", kind);
            FakeEntity entity = item(x, 0.62, icon == null ? new ItemStack(Material.ENCHANTED_BOOK) : icon, 0.5f);
            typeItems.put(kind, entity);
            button("type " + kind, entity, x, 0.62, 0.5f);
            typeLabels.put(kind, text(x, 0.08, typeName(kind), 0.4f, CLEAR));
        }
        renderType();
        // bottom left, beside the summon buttons, under the categories
        oddsText = text(-1.3, -1.35, " ", 0.42f, argb(245, 32, 32, 48));
        oddsText.alignLeft();
        renderOdds();
        summonButtons(-0.4, false, 1.0);
        text(1.0, -1.15, "&7Sneak to close", 0.32f, CLEAR);
    }

    private String typeName(String kind) {
        return SkriptBridge.callText("bsumTypeName", kind);
    }

    /** most summoned at once */
    private static final int MOST = 10;

    /** how many the big button summons: what they hold, up to {@link #MOST} */
    private int many() {
        return (int) Math.min(MOST, Math.max(0, SkriptBridge.callNumber("bsumHand", 0, player)));
    }

    /** Summon 1x / Nx (as many as they hold, up to 10: only with 2 or more, else 1x alone in the
     *  middle), the "until out" toggle (and Back on the results screen) */
    private void summonButtons(double y, boolean back, double center) {
        // until out, auto skip (and back) on a row under the summon buttons
        double autoX = back ? center - 1.05 : center - 0.55;
        double skipX = back ? center + 0.05 : center + 0.55;
        button("auto", text(autoX, y - 0.32, " ", 0.4f, argb(150, 0, 0, 0)), autoX, y - 0.27, 0.4f);
        button("skip", text(skipX, y - 0.32, " ", 0.4f, argb(150, 0, 0, 0)), skipX, y - 0.27, 0.4f);
        if (back) {
            button("back", text(center + 0.95, y - 0.32, " &7Back ", 0.4f, argb(150, 0, 0, 0)), center + 0.95, y - 0.27, 0.4f);
        }
        renderAuto();
        renderSkip();
        int many = many();
        if (many < 2) {
            // greyed out with none to summon with (clicking it still says why)
            FakeEntity one = many < 1
                    ? text(center, y, " &8SUMMON 1x ", 0.5f, argb(150, 30, 30, 30))
                    : text(center, y, " &f&lSUMMON &b&l1x ", 0.5f, argb(190, 20, 70, 100));
            button("summon 1", one, center, y + 0.07, 0.5f);
            return;
        }
        button("summon 1", text(center - 0.6, y, " &f&lSUMMON &b&l1x ", 0.5f, argb(190, 20, 70, 100)), center - 0.6, y + 0.07, 0.5f);
        button("summon many", text(center + 0.6, y, " &f&lSUMMON &d&l" + many + "x ", 0.5f, argb(190, 70, 30, 100)), center + 0.6, y + 0.07, 0.5f);
    }

    /** "summon until out": keep summoning until out of beacons (like the wheel's "spin until out") */
    private void renderAuto() {
        Button button = buttons.get("auto");
        if (button == null) return;
        if (auto(player)) {
            button.entity.text(" &fUntil out  &8[&a&lON&8] ");
            button.entity.background(argb(190, 20, 90, 40));
        } else {
            button.entity.text(" &7Until out  &8[&7OFF&8] ");
            button.entity.background(argb(150, 0, 0, 0));
        }
    }

    private void renderSkip() {
        Button button = buttons.get("skip");
        if (button == null) return;
        if (autoSkip(player)) {
            button.entity.text(" &fAuto skip  &8[&a&lON&8] ");
            button.entity.background(argb(190, 20, 90, 40));
        } else {
            button.entity.text(" &7Auto skip  &8[&7OFF&8] ");
            button.entity.background(argb(150, 0, 0, 0));
        }
    }

    /** the picked type is bigger and its label is marked */
    private void renderType() {
        for (String kind : TYPES) {
            FakeEntity entity = typeItems.get(kind);
            FakeEntity label = typeLabels.get(kind);
            if (entity == null || label == null) continue;
            float scale;
            if (kind.equals(type)) {
                scale = 0.7f;
                label.text("&f» " + typeName(kind) + " &f«");
            } else {
                scale = 0.5f;
                label.text(typeName(kind));
            }
            Button button = buttons.get("type " + kind);
            // only the ones that change size: a glide restarts even at the same size and flashes
            if (button.scale == scale) continue;
            buttons.put("type " + kind, new Button(entity, button.x, button.y, scale));
            entity.scale(("type " + kind).equals(hover) ? scale * 1.2f : scale);
            entity.glide(3);
        }
    }

    void renderOdds() {
        if (oddsText != null) oddsText.text(SkriptBridge.callText("bsumOddsText", type));
    }

    // ---------- aiming and clicking ----------

    private String aimed(double minimum) {
        double best = minimum;
        String found = null;
        for (Map.Entry<String, Button> entry : buttons.entrySet()) {
            double score = aim(pos(entry.getValue().x, entry.getValue().y));
            if (score > best) {
                best = score;
                found = entry.getKey();
            }
        }
        return found;
    }

    /** what they're aiming at grows a bit */
    private void updateHover() {
        String now = aimed(AIM);
        if (now == null) now = "none";
        if (now.equals(hover)) return;
        for (String id : new String[]{hover, now}) {
            Button button = buttons.get(id);
            if (button == null) continue;
            button.entity.scale(id.equals(now) ? button.scale * 1.2f : button.scale);
            button.entity.glide(2);
        }
        hover = now;
        if (!now.equals("none")) sound("minecraft:ui.button.click", 0.15f, 2);
    }

    @Override
    void click() {
        if (!clickCounts(6)) return;
        if (state == State.SUMMON) return;
        String id = aimed(0.97);
        if (id == null) return;
        if (id.startsWith("type ")) {
            String picked = id.substring(5);
            if (!picked.equals(type)) {
                type = picked;
                SkriptBridge.set("bsum type::" + SkriptBridge.key(player), picked);
                renderType();
                renderOdds();
                sound("minecraft:block.note_block.hat", 0.8f, 1.4f);
            }
        } else if (id.equals("summon 1")) {
            summon(1);
        } else if (id.equals("summon many")) {
            // what they hold now (it can have changed since the button was drawn)
            summon(Math.max(1, many()));
        } else if (id.equals("auto")) {
            boolean on = !auto(player);
            Menus.setBeaconAuto(player, on);
            if (on) sound("minecraft:block.stone_button.click_on", 0.8f, 1.3f);
            else sound("minecraft:block.stone_button.click_off", 0.8f, 1);
            renderAuto();
        } else if (id.equals("skip")) {
            boolean on = !autoSkip(player);
            setAutoSkip(player, on);
            if (on) sound("minecraft:block.stone_button.click_on", 0.8f, 1.3f);
            else sound("minecraft:block.stone_button.click_off", 0.8f, 1);
            renderSkip();
        } else if (id.equals("back")) {
            anim++;
            cancelTasks();
            menu();
            sound("minecraft:block.note_block.hat", 0.8f, 1);
        }
    }

    // ---------- summoning ----------

    private void summon(int amount) {
        double hand = SkriptBridge.callNumber("bsumHand", 0, player);
        if (hand < amount) {
            actionBar(hand == 0 ? "&cYou don't have any beacons." : "&cYou need &f" + amount + " &cbeacons.");
            sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            return;
        }
        SkriptBridge.call("bsumTake", player, (long) amount);
        renderCount();
        count = amount;
        pending.clear();
        got.clear();
        int best = 0;
        for (int i = 0; i < amount; i++) {
            BeaconRolls.Book book = BeaconRolls.roll(type, player);
            pending.add(book);
            if (book != null) best = Math.max(best, book.rank());
        }
        clearParts();
        state = State.SUMMON;
        // the best book decides if this summon makes any noise (beacon sounds setting)
        soundsFor("beacon sounds", best);
        animate(best);
    }

    /** the color the ring turns: how good the best book is */
    static Color rankColor(int rank, int t) {
        if (rank >= 5) {
            // ultimate: crimson and gold
            return Math.floorMod(t / 2, 2) == 0 ? Color.fromRGB(255, 50, 50) : Color.fromRGB(255, 213, 79);
        }
        if (rank >= 4) {
            return switch (Math.floorMod(t / 2, 5)) {
                case 0 -> Color.fromRGB(255, 80, 80);
                case 1 -> Color.fromRGB(255, 210, 60);
                case 2 -> Color.fromRGB(90, 255, 120);
                case 3 -> Color.fromRGB(80, 190, 255);
                default -> Color.fromRGB(200, 90, 255);
            };
        }
        if (rank == 3) return Color.fromRGB(210, 80, 255);
        if (rank == 2) return Color.fromRGB(255, 190, 40);
        if (rank == 1) return Color.fromRGB(80, 220, 255);
        return Color.fromRGB(235, 235, 235);
    }

    private static final int ANIMATION_TICKS = 44;

    private void animate(int rank) {
        int token = ++anim;
        skippedByToggle = autoSkip(player);
        skipped = skippedByToggle;
        cancelTasks();
        FakeEntity title = text(0, 1.25, "&b&lSUMMONING...", 0.7f, CLEAR);
        if (!skipped) skipHint = text(0, -1.4, "&7Sneak to skip", 0.32f, CLEAR);

        // the beacon: fixed billboard so it can spin (its yaw is turned with each move)
        FakeEntity beacon = scene.item(front(0, -0.2));
        beacon.item(new ItemStack(Material.BEACON));
        beacon.display().setBillboard(Display.Billboard.FIXED);
        beacon.scale(0.6f);
        beacon.display().setTeleportDuration(2);
        animationStep(token, rank, title, beacon, 0, 0);
    }

    private void animationStep(int token, int rank, FakeEntity title, FakeEntity beacon, int t, double yaw) {
        if (anim != token) return;
        if (skipped || t >= ANIMATION_TICKS) {
            burst(beacon, rank);
            Runnable after = () -> {
                if (anim != token) return;
                scene.remove(beacon);
                reveal(token, rank, title, 1);
            };
            if (skipped) after.run();
            else later(5, after);
            return;
        }
        double progress = (double) t / ANIMATION_TICKS;
        // rises and spins faster and faster
        double turned = yaw + 8 + 40 * progress;
        Location at = front(0, -0.2 + 0.6 * progress);
        at.setYaw((float) turned);
        beacon.moveTo(at);

        // the ring closes in. the first half is white, then it shows the color of the best book
        Color color = progress < 0.5 ? Color.fromRGB(235, 235, 235) : rankColor(rank, t);
        double radius = 0.2 + 1.3 * (1 - progress);
        Location middle = at.clone().add(0, 0.15, 0);
        for (int k = 0; k <= 9; k++) {
            double angle = Math.toRadians(k * 36 + t * 9);
            Location point = middle.clone()
                    .add(right.clone().multiply(radius * Math.cos(angle)))
                    .add(forward.clone().multiply(radius * Math.sin(angle)));
            dust(point, color, 1, 1, 0);
        }
        particles(Particle.END_ROD, middle, 1, 0, 0);

        if (t % 4 == 0) sound("minecraft:block.amethyst_block.chime", 0.8f, (float) (0.5 + 1.4 * progress));
        if (t == 22 && rank >= 1) sound("minecraft:block.beacon.power_select", 0.8f, 0.8f + 0.2f * rank);
        later(2, () -> animationStep(token, rank, title, beacon, t + 2, turned));
    }

    private void burst(FakeEntity beacon, int rank) {
        beacon.scale(0);
        beacon.glide(4);
        Location at = beacon.location().add(0, 0.15, 0);
        dust(at, rankColor(rank, 0), 1.4f, 40, 0.5);
        particles(Particle.END_ROD, at, 20, 0.5, 0);
        if (rank >= 5) {
            sound("minecraft:entity.wither.spawn", 0.5f, 1.4f);
            sound("minecraft:block.end_portal.spawn", 0.6f, 1);
            particles(Particle.TOTEM_OF_UNDYING, at, 60, 0.5, 0);
        } else if (rank >= 4) {
            sound("minecraft:entity.ender_dragon.death", 0.4f, 1.2f);
            sound("minecraft:ui.toast.challenge_complete", 0.8f, 1);
        } else if (rank == 3) {
            sound("minecraft:ui.toast.challenge_complete", 0.8f, 1.1f);
            sound("minecraft:entity.ender_dragon.growl", 0.3f, 1.4f);
        } else if (rank == 2) {
            sound("minecraft:ui.toast.challenge_complete", 0.6f, 1.4f);
        } else if (rank == 1) {
            sound("minecraft:entity.player.levelup", 0.8f, 1.2f);
        } else {
            sound("minecraft:entity.player.levelup", 0.6f, 1.6f);
        }
        sound("minecraft:entity.firework_rocket.blast", 0.8f, 1);
    }

    /** the books fly out of the middle one at a time. each is handed out as it shows up */
    private void reveal(int token, int rank, FakeEntity title, int i) {
        if (anim != token) return;
        if (i > count) {
            finish(token, rank, title);
            return;
        }
        BeaconRolls.Book book = pending.get(i - 1);
        if (book == null) {
            reveal(token, rank, title, i + 1);
            return;
        }
        // items are drawn around their middle, names grow up from their position: each name sits
        // under its item with room for 2 lines
        double x, y, labelY;
        float scale, labelScale;
        if (count == 1) {
            x = 0;
            y = 0.5;
            scale = 0.7f;
            labelY = -0.25;
            labelScale = 0.45f;
        } else {
            // 5 a row, a shorter last row centered
            int row = (i - 1) / 5;
            int inRow = Math.min(5, count - row * 5);
            x = -(inRow - 1) * 0.45 + ((i - 1) % 5) * 0.9;
            // blocks draw bigger than flat items: the top row stays under the title's divider (1.19)
            y = 0.72 - ((i - 1) / 5) * 1.0;
            scale = 0.38f;
            labelY = y - 0.5;
            labelScale = 0.28f;
        }
        if (skipped) {
            // skipped: straight into place
            item(x, y, book.item(), scale);
            shown(token, rank, title, i, book, x, y, labelY, labelScale);
        } else {
            // out of the middle: tiny there, then glides and grows into place
            FakeEntity entity = item(0, 0.3, book.item(), 0.05f);
            entity.display().setTeleportDuration(6);
            later(1, () -> {
                if (anim != token) return;
                entity.moveTo(front(x, y));
                entity.scale(scale);
                entity.glide(6);
                shown(token, rank, title, i, book, x, y, labelY, labelScale);
            });
        }
    }

    private void shown(int token, int rank, FakeEntity title, int i, BeaconRolls.Book book, double x, double y, double labelY, float labelScale) {
        String name = book.label();
        got.add(name);
        FakeEntity label = text(x, labelY, name, labelScale, CLEAR);
        label.lineWidth(150);
        int bookRank = book.rank();
        if (!skipped) sound("minecraft:block.note_block.pling", 0.8f, 0.8f + 0.1f * i);
        if (bookRank >= 1) {
            dust(pos(x, y), rankColor(bookRank, i), 1.2f, 15, 0.25);
            if (bookRank >= 3) sound("minecraft:block.beacon.power_select", 0.7f, 1.6f);
        }
        give(i - 1);
        if (count > 1 && !skipped) later(4, () -> reveal(token, rank, title, i + 1));
        else reveal(token, rank, title, i + 1);
    }

    /** hands out pending book {@code index} (once: closing early can't give it twice) */
    private void give(int index) {
        BeaconRolls.Book book = pending.get(index);
        if (book == null) return;
        pending.set(index, null);
        // the scripts are gone while the server stops: straight into their inventory then
        if (SkriptBridge.has("giveORvaultORdrop")) BeaconHandout.give(player, book);
        else giveDirectly(book.item());
    }

    private void finish(int token, int rank, FakeEntity title) {
        soundsFor("beacon sounds", -1);
        String header;
        if (rank >= 5) header = "<gradient:#ff3b3b:#ffd54f:#ff3b3b><bold>✦ ULTIMATE ✦";
        else if (rank >= 4) header = "<color:#B66BFF>✧</color> <gradient:#FF7AD9:#E07BFF:#B66BFF:#8F5CFF:#B66BFF:#E07BFF:#FF7AD9><bold>ASCENDED</bold></gradient><color:#FF7AD9><bold>!</bold></color>";
        else if (rank == 3) header = "<gold><bold>LEGENDARY!";
        else if (rank == 2) header = "&b&lINSANELY LUCKY!";
        else if (rank == 1) header = "&b&lLUCKY!";
        else header = "&f&lSUMMONED";
        title.text(header);

        // skipped without "until out": back to the menu, with what they got in chat
        if (skipped && !skippedByToggle && !auto(player)) {
            if (!got.isEmpty()) message(header + " &8» &f" + String.join("&8, &f", got));
            menu();
            return;
        }
        state = State.RESULTS;
        // nothing left to skip
        if (skipHint != null) {
            scene.remove(skipHint);
            skipHint = null;
        }
        summonButtons(count == 1 ? -0.6 : -1.1, true, 0);
        autoNext(token);
    }

    /**
     * "summon until out": after a moment the next summon starts by itself, the same size again or
     * as many as are left. Back, turning it off or closing stops it
     */
    private void autoNext(int token) {
        if (!auto(player)) return;
        // a skipped summon only shows its books for a moment
        later(skipped ? 12 : 30, () -> {
            if (anim != token || state != State.RESULTS || !auto(player)) return;
            double hand = SkriptBridge.callNumber("bsumHand", 0, player);
            int amount = (int) Math.min(count, hand);
            if (hand < 1) {
                Menus.setBeaconAuto(player, false);
                renderAuto();
                actionBar("&7You're out of beacons.");
                sound("minecraft:block.note_block.bass", 0.8f, 0.6f);
            } else {
                summon(amount);
            }
        });
    }

    /** a summon now, with "summon until out" on or off (commands, load tests) */
    void startSummon(int amount, boolean untilOut) {
        Menus.setBeaconAuto(player, untilOut);
        renderAuto();
        summon(amount);
    }

    String state() {
        return state.name().toLowerCase();
    }

    // ---------- the menu ----------

    @Override
    void tick() {
        if (shouldClose()) {
            Menus.closeBeacon(player, false);
            return;
        }
        updateHover();
    }

    private boolean shouldClose() {
        if (player.isDead()) return true;
        if (!player.getWorld().equals(openedAt.getWorld())) return true;
        return player.getLocation().distanceSquared(openedAt) > LEAVE * LEAVE;
    }

    @Override
    void sneak() {
        if (state == State.SUMMON) {
            if (!skipped) {
                skipped = true;
                sound("minecraft:block.note_block.hat", 0.8f, 1.6f);
            }
        } else {
            Menus.closeBeacon(player, false);
            sound("minecraft:block.beacon.deactivate", 0.6f, 1.4f);
        }
    }

    /** gives anything not handed out yet, then takes it all down */
    @Override
    void close(boolean leaving) {
        anim++;
        cancelTasks();
        for (int i = 0; i < pending.size(); i++) give(i);
        scene.close(!leaving);
    }
}
