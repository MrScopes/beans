package me.mrscopes.beans.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Linking a Minecraft account to Discord through the site. /link in game makes a one-time link
 * (websiteLinkUrl); the site sends them through Discord's login (identify + guilds.join), puts them
 * in the guild, and the scripts' discordLinkWeb does the rest (role, tag, reward).
 */
final class WebLink {

    private WebLink() {}

    private record Pending(UUID player, String name, long expires) {}

    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long LIFETIME = TimeUnit.MINUTES.toMillis(10);
    private static final String API = "https://discord.com/api/v10";
    private static final String AGENT = "DiscordBot (https://beans.mrscopes.us, 1)";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static JavaPlugin plugin;

    static void enable(JavaPlugin owner) {
        plugin = owner;
    }

    private static FileConfiguration config() {
        return plugin.getConfig();
    }

    static boolean configured() {
        return !config().getString("website.discord.client-id", "").isBlank()
                && !config().getString("website.discord.client-secret", "").isBlank();
    }

    /** A one-time link for this player, good for 10 minutes. Any thread. */
    static String url(Player player) {
        PENDING.values().removeIf(pending -> pending.expires() < System.currentTimeMillis() || pending.player().equals(player.getUniqueId()));
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        PENDING.put(token, new Pending(player.getUniqueId(), player.getName(), System.currentTimeMillis() + LIFETIME));
        String base = config().getString("website.public-url", "/");
        return (base.endsWith("/") ? base : base + "/") + "link?t=" + token;
    }

