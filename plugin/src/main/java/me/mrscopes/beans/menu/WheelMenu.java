package me.mrscopes.beans.menu;

import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The spin wheel (/wheel): a ring of reward items in front of the player, with buttons in the
 * middle. It spins clockwise, slows down, and the item that stops under the pointer at the top is
 * the reward. Sneak to skip, or to close it. With "follow me" on (the default) it rides the player
 * (on their client) and turns left/right with them; off, it stays standing where it was put.
 * <p>
 * core/wheel.sk keeps everything that isn't drawing: the pools and odds, spending a spin and
 * rolling its reward (wheelJavaSpin), paying it (wheelJavaPay, finishWheelEarly) and the settings.
 */
final class WheelMenu extends Menu {
    static final int SLOTS = 16;
    static final double RADIUS = 1.05;
    static final double LIGHT_RADIUS = 1.45;
    static final int LIGHTS = 24;
    /** how long the spin lasts */
    static final int SPIN_TICKS = 140;
    /** before the spin starts moving */
    static final int SPIN_WAIT = 10;
    /** follow mode: how far in front of their eyes the middle is */
    static final double FOLLOW_DISTANCE = 2.5;
    /** follow mode: how far above eye level the middle is */
    static final double FOLLOW_LIFT = 0;
    /** things riding a player sit on top of their head (1.8), their eyes are at 1.62 */
    static final double FOLLOW_SEAT = -0.18;
    /** how close to the crosshair a button must be to be aimed at (1 = dead center) */
    static final double AIM = 0.988;
    static final float ITEM_SCALE = 0.45f;
    static final float BUTTON_SCALE = 0.35f;
    static final float BUTTON_HOVER_SCALE = 0.44f;

    private enum Phase { IDLE, SPIN, RESULT }

    private boolean follow;
    /** follow off: where it stands (facing the player), and its right */
    private Location origin;
    private Vector right;

    private final FakeEntity[] items = new FakeEntity[SLOTS];
    private final FakeEntity[] lights = new FakeEntity[LIGHTS];
    private FakeEntity pointer, hub, odds, hint;
    /** spin, super, auto, follow */
    private final Map<String, FakeEntity> buttons = new LinkedHashMap<>();

    private Phase phase = Phase.IDLE;
    /** ticks into the spin / the result */
    private int phaseTicks;
    private String lightColor = "&e●";
    private boolean auto;
    private String pool = "normal";
    private String hover = "none";
    private ItemStack reward;
    private int steps, winner, passed;

    private WheelMenu(Player player) {
        super(player);
    }

    /** null if there's no room for it (the chest menu is used then) */
    static WheelMenu open(Player player) {
        WheelMenu wheel = new WheelMenu(player);
        if (!wheel.build()) {
            wheel.scene.close(false);
            return null;
        }
        return wheel;
    }

    // ---------- layout ----------

    /** the player's "the wheel follows you" setting (on by default): {wheel follow off::%player%} */
    private boolean followsSetting() {
        return !Boolean.TRUE.equals(SkriptBridge.get("wheel follow off::" + SkriptBridge.key(player)));
    }

    /** where a point of the wheel is (x right, y up from the middle) */
    private Location worldPos(double x, double y) {
        if (follow) {
            Location eye = player.getEyeLocation();
            Vector forward = forward(eye.getYaw());
            Vector side = rightOf(forward);
            Location at = eye.add(forward.multiply(FOLLOW_DISTANCE)).add(side.multiply(x)).add(0, y + FOLLOW_LIFT, 0);
            // never the player's up/down look: a vertical billboard still uses the entity's own
            // pitch, which would tilt the whole wheel
            at.setPitch(0);
            return at;
        }
        return origin.clone().add(right.clone().multiply(x)).add(0, y, 0);
    }

    static double slotX(double slot, double radius, int count) {
        return radius * Math.cos(Math.toRadians(90 - slot * 360 / count));
    }

    static double slotY(double slot, double radius, int count) {
        return radius * Math.sin(Math.toRadians(90 - slot * 360 / count));
    }

    /** puts a standing wheel where it is now: in front of them, facing them */
    private void placeOrigin(Location at, Vector forward) {
        float yaw = player.getLocation().getYaw();
        origin = at;
        origin.setYaw(yaw + 180);
        origin.setPitch(0);
        right = rightOf(forward);
    }

