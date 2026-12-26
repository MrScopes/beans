package me.mrscopes.beans.web;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/** Signing in on the site: Discord says who you are, your link says which Minecraft account that is. */
final class WebSession {

    private WebSession() {}

    /** What a page answers with: html, or a redirect, maybe setting the cookie. */
    record Reply(int status, String html, String location, String cookie) {
        static Reply page(String html) { return new Reply(200, html, null, null); }
        static Reply redirect(String location, String cookie) { return new Reply(302, "", location, cookie); }
    }

    record Session(UUID player, String discordId, String discordName, String discordAvatar, long expires) {}

    static final String COOKIE = "beans_session";
    private static final long LIFETIME = TimeUnit.DAYS.toMillis(30);
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();
    // login states sent through Discord, so nobody can finish someone else's sign in
    private static final Map<String, Long> LOGINS = new ConcurrentHashMap<>();
    static final String LOGIN_PREFIX = "login.";
    private static JavaPlugin plugin;
    private static Path file;

    static void enable(JavaPlugin owner) {
        plugin = owner;
        file = owner.getDataFolder().toPath().resolve("web").resolve("sessions.json");
        try {
            if (Files.exists(file)) {
                Map<String, Session> saved = GSON.fromJson(Files.readString(file), new TypeToken<Map<String, Session>>() {}.getType());
                if (saved != null) saved.forEach((token, session) -> {
                    if (session.expires() > System.currentTimeMillis()) SESSIONS.put(token, session);
                });
            }
        } catch (Exception exception) {
            owner.getLogger().log(Level.WARNING, "Couldn't read the website's sessions", exception);
        }
    }

