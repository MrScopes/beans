package me.mrscopes.beans.leaderboard;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.lang.function.DynamicFunctionReference;
import ch.njol.skript.registrations.Classes;
import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.display.PlayerDisplays;
import me.mrscopes.beans.skript.FastVariables;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import io.papermc.paper.adventure.PaperAdventure;
import org.bukkit.craftbukkit.entity.CraftTextDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.joml.Vector3f;
import org.skriptlang.skript.bukkit.text.TextComponentParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;

/**
 * The leaderboards: rankings, the holograms at spawn, everyone's own strip under them, and /top.
 * The boards are defined in leaderboard/leaderboards.sk and rank Skript variables ({money::<uuid>}
 * and so on), which stay the only copy of the data. Nothing here writes them.
 * <ul>
 *   <li>every {@value #POLL_TICKS} ticks the values of everyone online are read, a part of them each
 *       tick (main thread: Skript's variables aren't safe to read off it), and changed ones are noted</li>
 *   <li>every {@value #RESCAN_TICKS} ticks each board's whole list is read again (one board a tick):
 *       values that changed while their owner was offline, and deleted ones</li>
 *   <li>a board that changed is sorted again on another thread, at most every {@value #BUILD_TICKS}
 *       ticks, and the ranking is swapped in whole</li>
 *   <li>a new ranking redraws the card and the strips, but only text that changed is sent</li>
 * </ul>
 * Rows are cached: a player's name (playerDisplay, the slow part) for {@value #NAME_TTL} ticks or
 * until their level changes, a value's text until it changes.
 */
public final class Leaderboards implements Listener {
    static final int POLL_TICKS = 4;
    static final int BUILD_TICKS = 4;
    static final int RESCAN_TICKS = 200;
    /** How many entries of a list a rescan copies a tick, and how many keys it found different are read again. */
    static final int RESCAN_PER_TICK = 2000;
    static final int ANIMATE_TICKS = 10;
    static final long NAME_TTL = 20 * 120;
    /** Rows drawn by a script (clans: their name and members aren't watched) are drawn again this often. */
    static final long ROW_TTL = 20 * 60;
    /** A name changes with the level: when this board's values change, that player's name is fetched again. */
    static final String LEVEL_VARIABLE = "level";
    static final String STRIP_KEY = "leaderboard ";
    /** A viewer's strips are brought up to date at most this often. */
    static final int STRIP_TICKS = 10;
    /** How long strips may take a tick; the rest wait for the next. */
    static final long STRIP_BUDGET_NANOS = 1_000_000;

    private record Row(int rank, Object raw, long names, String text, long made) {}

    private record Name(String text, long fetched) {}

    private static Plugin plugin;
    private static BukkitTask task;
    private static ExecutorService sorter;
    private static long tick;

    // what it costs, for leaderboardStats(): main thread per tick, and sorting
    private static long statTicks, statTickNanos, statMaxTickNanos, statSorts, statSortNanos, statMaxSortNanos, statEntries;
    private static final String[] PHASES = {"poll", "rescan", "render", "animate"};
    private static final long[] statPhaseNanos = new long[PHASES.length];

    /** Replaced whole on load, so it can be read from any thread. */
    private static volatile Map<String, Board> boards = Map.of();
    /** The boards before an unload, so a reload starts from what they knew instead of empty. */
    private static Map<String, Board> retired = Map.of();

    // the rest is main thread only
    private static final Map<String, Map<String, Row>> ROWS = new HashMap<>();
    private static final Map<String, Name> NAMES = new HashMap<>();
    private static final Set<String> STALE_NAMES = new LinkedHashSet<>();
    private static long nameVersion;
    /** uuid → their name here, or null when they never played here. */
    private static final Map<String, String> PLAYED = new HashMap<>();
    /** A player in spawn, who gets a strip under each card: what each says, and which drawing of the card it's from. */
    private static final class Viewer {
        final Map<String, String> texts = new HashMap<>();
        final Map<String, Long> stamps = new HashMap<>();
        long updatedAt = Long.MIN_VALUE / 2;
    }

    private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
    /** The viewers in the order their strips are brought up to date. */
    private static final List<UUID> VIEWER_ORDER = new ArrayList<>();
    private static int stripCursor;
    private static final Map<Object, String> KEY_TEXTS = new HashMap<>();
    /** A player's key in a variable name ("%player%"): their uuid. */
    private static final Map<UUID, String> KEYS = new HashMap<>();