    private boolean build() {
        follow = followsSetting();
        Location eye = player.getEyeLocation();
        Vector forward = forward(eye.getYaw());
        Vector side = rightOf(forward);
        Location spot = null;
        if (follow) {
            spot = eye.clone().add(forward.clone().multiply(FOLLOW_DISTANCE)).add(0, FOLLOW_LIFT, 0);
        } else {
            // a spot that doesn't clip into blocks: raise it, then bring it closer
            search:
            for (double distance : new double[]{3.5, 3, 2.5}) {
                for (double raise = 0; raise <= 1.2 + 1.0E-9; raise += 0.3) {
                    Location attempt = eye.clone().add(forward.clone().multiply(distance)).add(0, raise, 0);
                    if (Menus.areaClear(attempt, forward, side, -3.9, 1.9, -2.0, 2.1, 1 - distance, 0.3)) {
                        spot = attempt;
                        break search;
                    }
                }
            }
        }
        if (spot == null) return false;
        placeOrigin(spot, forward);

        for (int k = 0; k < SLOTS; k++) {
            FakeEntity item = part(scene.item(worldPos(0, 0)), slotX(k, RADIUS, SLOTS), slotY(k, RADIUS, SLOTS));
            item.item(rollItem("normal"));
            // vertical: items turn to face the player but never tilt
            item.display().setBillboard(Display.Billboard.VERTICAL);
            item.scale(ITEM_SCALE);
            items[k] = item;
        }
        // rim lights
        for (int l = 0; l < LIGHTS; l++) {
            lights[l] = text(slotX(l, LIGHT_RADIUS, LIGHTS), slotY(l, LIGHT_RADIUS, LIGHTS) - 0.1, "&e●", 0.6f, CLEAR);
        }
        // pointer above the top slot, hub (empty until it spins), odds and hint
        double top = LIGHT_RADIUS + 0.12;
        pointer = text(0, top, "&e&l▼", 1.4f, CLEAR);
        hub = text(0, -0.08, " ", 0.6f, CLEAR);
        odds = text(-2.9, -0.9, oddsText("normal"), 0.5f, argb(140, 0, 0, 0));
        odds.alignLeft();
        hint = text(0, top + 0.42, " &7Click a spin &8| &7Sneak to close ", 0.4f, argb(110, 0, 0, 0));

        // buttons inside the wheel: the spins on top, the toggles under them. close to the crosshair
        button("spin", 0.14);
        button("super", -0.1);
        button("auto", -0.36);
        button("follow", -0.56);
        for (String which : buttons.keySet()) renderButton(which);

        for (FakeEntity entity : scene.entities()) attach(entity);
        soundsFor("wheel sounds", -1);
        sound("minecraft:block.beacon.activate", 0.8f, 1.4f);
        return true;
    }

    private FakeEntity part(FakeEntity entity, double x, double y) {
        entity.x = x;
        entity.y = y;
        return entity;
    }

    private FakeEntity text(double x, double y, String text, float scale, Color background) {
        FakeEntity entity = part(scene.text(worldPos(x, y)), x, y);
        entity.display().setBillboard(Display.Billboard.FIXED);
        entity.text(text);
        entity.background(background);
        entity.scale(scale);
        entity.baseScale = scale;
        return entity;
    }

    private void button(String which, double y) {
        buttons.put(which, text(0, y, " ", BUTTON_SCALE, argb(110, 0, 0, 0)));
    }

    /** puts a part where it belongs in the current mode, snapping (no glide) */
    private void attach(FakeEntity entity) {
        Display display = entity.display();
        // a leftover glide (hover grow, spin) would make the translation slide while it jumps
        display.setInterpolationDuration(0);
        display.setTeleportDuration(0);
        if (follow) {
            // riding + vertical billboard: the whole wheel turns left/right with the player's
            // view but stays upright. no position glide while riding (they're moved every frame)
            display.setBillboard(Display.Billboard.VERTICAL);
            entity.moveTo(worldPos(entity.x, entity.y));
            scene.mount(entity, true);
            entity.translation((float) entity.x, (float) (entity.y + FOLLOW_LIFT + FOLLOW_SEAT), (float) -FOLLOW_DISTANCE);
        } else {
            scene.mount(entity, false);
            entity.translation(0, 0, 0);
            if (entity.bukkit instanceof org.bukkit.entity.TextDisplay) display.setBillboard(Display.Billboard.FIXED);
            entity.moveTo(worldPos(entity.x, entity.y));
        }
    }

    /** moves a part (the spinning items), gliding over 3 ticks */
    private void move(FakeEntity entity, double x, double y) {
        entity.x = x;
        entity.y = y;
        if (follow) {
            entity.translation((float) x, (float) (y + FOLLOW_LIFT + FOLLOW_SEAT), (float) -FOLLOW_DISTANCE);
            entity.glide(3);
        } else {
            entity.display().setTeleportDuration(3);
            entity.moveTo(worldPos(x, y));
        }
    }