    private static synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(SESSIONS));
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Couldn't save the website's sessions", exception);
        }
    }

    private static String token() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean secure() {
        return plugin.getConfig().getString("website.public-url", "").startsWith("https:");
    }

    static String cookie(String token, long maxAgeSeconds) {
        return COOKIE + "=" + token + "; Path=/; Max-Age=" + maxAgeSeconds + "; HttpOnly; SameSite=Lax" + (secure() ? "; Secure" : "");
    }

    /** A new session for them, as the Set-Cookie value. */
    static String start(UUID player, JsonObject discordUser) {
        SESSIONS.values().removeIf(session -> session.expires() < System.currentTimeMillis());
        String token = token();
        String avatar = discordUser.has("avatar") && !discordUser.get("avatar").isJsonNull() ? discordUser.get("avatar").getAsString() : null;
        SESSIONS.put(token, new Session(player, discordUser.get("id").getAsString(), WebLink.displayName(discordUser), avatar,
                System.currentTimeMillis() + LIFETIME));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, WebSession::save);
        return cookie(token, LIFETIME / 1000);
    }

    static String tokenFrom(String cookieHeader) {
        if (cookieHeader == null) return null;
        for (String part : cookieHeader.split(";")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && pair[0].equals(COOKIE)) return pair[1];
        }
        return null;
    }

    /** Their session, if it's real, current, and the accounts are still linked. Waits for the main thread. */
    static Session current(String cookieHeader) throws Exception {
        String token = tokenFrom(cookieHeader);
        Session session = token == null ? null : SESSIONS.get(token);
        if (session == null) return null;
        boolean linked = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
            Object id = SkriptBridge.get("discord linked account." + WebData.key(Bukkit.getOfflinePlayer(session.player())));
            return id != null && id.toString().equals(session.discordId());
        }).get(5, TimeUnit.SECONDS);
        if (session.expires() < System.currentTimeMillis() || !linked) {
            end(cookieHeader);
            return null;
        }
        return session;
    }

    static void end(String cookieHeader) {
        String token = tokenFrom(cookieHeader);
        if (token != null && SESSIONS.remove(token) != null) Bukkit.getScheduler().runTaskAsynchronously(plugin, WebSession::save);
    }

    // ---------- pages ----------

    /** /login: off to Discord, identify only. */
    static Reply login() {
        if (!WebLink.configured()) return Reply.page(Pages.page("Signing in is off", "<p>Discord sign in isn't set up on this server yet.</p>"));
        LOGINS.values().removeIf(expires -> expires < System.currentTimeMillis());
        String state = LOGIN_PREFIX + token();
        LOGINS.put(state, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10));
        return Reply.redirect(WebLink.authorizeUrl("identify", state), null);
    }

    /** Discord sent a sign in back to /redirect. */
    static Reply finish(String code, String state, String error) {
        Long expires = LOGINS.remove(state);
        if (error != null || code == null || expires == null || expires < System.currentTimeMillis()) {
            return Reply.page(Pages.page("Couldn't sign in", "<p>That sign in didn't go through. <a href=\"login\">Try again</a>.</p>"));
        }
        try {
            String accessToken = WebLink.exchange(code);
            JsonObject user = WebLink.get("/users/@me", "Bearer " + accessToken);
            String id = user.get("id").getAsString();
            String uuid = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                Object linked = SkriptBridge.get("discord linked uuid." + id);
                return linked == null ? null : linked.toString();
            }).get(5, TimeUnit.SECONDS);
            if (uuid == null) {
                return Reply.page(Pages.page("No account linked",
                        "<p>Your Discord <b>" + Pages.esc(WebLink.displayName(user)) + "</b> isn't linked to a Minecraft account yet.</p>"
                                + "<p>Join the server and run <code>/link</code>, then sign in here.</p><a class=\"button\" href=\"./\">Back to the site</a>"));
            }
            return Reply.redirect("/account", start(UUID.fromString(uuid), user));
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Website sign in failed", exception);
            return Reply.page(Pages.page("Couldn't sign in", "<p>Something went wrong talking to Discord. <a href=\"login\">Try again</a>.</p>"));
        }
    }

    // ---------- api ----------

    /** /api/me: who's signed in, for the corner of every page. */
    static byte[] me(String cookieHeader) throws Exception {
        JsonObject json = new JsonObject();
        json.addProperty("enabled", WebLink.configured());
        Session session = current(cookieHeader);
        if (session != null) {
            OfflinePlayer player = Bukkit.getOfflinePlayer(session.player());
            json.addProperty("name", player.getName());
            json.addProperty("uuid", session.player().toString());
            JsonObject discord = new JsonObject();
            discord.addProperty("id", session.discordId());
            discord.addProperty("name", session.discordName());
            if (session.discordAvatar() != null) {
                discord.addProperty("avatar", "https://cdn.discordapp.com/avatars/" + session.discordId() + "/" + session.discordAvatar() + ".png?size=64");
            }
            json.add("discord", discord);
            // only decides which buttons they see: whatever those do checks again
            json.addProperty("admin", admin(session));
            // the running giveaways they're in, for the enter/leave buttons
            json.add("giveaways", Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                com.google.gson.JsonArray entered = new com.google.gson.JsonArray();
                for (String id : SkriptBridge.list("giveaways active::*").keySet()) {
                    if (SkriptBridge.get("giveaways::" + id + "::entrants::" + session.player()) != null) entered.add(id);
                }
                return entered;
            }).get(5, TimeUnit.SECONDS));
        }
        return GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
    }

    /** Whether a signed in account is an admin right now. Waits for the main thread. */
    static boolean admin(Session session) throws Exception {
        return Bukkit.getScheduler().callSyncMethod(plugin, () -> WebData.admin(session.player())).get(5, TimeUnit.SECONDS);
    }

    /** POST /api/giveaway?id=..&action=enter|leave: null when they aren't signed in. */
    static byte[] giveaway(String cookieHeader, String id, String action) throws Exception {
        Session session = current(cookieHeader);
        if (session == null || id == null || !id.matches("[0-9]{1,9}")) return null;
        String function = "leave".equals(action) ? "giveawayLeave" : "giveawayEnterWeb";
        OfflinePlayer player = Bukkit.getOfflinePlayer(session.player());
        String result = Bukkit.getScheduler().callSyncMethod(plugin, () -> SkriptBridge.callText(function, id, player)).get(5, TimeUnit.SECONDS);
        JsonObject json = new JsonObject();
        json.addProperty("ok", "ok".equals(result));
        json.addProperty("message", result == null ? "Giveaways aren't loaded right now." : WebData.plain(result));
        return GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
    }

    /** POST /api/unlink: unlinks them (which also signs them out). */
    static boolean unlink(String cookieHeader) throws Exception {
        Session session = current(cookieHeader);
        if (session == null) return false;
        OfflinePlayer player = Bukkit.getOfflinePlayer(session.player());
        Bukkit.getScheduler().callSyncMethod(plugin, () -> SkriptBridge.callValue("discordUnlinkWeb", player)).get(5, TimeUnit.SECONDS);
        SESSIONS.values().removeIf(other -> other.player().equals(session.player()));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, WebSession::save);
        return true;
    }
}
