package me.mrscopes.beans.hud;

import me.mrscopes.beans.bars.Effects;
import me.mrscopes.beans.display.PrivateEntities;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The enchant hud: a text display riding each player that only they see, placed with /settings hud.
 * <p>
 * The scripts (enchantments/hud.sk) decide its lines: {@code enchantHudLines(player)} gives them with live parts
 * left open, and {@code {-enchant hud style::*}} is how those look. Lines are asked for again when the held item
 * changes, on {@link #refresh} and every few seconds. The live parts are filled in here every tick, and
 * something is only sent when the text really changed:
 * <ul>
 * <li>{@code <<passive:<enchantment>:<true if it has a cooldown>>>}: sealed, time left or ready</li>
 * <li>{@code <<ability:<ability>>>}: the same for an ability</li>
 * <li>{@code <<combo:<enchantment>:<level>:<needed>>>}</li>
 * <li>{@code <<stolen:<type>:<enchantment>>>}: how long a borrowed enchantment stays</li>
 * <li>{@code <<status:<enchantment>:<level>>>}: what its getStatus function says right now</li>
 * <li>{@code <<text:<function>>>}: what that script function(player) says right now</li>
 * <li>{@code <<note:<enchantment or ability>>>}: while it has a {@link #note}, that's shown from here on instead of
 * the rest of the line. A note without a line gets its own on top (so the others stay where they are)</li>
 * </ul>
 * Main thread only.
 */
public final class EnchantHud implements Listener {
    /** refresh() covers nearly everything, this is for what it misses. up to half again longer, so not everyone asks at once */
    private static final int LINES_RATE = 40;
    /** combos, statuses and texts are asked from script functions */
    private static final int COMBO_RATE = 4;
    /** blocks in front of the eyes. further = less drift when looking up/down */
    private static final double DISTANCE = 3;
    /** line width in pixels. anything longer wraps, so it has room to spare. the top line is this many pixels of spaces (4 each), so the left edge never moves */
    private static final int WIDTH = 400;
    /** riders sit on top of the head (1.8), the eyes are at 1.62 */
    private static final double SEAT = 0.18;
    /** the screen shape the x/y settings assume */
    private static final double ASPECT = 16.0 / 9;
    private static final Component SPACER = Component.text(" ".repeat(WIDTH / 4));
    private static final Pattern LIVE = Pattern.compile("<<([^<>]*)>>");
    private static final Pattern NOTE = Pattern.compile("<<note:([^<>]*)>>");

    private static final Map<UUID, Hud> HUDS = new HashMap<>();
    private static Plugin plugin;
    private static BukkitTask ticker;

    private record Place(double fov, double x, double y, double size) {}

    private record Note(String text, long until) {}

    private static final class Hud {
        TextDisplay display;
        Place place;
        /** from the scripts, live parts still open */
        List<String> lines = List.of();
        int linesIn;
        final Map<String, Long> combos = new HashMap<>();
        /** the status and text parts, by what's between the << >> */
        final Map<String, String> texts = new HashMap<>();
        /** by enchantment or ability, oldest first */
        final Map<String, Note> notes = new LinkedHashMap<>();
        int combosIn;
        int slot = -1;
        Material held, helmet;
        /** what's on screen, and each of its lines parsed: only the ones that changed are parsed again */
        List<String> shown = List.of();
        List<Component> parsed = List.of();
    }

    private EnchantHud() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new EnchantHud(), owner);
        ticker = Bukkit.getScheduler().runTaskTimer(owner, EnchantHud::tick, 1, 1);
    }

    public static void disable() {
        if (ticker != null) ticker.cancel();
        reset();
    }

    /** its lines changed: asked for again next tick */
    public static void refresh(Player player) {
        Hud hud = HUDS.get(player.getUniqueId());
        if (hud != null) hud.linesIn = 0;
    }

    /** something just happened with an enchantment (or ability): shown on its line for a bit. nothing with the hud off or in spawn */
    public static void note(Player player, String id, String text, long millis) {
        Hud hud = HUDS.get(player.getUniqueId());
        if (hud == null || Boolean.TRUE.equals(SkriptBridge.callValue("barInSpawn", player))) return;
        // back to last, in case it was there
        hud.notes.remove(id);
        hud.notes.put(id, new Note(text, System.currentTimeMillis() + millis));
    }

    /** the scripts were (re)loaded */
    public static void reset() {
        HUDS.values().forEach(EnchantHud::hide);
        HUDS.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Hud hud = HUDS.remove(event.getPlayer().getUniqueId());
        if (hud != null) hide(hud);
    }

    private static void tick() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!"enabled".equals(setting(player, "enchant hud")) || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
                Hud hud = HUDS.remove(player.getUniqueId());
                if (hud != null) hide(hud);
                continue;
            }
            update(player, HUDS.computeIfAbsent(player.getUniqueId(), uuid -> new Hud()));
        }
    }

    private static void update(Player player, Hud hud) {
        int slot = player.getInventory().getHeldItemSlot();
        Material held = player.getInventory().getItemInMainHand().getType();
        Material helmet = player.getInventory().getHelmet() == null ? Material.AIR : player.getInventory().getHelmet().getType();
        boolean switched = slot != hud.slot || held != hud.held || helmet != hud.helmet;
        // while the scripts reload it keeps the lines it had
        if ((switched || --hud.linesIn <= 0) && SkriptBridge.has("enchantHudLines")) {
            hud.slot = slot;
            hud.held = held;
            hud.helmet = helmet;
            hud.linesIn = LINES_RATE + ThreadLocalRandom.current().nextInt(LINES_RATE / 2);
            List<String> lines = new ArrayList<>();
            for (Object line : SkriptBridge.callValues("enchantHudLines", player)) {
                if (line instanceof String text) lines.add(text);
            }
            hud.lines = lines;
        }
        if (!hud.notes.isEmpty()) {
            long now = System.currentTimeMillis();
            hud.notes.values().removeIf(note -> note.until() <= now);
        }
        // nothing enchanted in hand or on the head
        if (hud.lines.isEmpty() && hud.notes.isEmpty()) {
            hide(hud);
            return;
        }

        boolean fresh = hud.display == null || !hud.display.isValid() || !hud.display.getWorld().equals(player.getWorld());
        if (fresh) {
            hide(hud);
            hud.display = spawn(player);
        }
        // teleports and deaths knock riders off
        if (!player.equals(hud.display.getVehicle())) {
            if (!fresh) hud.display.teleport(spot(player));
            player.addPassenger(hud.display);
        }
        place(player, hud);
        write(player, hud);
        // only shown once it's mounted, placed and has its text, so it doesn't pop in at the feet and jump up
        if (fresh) PrivateEntities.showOnlyTo(new Entity[]{hud.display}, player);
    }

    private static void write(Player player, Hud hud) {
        if (--hud.combosIn <= 0) {
            hud.combosIn = COMBO_RATE;
            hud.combos.clear();
            hud.texts.clear();
        }
        List<String> now = new ArrayList<>(hud.lines.size());
        Set<String> placed = new HashSet<>();
        for (String line : hud.lines) now.add(fill(player, hud, noted(hud, line, placed)));
        int top = 0;
        for (Map.Entry<String, Note> note : hud.notes.entrySet()) {
            if (!placed.contains(note.getKey())) now.add(top++, display(note.getKey()) + "&r " + styled(note.getValue()));
        }
        if (now.equals(hud.shown)) return;
        List<Component> parsed = new ArrayList<>(now.size());
        TextComponent.Builder text = Component.text().append(SPACER);
        for (int i = 0; i < now.size(); i++) {
            Component line = i < hud.shown.size() && hud.shown.get(i).equals(now.get(i)) ? hud.parsed.get(i) : Texts.parse(now.get(i));
            parsed.add(line);
            text.append(Component.newline()).append(line);
        }
        hud.shown = now;
        hud.parsed = parsed;
        hud.display.text(text.build());
    }

    // ---------- the display ----------

    private static Location spot(Player player) {
        return player.getLocation().add(0, player.getHeight(), 0);
    }

    private static TextDisplay spawn(Player player) {
        return player.getWorld().spawn(spot(player), TextDisplay.class, display -> {
            display.setPersistent(false);
            display.setVisibleByDefault(false);
            display.setBillboard(Display.Billboard.CENTER);
            display.setAlignment(TextDisplay.TextAlignment.LEFT);
            display.setLineWidth(WIDTH);
            display.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            display.setShadowed(true);
            display.setSeeThrough(true);
            display.setBrightness(new Display.Brightness(15, 15));
            display.setTeleportDuration(0);
            display.setInterpolationDuration(0);
        });
    }

    private static void hide(Hud hud) {
        if (hud.display != null) hud.display.remove();
        hud.display = null;
        hud.place = null;
        hud.shown = List.of();
        hud.parsed = List.of();
    }

    /**
     * Where on screen it goes. Text displays grow up from their pivot and are centered on it, so the pivot sits
     * half the panel's width right of the left edge.
     */
    private static void place(Player player, Hud hud) {
        Place place = new Place(number(player, "hud fov", 70), number(player, "hud x", 1),
                number(player, "hud y", 8), number(player, "hud size", 100));
        if (place.equals(hud.place)) return;
        hud.place = place;

        // half the screen's height and width, in blocks, DISTANCE blocks out
        double halfHeight = DISTANCE * Math.tan(Math.toRadians(place.fov() / 2));
        double halfWidth = halfHeight * ASPECT;
        // scaled with the screen so it looks the same size at any fov
        double scale = 0.16 * halfHeight * place.size() / 100;
        double halfPanel = WIDTH * 0.025 * scale / 2;
        double left = -halfWidth + 2 * halfWidth * place.x() / 100;
        double bottom = -halfHeight + 2 * halfHeight * place.y() / 100;
        hud.display.setTransformation(new Transformation(
                new Vector3f((float) (left + halfPanel), (float) (bottom - SEAT), (float) -DISTANCE),
                new Quaternionf(), new Vector3f((float) scale), new Quaternionf()));
    }

    // ---------- the live parts ----------

    /** cut off at its note, if it has one right now */
    private static String noted(Hud hud, String line, Set<String> placed) {
        if (hud.notes.isEmpty() || !line.contains("<<note:")) return line;
        Matcher matcher = NOTE.matcher(line);
        while (matcher.find()) {
            Note note = hud.notes.get(matcher.group(1));
            if (note == null) continue;
            placed.add(matcher.group(1));
            return line.substring(0, matcher.start()) + "&r " + styled(note);
        }
        return line;
    }

    private static String styled(Note note) {
        String style = style("note");
        return style.isEmpty() ? note.text() : style.replace("<note>", note.text());
    }

    /** an enchantment's name, for one that isn't in the lines */
    private static String display(String id) {
        if (SkriptBridge.get("-ce::" + id + "::display") instanceof String name) return name;
        Object of = SkriptBridge.get("-ce ability::" + id + "::enchantment");
        return of != null && SkriptBridge.get("-ce::" + of + "::display") instanceof String name ? name : id;
    }

    private static String fill(Player player, Hud hud, String line) {
        if (!line.contains("<<")) return line;
        Matcher matcher = LIVE.matcher(line);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, Matcher.quoteReplacement(live(player, hud, matcher.group(1).split(":"))));
        return matcher.appendTail(out).toString();
    }

    private static String live(Player player, Hud hud, String[] part) {
        return switch (part[0]) {
            case "passive" -> part.length < 3 ? "" : status(player, "passive disable", part[1], part[2].equals("true"));
            case "ability" -> part.length < 2 ? "" : status(player, "ability disable", part[1], true);
            case "combo" -> part.length < 4 ? "" : combo(hud.combos.computeIfAbsent(part[1], enchantment -> count(player, enchantment, part[2])), part[3]);
            case "stolen" -> {
                long left = part.length < 3 ? 0 : left("-stolen until::" + player.getUniqueId() + "::" + part[1] + "::" + part[2]);
                yield left > 0 ? time(left) : "";
            }
            case "status" -> part.length < 3 ? "" : hud.texts.computeIfAbsent("status:" + part[1], key -> said(player, part[1], part[2]));
            case "text" -> part.length < 2 ? "" : hud.texts.computeIfAbsent("text:" + part[1],
                    key -> SkriptBridge.callValue(part[1], player) instanceof String text ? text : "");
            default -> "";
        };
    }

    /** sealed (anti skill and the like) with how long until it's back, its own time left, or ready */
    private static String status(Player player, String seal, String cooldown, boolean tracked) {
        long sealed = Effects.left(player.getUniqueId(), seal);
        if (sealed > 0) return style("sealed").replace("<time>", time(sealed));
        long left = left("-enchant cooldown::" + player.getUniqueId() + "::" + cooldown);
        if (left > 0) return style("waiting").replace("<time>", time(left));
        return tracked ? style("ready") : "";
    }

    private static String combo(long combo, String needed) {
        return style(combo > 0 ? "combo" : "no combo").replace("<combo>", String.valueOf(combo)).replace("<needed>", needed);
    }

    private static long count(Player player, String enchantment, String level) {
        try {
            Object value = SkriptBridge.runValue(SkriptBridge.get("-ce::" + enchantment + "::getCombo"), player, Long.parseLong(level));
            return Math.round(SkriptBridge.number(value, 0));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String said(Player player, String enchantment, String level) {
        try {
            return SkriptBridge.runValue(SkriptBridge.get("-ce::" + enchantment + "::getStatus"), player, Long.parseLong(level)) instanceof String text
                    && !text.isEmpty() ? "&r " + text : "";
        } catch (NumberFormatException ignored) {
            return "";
        }
    }

    private static String style(String name) {
        return SkriptBridge.get("-enchant hud style::" + name) instanceof String text ? text : "";
    }

    private static long left(String variable) {
        return SkriptBridge.get(variable) instanceof Date until ? until.getTime() - System.currentTimeMillis() : 0;
    }

    /** 4.3s under 10 seconds, 27s under a minute, then 1m 5s */
    static String time(long millis) {
        if (millis == Long.MAX_VALUE) return "∞";
        long tenths = (millis + 99) / 100;
        if (tenths < 100) return String.format(Locale.ROOT, "%d.%ds", tenths / 10, tenths % 10);
        long seconds = (millis + 999) / 1000;
        return seconds < 60 ? seconds + "s" : seconds / 60 + "m " + seconds % 60 + "s";
    }

    // ---------- settings ----------

    private static Object setting(Player player, String setting) {
        Object value = SkriptBridge.get("setting::" + player.getUniqueId() + "::" + setting);
        return value != null ? value : SkriptBridge.get("-setting::" + setting + "::default");
    }

    private static double number(Player player, String setting, double fallback) {
        return SkriptBridge.number(setting(player, setting), fallback);
    }
}