    /** switches between following them and standing still: every part is sent again in the new mode */
    private void setMode() {
        follow = followsSetting();
        if (!follow) {
            // leave it standing where they're looking now
            Location eye = player.getEyeLocation();
            Vector forward = forward(eye.getYaw());
            placeOrigin(eye.add(forward.clone().multiply(FOLLOW_DISTANCE)).add(0, FOLLOW_LIFT, 0), forward);
        }
        for (FakeEntity entity : scene.entities()) {
            if (entity == catcher) continue;
            // the removal and the fresh one go out together: never a gap or two wheels
            scene.respawn(entity);
            attach(entity);
        }
    }

    // ---------- Skript ----------

    private ItemStack rollItem(String pool) {
        ItemStack item = SkriptBridge.callItem("wheelReward", pool);
        return item == null ? new ItemStack(org.bukkit.Material.BARRIER) : item;
    }

    /** the odds panel's text per pool, until the odds change (Menus.oddsChanged) */
    private static final java.util.Map<String, String> ODDS = new java.util.HashMap<>();

    static void forgetOdds() {
        ODDS.clear();
    }

    private String oddsText(String pool) {
        return ODDS.computeIfAbsent(pool, key -> SkriptBridge.callText("wheelOddsText", key));
    }

    private int spinsOf(String pool) {
        return (int) SkriptBridge.callNumber("wheelSpinsOf", 0, player, pool);
    }

    // ---------- buttons ----------

    private void renderButton(String which) {
        FakeEntity entity = buttons.get(which);
        if (entity == null) return;
        if (which.equals("spin") || which.equals("super")) {
            // hidden while it spins
            if (phase == Phase.SPIN) {
                entity.text("");
                entity.background(CLEAR);
                return;
            }
            boolean superSpin = which.equals("super");
            int count = spinsOf(superSpin ? "super" : "normal");
            if (count > 0) {
                entity.text(" " + (superSpin ? "&d&lSUPER SPIN" : "&e&lSPIN") + "  &8(&f" + count + "&8) ");
                entity.background(superSpin ? argb(190, 90, 25, 110) : argb(190, 110, 80, 10));
            } else {
                entity.text(" &7" + (superSpin ? "Super Spin" : "Spin") + "  &8(&70&8) ");
                entity.background(argb(110, 0, 0, 0));
            }
            return;
        }
        String label = which.equals("auto") ? "Spin until out" : "Follow me";
        boolean on = which.equals("auto") ? auto : follow;
        if (on) {
            entity.text(" &f" + label + "  &8[&a&lON&8] ");
            entity.background(argb(170, 20, 90, 40));
        } else {
            entity.text(" &7" + label + "  &8[&7OFF&8] ");
            entity.background(argb(110, 0, 0, 0));
        }
    }

    /** the button closest to their crosshair, if it's at least {@code minimum} close */
    private String aimed(double minimum) {
        double best = minimum;
        String found = null;
        for (Map.Entry<String, FakeEntity> entry : buttons.entrySet()) {
            String which = entry.getKey();
            // the spin buttons are hidden while it spins
            if (phase == Phase.SPIN && (which.equals("spin") || which.equals("super"))) continue;
            FakeEntity entity = entry.getValue();
            // the middle of the button (text grows up from its position)
            double score = aim(worldPos(entity.x, entity.y + 0.06));
            if (score > best) {
                best = score;
                found = which;
            }
        }
        return found;
    }

    /** the button they're aiming at grows a bit so they know what they'll click */
    private void updateHover() {
        String now = aimed(AIM);
        if (now == null) now = "none";
        if (now.equals(hover)) return;
        // only the one that lost it and the one that got it: restarting the glide on a button whose
        // size didn't change makes the client replay it from a stale size
        for (String which : new String[]{hover, now}) {
            FakeEntity entity = buttons.get(which);
            if (entity == null) continue;
            entity.scale(which.equals(now) ? BUTTON_HOVER_SCALE : BUTTON_SCALE);
            entity.glide(2);
        }
        hover = now;
        if (!now.equals("none")) sound("minecraft:ui.button.click", 0.15f, 2);
        // the click box only while a button is aimed at: otherwise their clicks go to the world as usual
        if (now.equals("none")) catcherOff();
        else catcherOn();
    }

