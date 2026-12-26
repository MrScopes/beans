package me.mrscopes.beans.sidebar;

import ch.njol.skript.SkriptConfig;
import ch.njol.util.StringUtils;
import fr.mrmicky.fastboard.adventure.FastBoard;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.FastVariables;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The sidebar and the text above and below the player list. What they say is the script's (core/scoreboard.sk): its
 * lines have live parts like {@code <<money>>}, filled in here off the main thread. A line with a live part that's
 * empty right now is left out. Only lines that changed are read as text again and sent.
 */
public final class Sidebar implements Listener {
    /** how often the sidebar and the player list are looked at (ticks) */
    private static final int RATE = 3, LIST_RATE = 18;
    /** seconds the tps is averaged over */
    private static final int TPS_SECONDS = 10;
    private static final Pattern LIVE = Pattern.compile("<<([^<>]*)>>");
    private static final String[] SIZES = {"QT", "Q", "T", "B", "M", "k"};
    private static final double[] POWERS = {1e18, 1e15, 1e12, 1e9, 1e6, 1e3};
    private static final ThreadLocal<DecimalFormat> WHOLE = ThreadLocal.withInitial(() -> new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)));

    private static final Map<UUID, View> VIEWS = new ConcurrentHashMap<>();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static BukkitTask task;
    private static int runs;

    /** when each server tick count was seen, for the tps */
    private static final ArrayDeque<long[]> TICKS = new ArrayDeque<>();

    private static final class View {
        final FastBoard board;
        String title = "";
        List<String> shown = List.of();
        List<Component> parsed = List.of();
        String header, footer;

        View(Player player) {
            board = new FastBoard(player);
        }
    }

    private Sidebar() {}

    public static void enable(Plugin plugin) {
        Bukkit.getPluginManager().registerEvents(new Sidebar(), plugin);
        for (Player player : Bukkit.getOnlinePlayers()) open(player);
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, Sidebar::run, RATE, RATE);
    }

    public static void disable() {
        if (task != null) task.cancel();
        for (UUID each : List.copyOf(VIEWS.keySet())) close(each);
    }

    private static void open(Player player) {
        close(player.getUniqueId());
        try {
            VIEWS.put(player.getUniqueId(), new View(player));
        } catch (RuntimeException failed) {
            Bukkit.getLogger().log(Level.WARNING, "[beans] no sidebar for " + player.getName(), failed);
        }
    }

    private static void close(UUID player) {
        View view = VIEWS.remove(player);
        if (view != null && !view.board.isDeleted()) view.board.delete();
    }

    /** the board is made and removed here on the main thread only, so there's always exactly one */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        open(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        close(event.getPlayer().getUniqueId());
    }

    // ---------- updating ----------

    private static void run() {
        // the last one is still busy: this one is skipped
        if (!RUNNING.compareAndSet(false, true)) return;
        try {
            boolean list = runs++ % (LIST_RATE / RATE) == 0;
            Map<String, String> shared = list ? shared() : Map.of();
            String title = text("-sidebar title");
            List<String> lines = lines("-sidebar lines::*"), header = lines("-player list header::*"), footer = lines("-player list footer::*");
            for (View view : VIEWS.values()) {
                Player player = view.board.getPlayer();
                if (!player.isOnline()) continue;
                try {
                    sidebar(view, player, title, lines);
                    if (list) list(view, player, header, footer, shared);
                } catch (RuntimeException failed) {
                    if (player.isOnline() && !view.board.isDeleted()) Bukkit.getLogger().log(Level.WARNING, "[beans] " + player.getName() + "'s sidebar couldn't be updated", failed);
                }
            }
        } finally {
            RUNNING.set(false);
        }
    }

    private static String text(String variable) {
        return SkriptBridge.get(variable) instanceof String text ? text : "";
    }

    private static List<String> lines(String variable) {
        List<String> lines = new ArrayList<>();
        for (Object line : SkriptBridge.copy(variable).values()) if (line instanceof String text) lines.add(text);
        return lines;
    }

    private static void sidebar(View view, Player player, String title, List<String> lines) {
        // the script is reloading
        if (lines.isEmpty()) return;
        if (!title.equals(view.title)) {
            view.board.updateTitle(Texts.parse(title));
            view.title = title;
        }
        Map<String, String> live = live(player);
        List<String> now = new ArrayList<>(lines.size());
        for (String line : lines) {
            String filled = fill(line, live);
            if (filled != null) now.add(filled);
        }
        if (now.equals(view.shown)) return;
        List<Component> parsed = new ArrayList<>(now.size());
        for (int i = 0; i < now.size(); i++) parsed.add(i < view.shown.size() && view.shown.get(i).equals(now.get(i)) ? view.parsed.get(i) : Texts.parse(now.get(i)));
        // sends the lines that are different
        view.board.updateLines(parsed);
        view.shown = now;
        view.parsed = parsed;
    }

    private static void list(View view, Player player, List<String> header, List<String> footer, Map<String, String> shared) {
        if (header.isEmpty() && footer.isEmpty()) return;
        Map<String, String> live = new HashMap<>(shared);
        live.put("ping", String.valueOf(player.getPing()));
        String above = filled(header, live), below = filled(footer, live);
        if (above.equals(view.header) && below.equals(view.footer)) return;
        view.header = above;
        view.footer = below;
        player.sendPlayerListHeaderAndFooter(Texts.parse(above), Texts.parse(below));
    }

    private static String filled(List<String> lines, Map<String, String> live) {
        List<String> filled = new ArrayList<>(lines.size());
        for (String line : lines) {
            String now = fill(line, live);
            if (now != null) filled.add(now);
        }
        return String.join("\n", filled);
    }

    /** null if one of its live parts is empty */
    private static String fill(String line, Map<String, String> live) {
        if (!line.contains("<<")) return line;
        Matcher matcher = LIVE.matcher(line);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = live.getOrDefault(matcher.group(1), "?");
            if (value.isEmpty()) return null;
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(out).toString();
    }

    // ---------- live parts ----------

    private static Map<String, String> live(Player player) {
        String key = player.getUniqueId().toString();
        double blocks, money, dust, kills, deaths, level, progress, required;
        Object display, next;
        FastVariables.lock();
        try {
            blocks = number("blocks::" + key);
            money = number("money::" + key);
            dust = number("dust::" + key);
            kills = number("kills::" + key);
            deaths = number("deaths::" + key);
            level = Math.clamp(SkriptBridge.number(FastVariables.get("level::" + key), 1), 1, Levels.MAX);
            progress = number("level progress::" + key);
            required = number("-required xp::" + (long) (level + 1));
            display = FastVariables.get("-level display::" + (long) level);
            next = FastVariables.get("-level display::" + (long) (level + 1));
        } finally {
            FastVariables.unlock();
        }
        boolean max = level >= Levels.MAX;
        String shown = display == null ? String.valueOf((long) level) : display.toString();
        Map<String, String> live = new HashMap<>();
        live.put("blocks", shortened(blocks));
        live.put("money", shortened(money));
        live.put("dust", WHOLE.get().format(Math.floor(dust)));
        live.put("kills", shortened(kills));
        live.put("deaths", shortened(deaths));
        live.put("kdr", String.format(Locale.ROOT, "%.2f", kills / Math.max(1, deaths)));
        live.put("level", max ? "" : shown);
        live.put("next level", max || next == null ? "" : next.toString());
        live.put("max level", max ? shown : "");
        live.put("percent", max ? "" : plain(required <= 0 ? 0 : Math.clamp(progress / required, 0, 1) * 100));
        return live;
    }

    private static double number(String name) {
        return SkriptBridge.number(FastVariables.get(name), 0);
    }

    /** a number the way Skript writes it */
    private static String plain(double value) {
        return StringUtils.toString(value, SkriptConfig.numberAccuracy.value());
    }

    /** the scripts' kNumber: 12.5k, 3.21M */
    static String shortened(double value) {
        for (int i = 0; i < SIZES.length; i++) if (value >= POWERS[i]) return plain(value / POWERS[i]) + SIZES[i];
        return plain(value);
    }

    /** the parts of the player list that are the same for everyone */
    private static Map<String, String> shared() {
        Map<String, String> live = new HashMap<>();
        double tps = tps(), mspt = Bukkit.getAverageTickTime();
        live.put("online", String.valueOf(Bukkit.getOnlinePlayers().size()));
        live.put("tps", color(tps > 19.5 ? "good" : tps > 18 ? "okay" : "awful") + (tps > 19.9 ? "*20.0" : plain(tps)));
        live.put("mspt", color(mspt < 35 ? "good" : mspt < 45 ? "okay" : mspt < 50 ? "bad" : "awful") + plain(mspt));
        return live;
    }

    private static String color(String how) {
        return text("-player list color::" + how);
    }

    private static double tps() {
        long now = System.nanoTime(), tick = Bukkit.getCurrentTick();
        TICKS.addLast(new long[]{now, tick});
        while (TICKS.size() > 2 && now - TICKS.peekFirst()[0] > TPS_SECONDS * 1_000_000_000L) TICKS.removeFirst();
        long[] first = TICKS.peekFirst();
        return now == first[0] ? 20 : Math.min(20, (tick - first[1]) * 1e9 / (now - first[0]));
    }
}
