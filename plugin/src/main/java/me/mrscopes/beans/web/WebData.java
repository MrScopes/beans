package me.mrscopes.beans.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.mrscopes.beans.leaderboard.Leaderboards;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.skriptlang.skript.bukkit.text.TextComponentParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * What the site shows besides enchantments. Everything is read on the main thread: the status
 * every 10 seconds into one cached answer, and a player's profile when someone asks for it.
 */
final class WebData {

    private WebData() {}

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static JavaPlugin plugin;
    private static BukkitTask task;
    private static volatile byte[] status;
    // everyone who's played, for search: {lowercase name, name, uuid}, refreshed every minute
    private static volatile String[][] names = new String[0][];
    private static int snapshots;

    static void enable(JavaPlugin owner) {
        plugin = owner;
        task = Bukkit.getScheduler().runTaskTimer(owner, WebData::snapshot, 40L, 200L);
    }

    static void disable() {
        if (task != null) task.cancel();
        task = null;
    }

    static byte[] status() {
        return status;
    }

    // sprites ([item/x@gui] once plain) don't mean anything on the site
    private static final java.util.regex.Pattern SPRITE = java.util.regex.Pattern.compile("\\[[^\\]\\s]*@[^\\]\\s]*]");

    static String plain(Object text) {
        if (text == null) return "";
        var serializer = PlainTextComponentSerializer.plainText();
        String plain = text instanceof net.kyori.adventure.text.Component component
                ? serializer.serialize(component)
                : serializer.serialize(TextComponentParser.instance().parse(text.toString()));
        return SPRITE.matcher(plain).replaceAll("").replaceAll("\\s{2,}", " ").trim();
    }

    static String key(Object value) {
        return SkriptBridge.key(value);
    }

    // ---------- the status ----------