    @Override
    void click() {
        if (!clickCounts(7)) return;
        String which = hover.equals("none") ? aimed(0.97) : hover;
        if (which == null) return;
        switch (which) {
            case "spin" -> spin("normal");
            case "super" -> spin("super");
            case "auto" -> {
                auto = !auto;
                toggled(auto, which);
            }
            case "follow" -> {
                boolean on = !follow;
                if (on) SkriptBridge.delete("wheel follow off::" + SkriptBridge.key(player));
                else SkriptBridge.set("wheel follow off::" + SkriptBridge.key(player), true);
                setMode();
                toggled(on, which);
            }
            default -> {}
        }
    }

    private void toggled(boolean on, String which) {
        if (on) sound("minecraft:block.stone_button.click_on", 0.8f, 1.3f);
        else sound("minecraft:block.stone_button.click_off", 0.8f, 1);
        renderButton(which);
    }

    // ---------- spinning ----------

    /** a spin button was clicked (or auto spin): uses a spin of that pool and spins */
    private void spin(String pool) {
        if (phase == Phase.SPIN) return;
        // wheel.sk spends it and rolls the reward. none: they have none (told why), or the instant
        // wheel setting paid it already
        boolean had = spinsOf(pool) > 0;
        ItemStack rolled = SkriptBridge.callItem("wheelJavaSpin", player, pool);
        this.pool = pool;
        // the instant wheel setting paid their last one: a moment to read it, then it closes
        if (rolled == null && had && outOfSpins()) {
            later(20, () -> {
                if (!scene.closed() && phase != Phase.SPIN && outOfSpins()) closeOutOfSpins();
            });
        }
        if (rolled == null) {
            renderButton("spin");
            renderButton("super");
            return;
        }
        reward = rolled;
        // wheel.sk keeps how rare it is, for the wheel sounds setting
        soundsFor("wheel sounds", (int) SkriptBridge.number(SkriptBridge.get("-wheel rank::" + SkriptBridge.key(player)), 0));
        phase = Phase.SPIN;
        phaseTicks = 0;
        passed = 0;
        boolean superSpin = pool.equals("super");
        String color = superSpin ? "&d" : "&e";
        lightColor = color + "●";

        // at least 3 full turns, then however far the reward needs to go
        steps = SLOTS * 3 + ThreadLocalRandom.current().nextInt(SLOTS);
        // item k sits at slot (k + step) % slots: this one ends up at the top
        winner = Math.floorMod(-steps, SLOTS);
        for (int k = 0; k < SLOTS; k++) {
            items[k].item(k == winner ? reward : rollItem(pool));
        }
        for (FakeEntity light : lights) light.text(lightColor);
        pointer.text(color + "&l▼");
        hub.text(superSpin ? " &d&lSUPER \n &fSPIN " : " &e&lSPIN \n &fTHE WHEEL ");
        hub.background(argb(140, 0, 0, 0));
        odds.text(oddsText(pool));
        hint.text(" &7" + spinsOf(pool) + " " + SkriptBridge.callText("wheelSpinsName", pool) + " left &8| &7Sneak to skip ");
        renderButton("spin");
        renderButton("super");
        sound("minecraft:block.beacon.activate", 0.8f, 1.4f);
    }

    private void spinTick() {
        phaseTicks++;
        int step = phaseTicks - SPIN_WAIT;
        if (step >= 1 && step <= SPIN_TICKS) {
            // one ease-out curve: fast at the start, gliding to a stop exactly {steps} slots later,
            // which puts the reward under the pointer. every item glides over 3 ticks but is moved
            // every tick, so the client is always mid-glide and the path follows the circle
            double progress = (double) step / SPIN_TICKS;
            double moved = steps * (1 - Math.pow(1 - progress, 3));
            for (int k = 0; k < SLOTS; k++) {
                move(items[k], slotX(k + moved, RADIUS, SLOTS), slotY(k + moved, RADIUS, SLOTS));
            }
            // tick + chasing lights every time an item passes the pointer
            if ((int) Math.floor(moved) > passed) {
                passed = (int) Math.floor(moved);
                sound("minecraft:block.note_block.pling", 0.8f, (float) (0.7 + (1.1 * passed) / steps));
                for (int l = 1; l <= LIGHTS; l++) {
                    lights[l - 1].text((l + passed) % 2 == 0 ? lightColor : "&f●");
                }
            }
        } else if (step == SPIN_TICKS + 3) {
            // the last glide has finished
            reveal();
        }
    }

