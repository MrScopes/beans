package me.mrscopes.beans.leaderboard;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One leaderboard: its definition (from leaderboard/leaderboards.sk's {-leaderboard::<id>::*}), the
 * values of everyone on it, and the latest ranking.
 * <p>
 * {@link #values} is written on the main thread and read by the sorting thread, which publishes
 * {@link #snapshot}: immutable, so anything (async Skript too) can read it.
 */
final class Board {
    record Value(double sort, Object raw) {}

    /** A ranking: index 0 is #1. */
    record Snapshot(long version, String[] keys, Object[] raws, Map<String, Integer> ranks) {
        static final Snapshot EMPTY = new Snapshot(0, new String[0], new Object[0], Map.of());

        int size() {
            return keys.length;
        }

        /** 1-based rank, or null when they aren't on it. */
        Integer rank(String key) {
            return key == null ? null : ranks.get(key);
        }

        String key(int rank) {
            return rank >= 1 && rank <= keys.length ? keys[rank - 1] : null;
        }

        Object raw(int rank) {
            return rank >= 1 && rank <= raws.length ? raws[rank - 1] : null;
        }
    }

    final String id;
    String title = "";
    /** The Skript list it ranks: {<variable>::<key>}. */
    String variable;
    /** "&avalue": "value" is replaced with the formatted value. */
    String display = "value";
    /** Skript functions, by name. displayFunction(raw) formats a value; entryFunction draws a row itself. */
    String displayFunction, displayVariable, entryFunction;
    /** Where a player's own row is, when it isn't their uuid: {<keyVariable>::<uuid>} (the clans board's "clan"). */
    String keyVariable;
    String accentHex = "#FFE08A";
    Location location;
    ItemStack icon;
    Color accent = Color.fromRGB(201, 162, 39);

    final ConcurrentHashMap<String, Value> values = new ConcurrentHashMap<>();
    volatile Snapshot snapshot = Snapshot.EMPTY;
    final AtomicLong versions = new AtomicLong();
    final AtomicBoolean building = new AtomicBoolean();
    /** A rescan's copy is being compared on the sorting thread. */
    final AtomicBoolean comparing = new AtomicBoolean();
    /** A rescan's copy of the list, made a slice a tick on the main thread, going on after {@link #copyFrom}. */
    boolean copying;
    String copyFrom;
    java.util.List<String> copyKeys;
    java.util.List<Object> copyRaws;
    /** What the last rescan found different, read again a slice a tick ({@link #pendingAt} is how far). */
    volatile java.util.List<String> pending;
    int pendingAt;

    // main thread only
    boolean dirty = true;
    long lastBuildTick = Long.MIN_VALUE / 2;
    long renderedVersion = -1;
    long renderedNames = -1;
    long renderedAt;
    Card card;

    /** Counts up every time the card is drawn again: a viewer's strips are behind while theirs is older. */
    long stamp;
    private final java.util.HashMap<String, String> variableNames = new java.util.HashMap<>();
    private final java.util.HashMap<String, String> keyNames = new java.util.HashMap<>();

    Board(String id) {
        this.id = id;
    }

    /** "<variable>::<key>" as Skript stores it, kept so a poll doesn't build it again. Main thread. */
    String variableName(String key) {
        return variableNames.computeIfAbsent(key, ignored -> me.mrscopes.beans.skript.FastVariables.name(variable + "::" + key));
    }

    /** "<keyVariable>::<uuid>" the same way. */
    String keyName(String uuid) {
        return keyNames.computeIfAbsent(uuid, ignored -> me.mrscopes.beans.skript.FastVariables.name(keyVariable + "::" + uuid));
    }

    /** A board of players: keys are uuids, and ones that never played here are left off. */
    boolean ofPlayers() {
        return entryFunction == null;
    }

    boolean hasCard() {
        return location != null && location.getWorld() != null;
    }
}