    private static void snapshot() {
        try {
            if (snapshots++ % 6 == 0) indexNames();
            if (!SkriptBridge.has("giveawayPrizeSummary")) return;
            JsonObject root = new JsonObject();

            JsonObject server = new JsonObject();
            server.addProperty("address", plugin.getConfig().getString("website.server-address"));
            server.addProperty("discord", plugin.getConfig().getString("website.discord-invite"));
            server.addProperty("max", Bukkit.getMaxPlayers());
            server.addProperty("players", names.length);
            root.add("server", server);

            JsonArray online = new JsonArray();
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (SkriptBridge.get("-vanish::" + key(player)) != null) continue;
                JsonObject entry = new JsonObject();
                entry.addProperty("name", player.getName());
                entry.addProperty("uuid", player.getUniqueId().toString());
                entry.addProperty("level", SkriptBridge.number(SkriptBridge.get("level::" + key(player)), 0));
                online.add(entry);
            }
            root.add("online", online);

            JsonArray giveaways = new JsonArray();
            for (String id : SkriptBridge.list("giveaways active::*").keySet()) {
                String base = "giveaways::" + id + "::";
                JsonObject entry = new JsonObject();
                entry.addProperty("id", id);
                entry.addProperty("title", plain(SkriptBridge.get(base + "title")));
                entry.addProperty("ends", (long) SkriptBridge.number(SkriptBridge.get(base + "ends"), 0));
                entry.addProperty("winners", (long) SkriptBridge.number(SkriptBridge.get(base + "winners"), 1));
                entry.addProperty("entries", SkriptBridge.list(base + "entrants::*").size());
                List<String> prizes = new ArrayList<>();
                for (Object line : SkriptBridge.callValues("giveawayPrizeLines", id)) prizes.add(plain(line));
                entry.addProperty("prize", String.join(", ", prizes));
                // the item, as discord shows it: its name, then its lore
                Object item = SkriptBridge.get(base + "item");
                if (item != null) {
                    JsonArray tooltip = new JsonArray();
                    for (Object line : SkriptBridge.callValues("giveawayItemTooltip", item)) {
                        String clean = SkriptBridge.callText("giveawayDiscordText", line);
                        if (clean != null && !clean.isBlank()) tooltip.add(clean);
                    }
                    if (!tooltip.isEmpty()) entry.add("item", tooltip);
                }
                entry.addProperty("host", plain(SkriptBridge.get(base + "host")));
                giveaways.add(entry);
            }
            root.add("giveaways", giveaways);

            // newest first
            List<Integer> patches = new ArrayList<>();
            for (String number : SkriptBridge.list("patches::*").keySet()) patches.add(Integer.parseInt(number));
            patches.sort(java.util.Comparator.reverseOrder());
            JsonArray changelog = new JsonArray();
            for (int number : patches) {
                String base = "patch::" + number + "::";
                JsonObject entry = new JsonObject();
                entry.addProperty("version", number);
                entry.addProperty("date", plain(SkriptBridge.callText("patchDate", (long) number)));
                Object title = SkriptBridge.get(base + "title");
                if (title != null && !title.toString().isBlank()) entry.addProperty("title", title.toString());
                Object raw = SkriptBridge.get(base + "body");
                entry.addProperty("raw", raw == null ? "" : raw.toString());
                entry.addProperty("released", (long) SkriptBridge.number(SkriptBridge.get(base + "released"), 0));
                entry.addProperty("window", (long) SkriptBridge.number(SkriptBridge.get(base + "window"), 0));
                entry.add("rewards", rewards(base));
                changelog.add(entry);
            }
            root.add("changelog", changelog);

            // who wields each ultimate
            JsonArray ultimates = new JsonArray();
            for (Object ultimate : SkriptBridge.callValues("ultimateList")) {
                JsonObject entry = new JsonObject();
                entry.addProperty("id", ultimate.toString());
                Object owner = SkriptBridge.get("ultimate::" + ultimate + "::owner");
                if (owner != null) {
                    entry.addProperty("uuid", owner.toString());
                    entry.addProperty("wielder", plain(SkriptBridge.get("ultimate::" + ultimate + "::name")));
                }
                Object color = SkriptBridge.get("-ce::" + ultimate + "::color");
                if (color != null) entry.addProperty("color", color.toString());
                ultimates.add(entry);
            }
            root.add("ultimates", ultimates);

            root.add("leaderboards", Leaderboards.web(10));
            root.addProperty("generated", System.currentTimeMillis());
            status = GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Website status failed", throwable);
        }
    }

    /** a patch's rewards: whatever the script keeps for each (beacons, level, ...), and its id */
    private static JsonArray rewards(String base) {
        JsonArray out = new JsonArray();
        for (String id : SkriptBridge.list(base + "rewards::*").keySet()) {
            JsonObject reward = new JsonObject();
            for (Map.Entry<String, Object> entry : SkriptBridge.list(base + "rewards::" + id + "::*").entrySet()) {
                if (entry.getKey() == null) continue;
                if (entry.getValue() instanceof Number number) reward.addProperty(entry.getKey(), number);
                else reward.addProperty(entry.getKey(), String.valueOf(entry.getValue()));
            }
            reward.addProperty("id", id);
            out.add(reward);
        }
        return out;
    }

    private static final java.util.regex.Pattern FIELD = java.util.regex.Pattern.compile("[a-z ]{1,20}");
    private static final int MOST_REWARDS = 20;

    /**
     * POST /api/patch: releases a patch, changes one that's out ("editing") or deletes it ("delete"), from what the editor sent.
     * Everything goes to the scripts as typed ({-patch form::*}); patchRelease checks it and says what's wrong.
     * The caller has already checked they're an admin.
     */
    static byte[] releasePatch(java.util.UUID admin, byte[] body) throws Exception {
        String message;
        try {
            JsonObject form = com.google.gson.JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            message = Bukkit.getScheduler().callSyncMethod(plugin, () -> release(admin, form)).get(10, TimeUnit.SECONDS);
        } catch (com.google.gson.JsonParseException | IllegalStateException exception) {
            message = "That didn't come through right. Reload the page and try again.";
        }
        JsonObject json = new JsonObject();
        json.addProperty("ok", message.isEmpty());
        json.addProperty("message", message);
        return GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
    }

    private static String release(java.util.UUID admin, JsonObject form) {
        String base = "-patch form::";
        SkriptBridge.delete(base + "*");
        try {
            for (String key : new String[]{"number", "title", "body", "window"}) {
                if (form.has(key)) SkriptBridge.set(base + key, form.get(key).getAsString());
            }
            if (form.has("delete") && form.get("delete").getAsBoolean()) {
                String number = form.get("number").getAsString().trim();
                Object result = SkriptBridge.callValue("patchDelete", number);
                if (result == null) return "The changelog isn't loaded right now.";
                if (result.toString().isEmpty()) {
                    plugin.getLogger().info(Bukkit.getOfflinePlayer(admin).getName() + " deleted Patch " + number + " from the website");
                    snapshot();
                }
                return result.toString();
            }
            boolean editing = form.has("editing") && form.get("editing").getAsBoolean();
            int count = 0;
            if (form.has("rewards")) for (var element : form.getAsJsonArray("rewards")) {
                if (++count > MOST_REWARDS) return "That's too many rewards (" + MOST_REWARDS + " at most).";
                String reward = base + "rewards::" + count;
                SkriptBridge.set(reward, true);
                for (var field : element.getAsJsonObject().entrySet()) {
                    String value = field.getValue().getAsString();
                    if (!FIELD.matcher(field.getKey()).matches()) continue;
                    // it ends up in a variable's name
                    if (field.getKey().equals("id") && !value.matches("[0-9]{1,9}")) continue;
                    SkriptBridge.set(reward + "::" + field.getKey(), value);
                }
            }
            Object result = SkriptBridge.callValue("patchRelease", editing);
            if (result == null) return "The changelog isn't loaded right now.";
            if (result.toString().isEmpty()) {
                plugin.getLogger().info(Bukkit.getOfflinePlayer(admin).getName() + (editing ? " edited" : " released") + " Patch " + form.get("number").getAsString().trim() + " from the website");
                snapshot();
            }
            return result.toString();
        } finally {
            SkriptBridge.delete(base + "*");
        }
    }

    private static void indexNames() {
        List<String[]> found = new ArrayList<>();
        for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
            String name = player.getName();
            if (name != null) found.add(new String[]{name.toLowerCase(), name, player.getUniqueId().toString()});
        }
        found.sort((a, b) -> a[0].compareTo(b[0]));
        names = found.toArray(new String[0][]);
    }

    /** Up to 8 players whose names start with (then contain) the text. Any thread. */
    static byte[] search(String text) {
        JsonArray out = new JsonArray();
        String query = text == null ? "" : text.toLowerCase().trim();
        if (!query.isEmpty()) {
            String[][] all = names;
            for (int pass = 0; pass < 2 && out.size() < 8; pass++) {
                for (String[] entry : all) {
                    boolean match = pass == 0 ? entry[0].startsWith(query) : !entry[0].startsWith(query) && entry[0].contains(query);
                    if (!match) continue;
                    JsonObject json = new JsonObject();
                    json.addProperty("name", entry[1]);
                    json.addProperty("uuid", entry[2]);
                    out.add(json);
                    if (out.size() >= 8) break;
                }
            }
        }
        return GSON.toJson(out).getBytes(StandardCharsets.UTF_8);
    }

    // ---------- a profile ----------

    /** A player's public profile, or null when nobody by that name has played. Waits for the main thread. */
    static byte[] player(String name, String cookies) throws Exception {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")) return null;
        // punishments only go out to a signed in mod or above
        WebSession.Session viewer = WebSession.current(cookies);
        return Bukkit.getScheduler().callSyncMethod(plugin, () -> profile(name, viewer != null && staff(viewer.player()))).get(5, TimeUnit.SECONDS);
    }

    private static final Set<String> STAFF = Set.of("mod", "sr-mod", "admin");

    private static boolean staff(java.util.UUID uuid) {
        Object group = SkriptBridge.get("group::" + key(Bukkit.getOfflinePlayer(uuid)));
        return group != null && STAFF.contains(group.toString());
    }

    /** Whether they're an admin right now (by the scripts' groups, or op). Main thread. */
    static boolean admin(java.util.UUID uuid) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        Object group = SkriptBridge.get("group::" + key(player));
        return player.isOp() || (group != null && group.toString().equals("admin"));
    }

    private static byte[] profile(String name, boolean staff) {
        OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(name);
        if (player == null || (!player.hasPlayedBefore() && !player.isOnline())) return null;
        String uuid = player.getUniqueId().toString();
        String key = key(player);

        JsonObject json = new JsonObject();
        json.addProperty("name", player.getName());
        json.addProperty("uuid", uuid);
        boolean vanished = player.isOnline() && SkriptBridge.get("-vanish::" + key) != null;
        json.addProperty("online", player.isOnline() && !vanished);
        json.addProperty("level", SkriptBridge.number(SkriptBridge.get("level::" + key), 0));
        Object group = SkriptBridge.get("group::" + key);
        json.addProperty("rank", group == null ? "default" : group.toString());
        Object clan = SkriptBridge.get("clan::" + key);
        if (clan != null) {
            Object clanName = SkriptBridge.get("clans::" + SkriptBridge.key(clan) + "::name");
            if (clanName != null) json.addProperty("clan", plain(clanName));
        }
        JsonArray ultimates = new JsonArray();
        for (Object ultimate : SkriptBridge.callValues("ultimateList")) {
            Object owner = SkriptBridge.get("ultimate::" + ultimate + "::owner");
            if (uuid.equals(owner == null ? null : owner.toString())) ultimates.add(ultimate.toString());
        }
        json.add("ultimates", ultimates);

        JsonObject stats = new JsonObject();
        for (String stat : new String[]{"money", "dust", "blocks", "kills", "deaths", "trophies", "bounty", "beacons"}) {
            stats.addProperty(stat, SkriptBridge.number(SkriptBridge.get(stat + "::" + key), 0));
        }
        try {
            // minutes, from the world's own stats (works offline too)
            stats.addProperty("playtime", player.getStatistic(org.bukkit.Statistic.PLAY_ONE_MINUTE) / 20 / 60);
        } catch (RuntimeException ignored) {
            stats.addProperty("playtime", 0);
        }
        json.add("stats", stats);
        json.addProperty("linked", SkriptBridge.get("discord linked account." + key) != null);
        json.addProperty("firstPlayed", player.getFirstPlayed());
        json.addProperty("lastSeen", player.isOnline() && !vanished ? System.currentTimeMillis() : player.getLastSeen());
        json.add("leaderboards", Leaderboards.ranks(uuid));
        if (staff) json.add("punishments", punishments(key));
        return GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
    }

    // ---------- punishments (staff only) ----------

    /** what's on them now (ban, mute, voice mute) and everything they've ever gotten, newest first */
    private static JsonObject punishments(String key) {
        JsonObject out = new JsonObject();
        JsonArray active = new JsonArray();
        for (String type : new String[]{"ban", "mute", "voice mute"}) {
            if (SkriptBridge.get(type + "::" + key + "::reason") == null) continue;
            long at = millis(SkriptBridge.get(type + "::" + key + "::punished at"));
            Object duration = SkriptBridge.get(type + "::" + key + "::duration");
            long length = millis(duration);
            long until = "forever".equals(String.valueOf(duration)) ? -1 : at + length;
            // an expired one only clears when they next join: don't show it as active
            if (until != -1 && until < System.currentTimeMillis()) continue;
            JsonObject entry = new JsonObject();
            entry.addProperty("type", type.equals("ban") ? "Ban" : type.equals("mute") ? "Chat Mute" : "Voice Mute");
            entry.addProperty("reason", plain(SkriptBridge.get(type + "::" + key + "::reason")));
            entry.addProperty("by", staffName(SkriptBridge.get(type + "::" + key + "::punished by")));
            entry.addProperty("at", at);
            entry.addProperty("until", until);
            active.add(entry);
        }
        out.add("active", active);

        JsonArray history = new JsonArray();
        String base = "punish history::" + key + "::";
        int size = SkriptBridge.list(base + "*").size();
        for (int n = size; n >= 1; n--) {
            Object type = SkriptBridge.get(base + n);
            if (type == null) continue;
            JsonObject entry = new JsonObject();
            entry.addProperty("type", plain(type));
            entry.addProperty("reason", plain(SkriptBridge.get(base + n + "::reason")));
            Object duration = SkriptBridge.get(base + n + "::duration");
            entry.addProperty("duration", duration == null ? "" : plain(duration));
            entry.addProperty("by", staffName(SkriptBridge.get(base + n + "::staff")));
            entry.addProperty("at", millis(SkriptBridge.get(base + n + "::punished at")));
            history.add(entry);
        }
        out.add("history", history);
        return out;
    }

    /** a skript date or timespan in millis (0 when it's neither) */
    private static long millis(Object value) {
        if (value instanceof java.util.Date date) return date.getTime();
        if (value instanceof ch.njol.skript.util.Timespan span) return span.getAs(ch.njol.skript.util.Timespan.TimePeriod.MILLISECOND);
        return 0;
    }

    private static String staffName(Object staff) {
        if (staff instanceof OfflinePlayer player) return player.getName() == null ? "?" : player.getName();
        return staff == null ? "Console" : plain(staff);
    }
}