    /** the winning item pops, everything else shrinks away, and it's paid */
    private void reveal() {
        for (int k = 0; k < SLOTS; k++) {
            items[k].scale(k == winner ? 1 : 0.2f);
            items[k].glide(10);
        }
        Component name = null;
        ItemMeta meta = reward.getItemMeta();
        if (meta != null && meta.hasDisplayName()) name = meta.displayName();
        if (name == null) name = Component.text("reward");
        hub.text(Component.empty()
                .append(Texts.parse(" &e&lYOU WON "))
                .appendNewline()
                .append(Texts.parse(" &f" + reward.getAmount() + "x ").append(name.colorIfAbsent(NamedTextColor.WHITE)))
                .append(Component.text(" ")));
        for (FakeEntity light : lights) light.text("&a●");

        FakeEntity won = items[winner];
        particles(Particle.TOTEM_OF_UNDYING, worldPos(won.x, won.y), 40, 0, 0.35);
        sound("minecraft:entity.player.levelup", 1, 1);
        sound("minecraft:entity.firework_rocket.twinkle", 1, 1);

        SkriptBridge.call("wheelJavaPay", player);
        phase = Phase.RESULT;
        phaseTicks = 0;
    }

    /** the result shows for a bit, then back to the choice (or the wheel closes: that was their
     *  last spin). with auto spin the next one starts sooner */
    private void resultTick() {
        phaseTicks++;
        if (phaseTicks >= 50 || (auto && phaseTicks >= 30)) {
            if (outOfSpins()) {
                closeOutOfSpins();
                return;
            }
            idle();
            autoNext();
        }
    }

    /** no spins left in either pool (a lucky spin can have just won a super spin, so it's asked after paying) */
    private boolean outOfSpins() {
        return spinsOf("normal") <= 0 && spinsOf("super") <= 0;
    }

    private void closeOutOfSpins() {
        Menus.closeWheel(player);
    }

    /** back to the choice: items back in their places, hub empty, buttons up */
    private void idle() {
        phase = Phase.IDLE;
        soundsFor("wheel sounds", -1);
        for (int k = 0; k < SLOTS; k++) {
            move(items[k], slotX(k, RADIUS, SLOTS), slotY(k, RADIUS, SLOTS));
            items[k].scale(ITEM_SCALE);
            items[k].glide(4);
        }
        lightColor = "&e●";
        for (FakeEntity light : lights) light.text(lightColor);
        pointer.text("&e&l▼");
        hub.text(" ");
        hub.background(CLEAR);
        odds.text(oddsText("normal"));
        hint.text(" &7Click a spin &8| &7Sneak to close ");
        renderButton("spin");
        renderButton("super");
    }

    /** spin until out: the same pool again, until they have none */
    private void autoNext() {
        if (!auto || phase == Phase.SPIN || scene.closed()) return;
        if (spinsOf(pool) > 0) {
            spin(pool);
        } else {
            auto = false;
            renderButton("auto");
            message("&7You're out of " + SkriptBridge.callText("wheelSpinsName", pool) + ".");
        }
    }

    /** a spin of that pool now, with "spin until out" on or off (commands, load tests) */
    void startSpin(String pool, boolean untilOut) {
        auto = untilOut;
        renderButton("auto");
        spin(pool);
    }

    String state() {
        return phase.name().toLowerCase();
    }

    // ---------- the menu ----------

    @Override
    void tick() {
        switch (phase) {
            case SPIN -> spinTick();
            case RESULT -> resultTick();
            default -> {}
        }
        if (scene.closed()) return;
        updateHover();
        // a standing wheel closes when they walk away from it, unless it's spinning
        if (!follow && phase != Phase.SPIN) {
            if (!player.getWorld().equals(origin.getWorld()) || player.getLocation().distanceSquared(origin) > 100) {
                Menus.closeWheel(player);
            }
        }
    }

    /** skips the spin (paid now, straight to the next with auto spin), or closes the wheel */
    @Override
    void sneak() {
        if (phase == Phase.SPIN) {
            SkriptBridge.call("finishWheelEarly", player);
            if (outOfSpins()) {
                closeOutOfSpins();
                return;
            }
            idle();
            if (auto) later(5, this::autoNext);
        } else {
            Menus.closeWheel(player);
        }
    }

    @Override
    void close(boolean leaving) {
        cancelTasks();
        // wheel.sk pays a spin that's still going (it does this itself when they quit)
        if (phase == Phase.SPIN && !leaving) {
            if (SkriptBridge.has("finishWheelEarly")) SkriptBridge.call("finishWheelEarly", player);
            else if (reward != null) giveDirectly(reward);
        }
        phase = Phase.IDLE;
        scene.close(!leaving);
    }
}