    private static Pending pending(String token) {
        Pending pending = token == null ? null : PENDING.get(token);
        if (pending == null || pending.expires() < System.currentTimeMillis()) return null;
        return pending;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // ---------- pages ----------

    /** /link?t=...: who's linking, and the button to Discord. */
    static String linkPage(String token) {
        if (!configured()) return Pages.page("Linking is off", "<p>Discord linking isn't set up on this server yet.</p>");
        Pending pending = pending(token);
        if (pending == null) {
            return Pages.page("Link expired", "<p>This link is used up or expired. Run <code>/link</code> in game for a new one.</p>");
        }
        String authorize = authorizeUrl("identify guilds.join", token);
        return Pages.page("Link your Discord",
                "<div class=\"link-who\"><img class=\"avatar\" src=\"https://mc-heads.net/avatar/" + pending.player() + "/64\" alt=\"\">"
                        + "<div><div class=\"muted\">Minecraft account</div><b>" + Pages.esc(pending.name()) + "</b></div></div>"
                        + "<p>Sign in with Discord to link it. You'll be added to our Discord server if you aren't in it yet.</p>"
                        + "<a class=\"button discord\" href=\"" + Pages.esc(authorize) + "\">Continue with Discord</a>"
                        + "<p class=\"muted small\">Not you? Close this page: the link only works once and runs out in 10 minutes.</p>");
    }

    static String authorizeUrl(String scope, String state) {
        return "https://discord.com/oauth2/authorize?response_type=code"
                + "&client_id=" + encode(config().getString("website.discord.client-id"))
                + "&redirect_uri=" + encode(config().getString("website.discord.redirect-uri"))
                + "&scope=" + encode(scope)
                + "&state=" + encode(state);
    }

    static String displayName(JsonObject user) {
        return user.has("global_name") && !user.get("global_name").isJsonNull()
                ? user.get("global_name").getAsString() : user.get("username").getAsString();
    }

    /** /redirect?code=...&state=...: Discord sends them back here, from a link or a sign in. */
    static WebSession.Reply redirect(String code, String state, String error) {
        if (state != null && state.startsWith(WebSession.LOGIN_PREFIX)) return WebSession.finish(code, state, error);
        var signedIn = new java.util.concurrent.atomic.AtomicReference<String>();
        String html = link(code, state, error, signedIn);
        return new WebSession.Reply(200, html, null, signedIn.get());
    }

    // linking signs them in too (signedIn gets the cookie)
    private static String link(String code, String state, String error, java.util.concurrent.atomic.AtomicReference<String> signedIn) {
        if (error != null) return Pages.page("Linking cancelled", "<p>Discord didn't link anything. Run <code>/link</code> in game to try again.</p>");
        Pending pending = pending(state);
        if (pending == null || code == null) {
            return Pages.page("Link expired", "<p>This link is used up or expired. Run <code>/link</code> in game for a new one.</p>");
        }
        PENDING.remove(state);
        try {
            String accessToken = exchange(code);
            JsonObject user = get("/users/@me", "Bearer " + accessToken);
            String id = user.get("id").getAsString();
            String username = displayName(user);
            joinGuild(id, accessToken);

            OfflinePlayer player = Bukkit.getOfflinePlayer(pending.player());
            String result = Bukkit.getScheduler().callSyncMethod(plugin,
                    () -> SkriptBridge.callText("discordLinkWeb", player, id, username)).get(10, TimeUnit.SECONDS);
            if (!"ok".equals(result)) return Pages.page("Couldn't link", "<p>" + Pages.esc(WebData.plain(result)) + "</p>");
            signedIn.set(WebSession.start(pending.player(), user));
            return Pages.page("Linked!",
                    "<div class=\"link-who\"><img class=\"avatar\" src=\"https://mc-heads.net/avatar/" + pending.player() + "/64\" alt=\"\">"
                            + "<div><b>" + Pages.esc(pending.name()) + "</b><div class=\"muted\">is linked to <b>" + Pages.esc(username) + "</b> on Discord</div></div></div>"
                            + "<p>You can close this page and head back in game.</p>"
                            + "<a class=\"button\" href=\"account\">Go to your account</a>");
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Discord link failed", exception);
            return Pages.page("Couldn't link", "<p>Something went wrong talking to Discord. Run <code>/link</code> in game to try again.</p>");
        }
    }

    // ---------- discord ----------

    static String exchange(String code) throws Exception {
        String form = "grant_type=authorization_code"
                + "&code=" + encode(code)
                + "&redirect_uri=" + encode(config().getString("website.discord.redirect-uri"))
                + "&client_id=" + encode(config().getString("website.discord.client-id"))
                + "&client_secret=" + encode(config().getString("website.discord.client-secret"));
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(API + "/oauth2/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException("token exchange got " + response.statusCode() + ": " + response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject().get("access_token").getAsString();
    }

    static JsonObject get(String path, String authorization) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(API + path))
                .header("Authorization", authorization)
                .header("User-Agent", AGENT).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException(path + " got " + response.statusCode());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    // puts them in the guild (nothing happens when they're already in it). needs the bot's token, from DiSky
    private static void joinGuild(String id, String accessToken) {
        String token = botToken();
        String guild = config().getString("website.discord.guild-id", "");
        if (token == null || guild.isBlank()) return;
        try {
            JsonObject body = new JsonObject();
            body.addProperty("access_token", accessToken);
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(API + "/guilds/" + guild + "/members/" + id))
                    .header("Authorization", token)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", AGENT)
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201 && response.statusCode() != 204) {
                plugin.getLogger().warning("Discord guild join got " + response.statusCode() + ": " + response.body());
            }
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Discord guild join failed", exception);
        }
    }

    // "Bot ..." from the bot DiSky logged in, without depending on DiSky's classes
    private static String botToken() {
        try {
            Plugin disky = Bukkit.getPluginManager().getPlugin("DiSky");
            if (disky == null) return null;
            ClassLoader loader = disky.getClass().getClassLoader();
            Object manager = Class.forName("net.itsthesky.disky.DiSky", true, loader).getMethod("getManager").invoke(null);
            Object bot = manager.getClass().getMethod("fromName", String.class).invoke(manager, config().getString("website.discord.bot-name", "beans"));
            if (bot == null) return null;
            Object jda = bot.getClass().getMethod("getInstance").invoke(bot);
            String token = (String) Class.forName("net.dv8tion.jda.api.JDA", true, loader).getMethod("getToken").invoke(jda);
            return token.startsWith("Bot ") ? token : "Bot " + token;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING, "Couldn't get the Discord bot's token from DiSky", exception);
            return null;
        }
    }
}