    private Leaderboards() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Leaderboards(), owner);
        sorter = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "beans-leaderboards");
            thread.setDaemon(true);
            return thread;
        });
    }

    public static void disable() {
        unload();
        if (sorter != null) sorter.shutdownNow();
    }

    // ---------- definitions ----------

    /** Reads the boards leaderboards.sk defined ({-leaderboard::<id>::*}) and starts showing them. */
    public static void load() {
        removeShown();
        Map<String, Board> next = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : SkriptBridge.list("-leaderboard::*").entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?> properties)) continue;
            Board board = define(entry.getKey(), properties);
            if (board == null) continue;
            Board old = boards.containsKey(board.id) ? boards.get(board.id) : retired.get(board.id);
            // same data: keep what's known, so it doesn't start empty
            if (old != null && old.variable.equals(board.variable)) {
                board.values.putAll(old.values);
                board.snapshot = old.snapshot;
                board.versions.set(old.versions.get());
            }
            next.put(board.id, board);
        }
        boards = Collections.unmodifiableMap(next);
        retired = Map.of();
        ROWS.clear();
        int index = 0;
        for (Board board : next.values()) {
            rescan(board);
            board.renderedAt = tick + index++;
            // up right away (with what's known from before a reload), not at the next animation step
            ensureCard(board);
        }
        if (task == null) {
            task = Bukkit.getScheduler().runTaskTimer(plugin, Leaderboards::tick, 1L, 1L);
        }
    }

    /** Takes the holograms and strips down (the script is reloading or gone). Players in spawn stay known. */
    public static void unload() {
        removeShown();
        if (!boards.isEmpty()) retired = boards;
        boards = Map.of();
        ROWS.clear();
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private static void removeShown() {
        for (Board board : boards.values()) {
            if (board.card != null) board.card.remove();
            board.card = null;
        }
        for (Map.Entry<UUID, Viewer> viewer : VIEWERS.entrySet()) {
            Player player = Bukkit.getPlayer(viewer.getKey());
            if (player != null) PlayerDisplays.removeAll(player, STRIP_KEY);
            viewer.getValue().texts.clear();
            viewer.getValue().stamps.clear();
        }
    }

    private static Board define(String id, Map<?, ?> properties) {
        Object variable = properties.get("variable");
        if (variable == null) return null;
        Board board = new Board(id);
        board.variable = variable.toString();
        board.title = text(properties.get("title"), id);
        board.display = text(properties.get("display"), "value");
        board.displayFunction = functionName(properties.get("display function"));
        board.entryFunction = functionName(properties.get("entry function"));
        Object displayVariable = properties.get("display variable");
        board.displayVariable = displayVariable == null ? null : displayVariable.toString();
        Object keyVariable = properties.get("key variable");
        board.keyVariable = keyVariable == null ? null : keyVariable.toString();
        if (properties.get("location") instanceof Location location) board.location = location.clone();
        Object icon = properties.get("icon");
        if (icon instanceof ItemType type) board.icon = type.getRandom();
        else if (icon instanceof ItemStack stack) board.icon = stack;
        Object accent = properties.get("accent");
        if (accent instanceof ch.njol.skript.util.Color color) board.accent = color.asBukkitColor();
        else if (accent instanceof Color color) board.accent = color;
        Object hex = properties.get("accent hex");
        if (hex != null) board.accentHex = hex.toString();
        return board;
    }

    private static String functionName(Object value) {
        if (value instanceof DynamicFunctionReference<?> reference) return reference.name();
        return value == null ? null : value.toString();
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : value.toString();
    }

    // ---------- the tick ----------

    private static void tick() {
        tick++;
        long started = System.nanoTime();
        try {
            Map<String, Board> current = boards;
            long phase = System.nanoTime();
            poll(current);
            phase = lap(0, phase);
            int index = 0;
            for (Board board : current.values()) {
                // staggered, so two boards are never read in the same tick
                long offset = index++ * 3L;
                if ((tick + offset) % RESCAN_TICKS == 0) rescan(board);
                else copySlice(board);
                applyRescan(board);
                if (board.dirty) build(board);
            }
            phase = lap(1, phase);
            refreshOneName();
            for (Board board : current.values()) render(board);
            updateStrips(current);
            phase = lap(2, phase);
            if (tick % ANIMATE_TICKS == 0) {
                for (Board board : current.values()) animate(board);
            }
            lap(3, phase);
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "leaderboard tick failed", throwable);
        }
        long took = System.nanoTime() - started;
        statTicks++;
        statTickNanos += took;
        statMaxTickNanos = Math.max(statMaxTickNanos, took);
    }

    /**
     * A {@value #POLL_TICKS}th of everyone online (a different part each tick, so each player every
     * {@value #POLL_TICKS} ticks), every board: one variable read each, all under one hold of
     * Skript's read lock.
     */
    private static void poll(Map<String, Board> current) {
        long part = tick % POLL_TICKS;
        int index = 0;
        FastVariables.lock();
        try {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (index++ % POLL_TICKS != part) continue;
                String uuid = key(player);
                for (Board board : current.values()) {
                    String key = board.keyVariable == null ? uuid : clanKey(board, uuid);
                    if (key == null) continue;
                    Object raw = FastVariables.get(board.variableName(key));
                    if (raw == null) {
                        if (board.values.remove(key) != null) board.dirty = true;
                    } else {
                        offer(board, key, raw);
                    }
                }
            }
        } finally {
            FastVariables.unlock();
        }
    }

    /** {<keyVariable>::<uuid>} as a key, inside {@link #poll}'s lock. */
    private static String clanKey(Board board, String uuid) {
        Object value = FastVariables.get(board.keyName(uuid));
        return value == null ? null : keyText(value);
    }

    /** A value as Skript writes it in a variable name (a clan id: 5 → "5"). Skript's conversion is slow, so it's kept. */
    private static String keyText(Object value) {
        String text = KEY_TEXTS.get(value);
        if (text == null) {
            text = SkriptBridge.key(value);
            if (KEY_TEXTS.size() > 10_000) KEY_TEXTS.clear();
            KEY_TEXTS.put(value, text);
        }
        return text;
    }

    /**
     * The whole list, for what changed while its owner was offline and what was deleted. It's
     * Skript's own map, so it's only read on the main thread, and a long one a slice a tick
     * ({@value #RESCAN_PER_TICK} entries, going on from the last key read). When the copy is done
     * the sorting thread compares it, and the keys that differ are read again here, a slice a tick
     * too (see {@link #applyRescan}): a value set meanwhile is never overwritten with the copy's
     * older one, and one that changed between slices is just read again.
     */
    private static void rescan(Board board) {
        if (board.copying || board.pending != null || board.comparing.get()) return;
        board.copying = true;
        board.copyFrom = null;
        board.copyKeys = new ArrayList<>();
        board.copyRaws = new ArrayList<>();
        copySlice(board);
    }

    /** The next slice of a rescan's copy; the last one hands it to the sorting thread. */
    @SuppressWarnings("unchecked")
    private static void copySlice(Board board) {
        if (!board.copying) return;
        Map<String, Object> live = SkriptBridge.list(board.variable + "::*");
        Map<String, Object> rest = live;
        if (board.copyFrom != null) {
            if (!(live instanceof NavigableMap<?, ?> navigable)) {
                // can't go on from a key: the whole copy again, in one go
                board.copyFrom = null;
                board.copyKeys.clear();
                board.copyRaws.clear();
            } else {
                rest = ((NavigableMap<String, Object>) navigable).tailMap(board.copyFrom, false);
            }
        }
        boolean sliced = live instanceof NavigableMap;
        int copied = 0;
        boolean done = true;
        try {
            for (Map.Entry<String, Object> entry : rest.entrySet()) {
                if (sliced && copied >= RESCAN_PER_TICK) {
                    done = false;
                    break;
                }
                copied++;
                board.copyFrom = entry.getKey();
                Object raw = entry.getValue();
                // {money::<uuid>} and {money::<uuid>::something} both set: the value sits under null
                if (raw instanceof Map<?, ?> branch) raw = branch.get(null);
                if (raw == null) continue;
                board.copyKeys.add(entry.getKey());
                board.copyRaws.add(raw);
            }
        } catch (ConcurrentModificationException changed) {
            // a script changed it from another thread mid-read: this slice again next tick
            return;
        }
        if (!done) return;
        board.copying = false;
        List<String> keys = board.copyKeys;
        List<Object> raws = board.copyRaws;
        board.copyKeys = null;
        board.copyRaws = null;
        board.comparing.set(true);
        sorter.execute(() -> {
            try {
                List<String> differ = new ArrayList<>();
                Set<String> seen = new HashSet<>(keys.size() * 2);
                for (int i = 0; i < keys.size(); i++) {
                    String key = keys.get(i);
                    seen.add(key);
                    Object raw = raws.get(i);
                    double sort = sortValue(raw);
                    if (Double.isNaN(sort)) continue;
                    Board.Value known = board.values.get(key);
                    if (known == null || known.sort() != sort || !Objects.equals(known.raw(), raw)) differ.add(key);
                }
                for (String key : board.values.keySet()) {
                    if (!seen.contains(key)) differ.add(key);
                }
                board.pendingAt = 0;
                board.pending = differ;
            } finally {
                board.comparing.set(false);
            }
        });
    }

    /** The keys a rescan found different, read again (now, so they're current) and put in. */
    private static void applyRescan(Board board) {
        List<String> pending = board.pending;
        if (pending == null) return;
        int end = Math.min(pending.size(), board.pendingAt + RESCAN_PER_TICK);
        for (int i = board.pendingAt; i < end; i++) {
            String key = pending.get(i);
            if (board.ofPlayers() && played(key) == null) continue;
            Object raw = SkriptBridge.get(board.variable + "::" + key);
            if (raw == null) {
                if (board.values.remove(key) != null) board.dirty = true;
            } else {
                offer(board, key, raw);
            }
        }
        board.pendingAt = end;
        if (end >= pending.size()) board.pending = null;
    }

    /** Puts a value in, marking the board when it changed. False when it can't be ranked. */
    private static boolean offer(Board board, String key, Object raw) {
        double sort = sortValue(raw);
        if (Double.isNaN(sort)) return false;
        Board.Value old = board.values.get(key);
        if (old != null && old.sort() == sort && Objects.equals(old.raw(), raw)) return true;
        board.values.put(key, new Board.Value(sort, raw));
        board.dirty = true;
        if (LEVEL_VARIABLE.equals(board.variable) && old != null && NAMES.containsKey(key)) STALE_NAMES.add(key);
        return true;
    }

    private static double sortValue(Object raw) {
        if (raw instanceof Number number) return number.doubleValue();
        if (raw instanceof Timespan timespan) return timespan.getAs(Timespan.TimePeriod.MILLISECOND);
        return Double.NaN;
    }

    /** Sorts on the sorting thread; the ranking it makes replaces the old one whole. */
    private static void build(Board board) {
        if (tick - board.lastBuildTick < BUILD_TICKS) return;
        if (!board.building.compareAndSet(false, true)) return;
        board.dirty = false;
        board.lastBuildTick = tick;
        sorter.execute(() -> {
            try {
                long started = System.nanoTime();
                board.snapshot = sort(board);
                long took = System.nanoTime() - started;
                synchronized (Leaderboards.class) {
                    statSorts++;
                    statSortNanos += took;
                    statMaxSortNanos = Math.max(statMaxSortNanos, took);
                    statEntries += board.snapshot.size();
                }
            } catch (Throwable throwable) {
                plugin.getLogger().log(Level.WARNING, "sorting leaderboard " + board.id + " failed", throwable);
            } finally {
                board.building.set(false);
            }
        });
    }

    private static Board.Snapshot sort(Board board) {
        List<Map.Entry<String, Board.Value>> entries = new ArrayList<>(board.values.size() + 16);
        for (Map.Entry<String, Board.Value> entry : board.values.entrySet()) {
            entries.add(Map.entry(entry.getKey(), entry.getValue()));
        }
        entries.sort((first, second) -> {
            int compared = Double.compare(second.getValue().sort(), first.getValue().sort());
            return compared != 0 ? compared : first.getKey().compareTo(second.getKey());
        });
        int size = entries.size();
        String[] keys = new String[size];
        Object[] raws = new Object[size];
        Map<String, Integer> ranks = new HashMap<>(size * 2);
        for (int i = 0; i < size; i++) {
            keys[i] = entries.get(i).getKey();
            raws[i] = entries.get(i).getValue().raw();
            ranks.put(keys[i], i + 1);
        }
        return new Board.Snapshot(board.versions.incrementAndGet(), keys, raws, Collections.unmodifiableMap(ranks));
    }

    // ---------- names ----------

    /** Their name here, or null when they never played here. Cached; online players always have one. */
    private static String played(String uuid) {
        if (PLAYED.containsKey(uuid)) return PLAYED.get(uuid);
        String name = null;
        try {
            name = Bukkit.getOfflinePlayer(UUID.fromString(uuid)).getName();
        } catch (IllegalArgumentException ignored) {
            // not a uuid
        }
        PLAYED.put(uuid, name);
        return name;
    }

    /** Their name as boards show it: playerDisplay(player, "[level] [prefix][player]"). */
    private static String displayName(String uuid) {
        Name name = NAMES.get(uuid);
        if (name == null) {
            name = new Name(fetchName(uuid), tick);
            NAMES.put(uuid, name);
        } else if (tick - name.fetched() > NAME_TTL) {
            STALE_NAMES.add(uuid);
        }
        return name.text();
    }

    private static String fetchName(String uuid) {
        String plain = played(uuid);
        try {
            OfflinePlayer player = Bukkit.getOfflinePlayer(UUID.fromString(uuid));
            Object display = SkriptBridge.callValue("playerDisplay", player, "[level] [prefix][player]");
            if (display != null) return display.toString();
        } catch (IllegalArgumentException ignored) {
            // not a uuid
        }
        return plain == null ? "???" : plain;
    }

    /** One stale name a tick; when it really changed, everything is drawn again. */
    private static void refreshOneName() {
        Iterator<String> iterator = STALE_NAMES.iterator();
        if (!iterator.hasNext()) return;
        String uuid = iterator.next();
        iterator.remove();
        Name old = NAMES.get(uuid);
        String text = fetchName(uuid);
        NAMES.put(uuid, new Name(text, tick));
        if (old == null || !old.text().equals(text)) nameVersion++;
    }

    /** Their rank or donor tier changed: their name is fetched again. */
    public static void refreshName(OfflinePlayer player) {
        STALE_NAMES.add(player.getUniqueId().toString());
    }

    // ---------- rows ----------

    static String rankText(int rank) {
        return switch (rank) {
            case 1 -> "<#FFD700><bold>#1</bold>";
            case 2 -> "<#D7DEE8><bold>#2</bold>";
            case 3 -> "<#CD7F32><bold>#3</bold>";
            default -> "&b#" + rank;
        };
    }

    /** A raw value as the board shows it ("&avalue" with value formatted). */
    private static String valueText(Board board, Object raw) {
        Object value = raw;
        if (board.displayFunction != null) {
            Object formatted = SkriptBridge.callValue(board.displayFunction, raw);
            if (formatted != null) value = formatted;
        }
        if (board.displayVariable != null) {
            Object shown = SkriptBridge.get(board.displayVariable + "::" + SkriptBridge.key(raw));
            if (shown != null) value = shown;
        }
        return board.display.replace("value", value instanceof String string ? string : Classes.toString(value));
    }

    /** One row of a board, or null when its script draws nothing for it. */
    private static String row(Board board, String key, int rank, Object raw) {
        Map<String, Row> rows = ROWS.computeIfAbsent(board.id, ignored -> new HashMap<>());
        Row cached = rows.get(key);
        if (cached != null && cached.rank() == rank && Objects.equals(cached.raw(), raw)
                && cached.names() == nameVersion && tick - cached.made() < ROW_TTL) {
            return cached.text();
        }
        String value = valueText(board, raw);
        String text;
        if (board.entryFunction != null) {
            Object drawn = SkriptBridge.callValue(board.entryFunction, key, board.id, rankText(rank), value);
            text = drawn == null ? null : drawn.toString();
        } else {
            String name = played(key);
            text = rankText(rank) + " &f<head:" + (name == null ? key : name) + "> &7" + displayName(key)
                    + "<reset>&8: &f" + value;
        }
        rows.put(key, new Row(rank, raw, nameVersion, text, tick));
        return text;
    }

    // ---------- the card and the strips ----------

    private static void render(Board board) {
        Board.Snapshot snapshot = board.snapshot;
        boolean expired = tick - board.renderedAt >= ROW_TTL;
        if (snapshot.version() == board.renderedVersion && board.renderedNames == nameVersion && !expired) return;
        board.renderedVersion = snapshot.version();
        board.renderedNames = nameVersion;
        board.renderedAt = tick;
        if (!board.hasCard()) return;
        if (board.card != null && board.card.alive()) {
            List<String> lines = new ArrayList<>(Card.LINES);
            lines.add("");
            for (int rank = 1; rank <= 5; rank++) {
                String key = snapshot.key(rank);
                String row = key == null ? null : row(board, key, rank, snapshot.raw(rank));
                // an open spot keeps the board 5 rows tall
                lines.add(row != null ? row : rankText(rank) + " &8??? &7&o(open spot)");
            }
            lines.add("");
            StringBuilder text = new StringBuilder();
            for (String line : lines) {
                if (!text.isEmpty()) text.append('\n');
                // a little room between the text and the panel's sides
                text.append("  ").append(line).append("<reset>  ");
            }
            String joined = text.toString();
            if (!joined.equals(board.card.text)) board.card.setText(joined);
        }
        // the strips follow in their own time (updateStrips)
        board.stamp++;
    }

    /**
     * Viewers' strips, round robin: a viewer's are brought up to date at most every
     * {@value #STRIP_TICKS} ticks, and only for as long as {@value #STRIP_BUDGET_NANOS} ns a tick
     * allows (the rest wait for the next tick). Only text that changed is sent.
     */
    private static void updateStrips(Map<String, Board> current) {
        if (VIEWER_ORDER.isEmpty()) return;
        long started = System.nanoTime();
        int size = VIEWER_ORDER.size();
        for (int visited = 0; visited < size; visited++) {
            if (stripCursor >= VIEWER_ORDER.size()) stripCursor = 0;
            UUID uuid = VIEWER_ORDER.get(stripCursor++);
            Viewer viewer = VIEWERS.get(uuid);
            Player player = Bukkit.getPlayer(uuid);
            if (viewer == null || player == null || tick - viewer.updatedAt < STRIP_TICKS) continue;
            boolean updated = false;
            for (Board board : current.values()) {
                if (!board.hasCard()) continue;
                Long seen = viewer.stamps.get(board.id);
                if (seen != null && seen == board.stamp) continue;
                viewer.stamps.put(board.id, board.stamp);
                strip(board, board.snapshot, player);
                updated = true;
            }
            if (updated) viewer.updatedAt = tick;
            if (System.nanoTime() - started > STRIP_BUDGET_NANOS) break;
        }
    }

    /** What a strip says: where they (or their clan) stand on the board. */
    private static String stripText(Board board, Board.Snapshot snapshot, Player player) {
        String key = keyFor(board, key(player));
        if (key == null) {
            // only boards with a key variable leave a player out: the clans board
            return "&7You aren't in a clan yet";
        }
        Integer rank = snapshot.rank(key);
        if (rank == null) return "&7You aren't ranked yet";
        String who = board.keyVariable != null ? "Your clan is" : "You're";
        if (rank <= 5) {
            return "<" + board.accentHex + ">★ &f" + who + " " + rankText(rank) + " &fon this board! <" + board.accentHex + ">★";
        }
        String row = row(board, key, rank, snapshot.raw(rank));
        return "<" + board.accentHex + ">➜ " + (row == null ? "" : row);
    }

    /** Sends the player's strip under the board if they don't have it, then its text if it changed. */
    private static void strip(Board board, Board.Snapshot snapshot, Player player) {
        Viewer viewer = VIEWERS.get(player.getUniqueId());
        if (viewer == null) return;
        Map<String, String> shown = viewer.texts;
        String stripKey = STRIP_KEY + board.id + " strip";
        String frameKey = STRIP_KEY + board.id + " frame";
        TextDisplay strip = PlayerDisplays.get(player, stripKey);
        TextDisplay frame = PlayerDisplays.get(player, frameKey);
        if (strip == null || frame == null) {
            // one line, set below the card's frame; its own frame shows about 0.05 around it
            frame = PlayerDisplays.create(player, frameKey, board.location);
            Card.style(frame, board.accent, new Vector3f(0, -0.5f, -0.012f), new Vector3f(1.06f, 1.4f, 1));
            frame.setTextOpacity((byte) 0);
            strip = PlayerDisplays.create(player, stripKey, board.location);
            Card.style(strip, Card.DARK, new Vector3f(0, -0.45f, 0), new Vector3f(1, 1, 1));
            shown.remove(board.id);
        }
        String text = "  " + stripText(board, snapshot, player) + "<reset>  ";
        if (text.equals(shown.get(board.id))) return;
        shown.put(board.id, text);
        setText(text, strip, frame);
        // the frame first, so the strip draws over it
        PlayerDisplays.update(player, frameKey);
        PlayerDisplays.update(player, stripKey);
    }

    /** Moves a card along, building it first if its chunk is loaded but its parts are gone. */
    private static void animate(Board board) {
        if (ensureCard(board)) board.card.animate(board);
    }

    /** Builds the card if it's missing and its chunk ticks entities. False when there's no card to show. */
    private static boolean ensureCard(Board board) {
        if (!board.hasCard()) return false;
        Location location = board.location;
        int chunkX = location.getBlockX() >> 4, chunkZ = location.getBlockZ() >> 4;
        if (!location.getWorld().isChunkLoaded(chunkX, chunkZ)) return false;
        // only where entities are ticking: anywhere else a non-persistent display is gone right away
        if (location.getWorld().getChunkAt(chunkX, chunkZ).getLoadLevel() != Chunk.LoadLevel.ENTITY_TICKING) return false;
        if (board.card == null || !board.card.alive()) {
            if (board.card != null) board.card.remove();
            board.card = Card.build(board);
            board.renderedVersion = -1;
            render(board);
        }
        return true;
    }

    /** Players in spawn see a strip under each card with their own row. */
    public static void view(Player player, boolean viewing) {
        UUID uuid = player.getUniqueId();
        if (!viewing) {
            if (VIEWERS.remove(uuid) != null) {
                VIEWER_ORDER.remove(uuid);
                PlayerDisplays.removeAll(player, STRIP_KEY);
            }
            return;
        }
        if (VIEWERS.containsKey(uuid)) return;
        Viewer viewer = new Viewer();
        VIEWERS.put(uuid, viewer);
        VIEWER_ORDER.add(uuid);
        // theirs right away, then with everyone else's
        for (Board board : boards.values()) {
            if (!board.hasCard()) continue;
            viewer.stamps.put(board.id, board.stamp);
            strip(board, board.snapshot, player);
        }
        viewer.updatedAt = tick;
    }

    // ---------- keys ----------

    /** How "%player%" is written in a variable name. */
    private static String key(Player player) {
        return KEYS.computeIfAbsent(player.getUniqueId(), ignored -> SkriptBridge.key(player));
    }

    /** The key of the player's own row: their uuid, or what {<keyVariable>::<uuid>} holds (their clan). */
    private static String keyFor(Board board, String uuid) {
        if (board.keyVariable == null) return uuid;
        Object value = SkriptBridge.get(board.keyVariable + "::" + uuid);
        return value == null ? null : keyText(value);
    }

    // ---------- for scripts and /top (any thread: rankings are immutable) ----------

    public static Set<String> ids() {
        return boards.keySet();
    }

    public static Integer rankOf(String board, String key) {
        Board found = boards.get(board);
        return found == null ? null : found.snapshot.rank(key);
    }

    public static String keyAt(String board, int rank) {
        Board found = boards.get(board);
        return found == null ? null : found.snapshot.key(rank);
    }

    /**
     * The boards for the website, as plain text: each board's top {@code limit}, with the player's
     * name and value split apart when the board draws rows the usual way. Main thread.
     */
    public static com.google.gson.JsonArray web(int limit) {
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        for (Board board : boards.values()) {
            com.google.gson.JsonObject json = new com.google.gson.JsonObject();
            json.addProperty("id", board.id);
            json.addProperty("title", me.mrscopes.beans.web.WebText.plain(board.title));
            json.addProperty("accent", board.accentHex);
            com.google.gson.JsonArray rows = new com.google.gson.JsonArray();
            Board.Snapshot snapshot = board.snapshot;
            for (int rank = 1; rank <= Math.min(limit, snapshot.size()); rank++) {
                String key = snapshot.key(rank);
                String text = row(board, key, rank, snapshot.raw(rank));
                if (text == null) continue;
                com.google.gson.JsonObject row = new com.google.gson.JsonObject();
                row.addProperty("rank", rank);
                if (board.entryFunction == null) {
                    row.addProperty("name", played(key));
                    row.addProperty("uuid", key);
                    row.addProperty("value", me.mrscopes.beans.web.WebText.plain(valueText(board, snapshot.raw(rank))));
                } else {
                    // drawn by its script (clans): the whole line, minus the rank
                    String line = me.mrscopes.beans.web.WebText.plain(text).replaceFirst("^#?\\d+\\.?\\s*", "");
                    row.addProperty("text", line);
                }
                rows.add(row);
            }
            json.add("rows", rows);
            out.add(json);
        }
        return out;
    }

    /** A player's rank on each board ranked by uuid (not clans), for their profile. Main thread. */
    public static com.google.gson.JsonArray ranks(String uuid) {
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        for (Board board : boards.values()) {
            if (board.keyVariable != null) continue;
            Integer rank = board.snapshot.rank(uuid);
            if (rank == null) continue;
            com.google.gson.JsonObject json = new com.google.gson.JsonObject();
            json.addProperty("title", me.mrscopes.beans.web.WebText.plain(board.title));
            json.addProperty("rank", rank);
            json.addProperty("value", me.mrscopes.beans.web.WebText.plain(valueText(board, board.snapshot.raw(rank))));
            out.add(json);
        }
        return out;
    }

    /** /top: a board's top 5, and the sender's own row when it's lower. Main thread. */
    static void sendTop(CommandSender sender, String id) {
        Board board = id == null ? null : boards.get(id.toLowerCase());
        if (board == null) {
            sender.sendMessage(parse("&c/top <" + String.join(" | ", boards.keySet()) + ">"));
            return;
        }
        Board.Snapshot snapshot = board.snapshot;
        List<String> lines = new ArrayList<>();
        for (int rank = 1; rank <= Math.min(5, snapshot.size()); rank++) {
            String row = row(board, snapshot.key(rank), rank, snapshot.raw(rank));
            if (row != null) lines.add(row);
        }
        if (sender instanceof Player player) {
            String key = keyFor(board, key(player));
            Integer rank = snapshot.rank(key);
            if (rank != null && rank > 5) {
                String row = row(board, key, rank, snapshot.raw(rank));
                if (row != null) lines.add(row);
            }
        }
        sender.sendMessage(Component.empty());
        sender.sendMessage(parse(board.title));
        sender.sendMessage(Component.empty());
        for (String line : lines) sender.sendMessage(parse(line));
        sender.sendMessage(Component.empty());
    }

    private static long lap(int phase, long since) {
        long now = System.nanoTime();
        statPhaseNanos[phase] += now - since;
        return now;
    }

    /** What it has cost since the last reset: main thread per tick, and sorting (on its own thread). */
    public static synchronized String stats(boolean reset) {
        String text = String.format(java.util.Locale.ROOT,
                "ticks %d: avg %.1f µs, max %.1f µs | sorts %d: avg %.1f µs, max %.1f µs, avg %d entries",
                statTicks, statTicks == 0 ? 0 : statTickNanos / 1000.0 / statTicks, statMaxTickNanos / 1000.0,
                statSorts, statSorts == 0 ? 0 : statSortNanos / 1000.0 / statSorts, statMaxSortNanos / 1000.0,
                statSorts == 0 ? 0 : statEntries / statSorts);
        StringBuilder phases = new StringBuilder(text).append(" | per tick:");
        for (int i = 0; i < PHASES.length; i++) {
            phases.append(String.format(java.util.Locale.ROOT, " %s %.1f µs", PHASES[i],
                    statTicks == 0 ? 0 : statPhaseNanos[i] / 1000.0 / statTicks));
            if (reset) statPhaseNanos[i] = 0;
        }
        text = phases.toString();
        if (reset) {
            statTicks = statTickNanos = statMaxTickNanos = statSorts = statSortNanos = statMaxSortNanos = statEntries = 0;
        }
        return text;
    }

    /**
     * Puts the same text on several displays, converted to Minecraft's own component once (the API
     * converts it again for every display, and that conversion is most of the cost).
     */
    static void setText(String text, TextDisplay... displays) {
        net.minecraft.network.chat.Component vanilla = PaperAdventure.asVanilla(parse(text));
        for (TextDisplay display : displays) {
            ((CraftTextDisplay) display).getHandle().setText(vanilla);
        }
    }

    /** Text the way a script's "formatted" makes it. */
    static Component parse(String text) {
        return TextComponentParser.instance().parse(text);
    }

    // ---------- players ----------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String uuid = key(player);
        PLAYED.put(uuid, player.getName());
        // their rank or name may have changed while they were away
        NAMES.remove(uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        // PlayerDisplays forgets their strips itself
        VIEWERS.remove(uuid);
        VIEWER_ORDER.remove(uuid);
        KEYS.remove(uuid);
    }
}
