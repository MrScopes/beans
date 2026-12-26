package me.mrscopes.beans.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The enchantment viewer, served from the server itself (it used to be a GitHub Pages export).
 * The page is in resources/web; api/data is built from the scripts' own enchantmentsJson() and
 * effectsJson(), so wielders and stats are whatever the server has right now. Sprites come out
 * of a Minecraft client jar, downloaded once into plugins/beans/web.
 */
public final class Website {

    private Website() {}

    // icons the page uses besides the ones in effects
    private static final Map<String, String> UI_SPRITES = Map.of(
            "pickaxe", "items:item/diamond_pickaxe",
            "sword", "items:item/diamond_sword",
            "armor", "items:item/diamond_chestplate",
            "bow", "items:item/bow",
            "chance", "items:item/enchanted_book",
            "cooldown", "items:item/clock_00",
            "threshold", "items:item/bow_pulling_2");
    // site.js pages, all served the same index.html
    private static final java.util.regex.Pattern ROUTES = java.util.regex.Pattern.compile("/(enchantments(/[a-z0-9_]+)?|leaderboards|giveaways|changelog(/new|/edit/[0-9]{1,9})?|account|player/[^/]+)/?");
    // the biggest body the site takes (a patch, about 4,000 letters of it text)
    private static final int MOST_BODY = 64 * 1024;
    private static final Map<String, String> PAGES = Map.of(
            "/", "index.html", "/index.html", "index.html", "/style.css", "style.css", "/app.js", "app.js", "/site.js", "site.js");
    private static final Pattern TOKEN = Pattern.compile("\\{([a-z0-9_]+)(?::\\d+)?}");
    private static final String TEXTURES = "assets/minecraft/textures/";

    private static JavaPlugin plugin;
    private static HttpServer server;
    private static ExecutorService requests;
    // one thread builds the data, so two visitors don't both run the scripts
    private static ExecutorService builder;
    private static long refreshMillis;
    private static byte[] originSecret = new byte[0];

    private static volatile byte[] data;
    private static volatile long builtAt;
    private static volatile CompletableFuture<byte[]> building;

    private static volatile ZipFile textures;
    private static final Map<String, String> spritePaths = new ConcurrentHashMap<>();

    public static void enable(JavaPlugin owner) {
        plugin = owner;
        FileConfiguration config = owner.getConfig();
        config.addDefault("website.enabled", true);
        config.addDefault("website.port", 8080);
        config.addDefault("website.bind", "0.0.0.0");
        config.addDefault("website.refresh-seconds", 15);
        config.addDefault("website.client-jar", "");
        // the address players are sent to (the /enchantments link)
        config.addDefault("website.public-url", "http://localhost:8080/");
        // when set, only requests carrying it in X-Beans-Origin (added by cloudflare) get through
        config.addDefault("website.origin-secret", "");
        // shown on the home page
        config.addDefault("website.server-address", "beans.minehut.gg");
        config.addDefault("website.discord-invite", "https://discord.gg/wjQz6ea6JV");
        // discord linking (/link): the app's oauth2 client, and its redirect (https://.../redirect)
        config.addDefault("website.discord.client-id", "");
        config.addDefault("website.discord.client-secret", "");
        config.addDefault("website.discord.redirect-uri", "");
        config.addDefault("website.discord.guild-id", "538205671712358450");
        config.addDefault("website.discord.bot-name", "beans");
        config.options().copyDefaults(true);
        owner.saveConfig();
        if (!config.getBoolean("website.enabled")) return;

        refreshMillis = Math.max(1, config.getInt("website.refresh-seconds")) * 1000L;
        originSecret = config.getString("website.origin-secret", "").getBytes(StandardCharsets.UTF_8);
        int port = config.getInt("website.port");
        String bind = config.getString("website.bind", "0.0.0.0");
        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        } catch (IOException exception) {
            owner.getLogger().log(Level.WARNING, "Website couldn't use port " + port + " (set website.port in config.yml)", exception);
            return;
        }
        requests = Executors.newFixedThreadPool(4, daemon("beans-web"));
        builder = Executors.newSingleThreadExecutor(daemon("beans-web-data"));
        server.setExecutor(requests);
        server.createContext("/", Website::handle);
        server.start();
        WebData.enable(owner);
        WebSession.enable(owner);
        WebLink.enable(owner);
        owner.getLogger().info("Website on port " + port);

        String jar = config.getString("website.client-jar", "");
        builder.submit(() -> openTextures(jar));
    }

    // websiteUrl(): where the site is for players, from website.public-url
    public static void registerFunctions(org.skriptlang.skript.addon.SkriptAddon addon) {
        ch.njol.skript.lang.function.Functions.register(org.skriptlang.skript.common.function.DefaultFunction.builder(addon, "websiteUrl", String.class)
                .description("The website's address for players (website.public-url in the beans config).")
                .build(arguments -> plugin == null ? null : plugin.getConfig().getString("website.public-url")));

        // websiteLinkUrl(player): their one-time link to connect Discord, or none when linking isn't set up
        ch.njol.skript.lang.function.Functions.register(org.skriptlang.skript.common.function.DefaultFunction.builder(addon, "websiteLinkUrl", String.class)
                .description("A one-time link (10 minutes) for the player to link their Discord on the website, or none when it isn't set up.")
                .parameter("player", org.bukkit.entity.Player.class)
                .build(arguments -> server == null || !WebLink.configured() ? null : WebLink.url(arguments.get("player"))));
    }

    public static void disable() {
        WebData.disable();
        if (server != null) server.stop(0);
        if (requests != null) requests.shutdownNow();
        if (builder != null) builder.shutdownNow();
        server = null;
        try {
            if (textures != null) textures.close();
        } catch (IOException ignored) {}
        textures = null;
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    // ---------- requests ----------

    private static void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (originSecret.length > 0) {
                String given = exchange.getRequestHeaders().getFirst("X-Beans-Origin");
                if (given == null || !MessageDigest.isEqual(originSecret, given.getBytes(StandardCharsets.UTF_8))) {
                    send(exchange, 403, "text/plain", "forbidden".getBytes());
                    return;
                }
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            boolean post = method.equals("POST") && (path.equals("/logout") || path.equals("/api/unlink") || path.equals("/api/giveaway") || path.equals("/api/patch"));
            if (!post && !method.equals("GET") && !method.equals("HEAD")) {
                send(exchange, 405, "text/plain", "method not allowed".getBytes());
                return;
            }
            String cookies = exchange.getRequestHeaders().getFirst("Cookie");
            Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
            if (path.equals("/api/status")) {
                byte[] body = WebData.status();
                if (body == null) send(exchange, 503, "text/plain", "starting up".getBytes());
                else send(exchange, 200, "application/json; charset=utf-8", body);
            } else if (path.equals("/api/player")) {
                byte[] body = WebData.player(query.get("name"), cookies);
                if (body == null) send(exchange, 404, "application/json", "{}".getBytes());
                else send(exchange, 200, "application/json; charset=utf-8", body);
            } else if (path.equals("/api/search")) {
                send(exchange, 200, "application/json; charset=utf-8", WebData.search(query.get("q")));
            } else if (path.equals("/link")) {
                send(exchange, 200, "text/html; charset=utf-8", WebLink.linkPage(query.get("t")).getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/redirect")) {
                reply(exchange, WebLink.redirect(query.get("code"), query.get("state"), query.get("error")));
            } else if (path.equals("/login")) {
                reply(exchange, WebSession.login());
            } else if (path.equals("/logout") && post) {
                WebSession.end(cookies);
                reply(exchange, WebSession.Reply.redirect("/", WebSession.cookie("", 0)));
            } else if (path.equals("/api/me")) {
                send(exchange, 200, "application/json; charset=utf-8", WebSession.me(cookies));
            } else if (path.equals("/api/giveaway") && post) {
                byte[] body = WebSession.giveaway(cookies, query.get("id"), query.get("action"));
                if (body == null) send(exchange, 401, "application/json", "{}".getBytes());
                else send(exchange, 200, "application/json; charset=utf-8", body);
            } else if (path.equals("/api/patch") && post) {
                patch(exchange, cookies);
            } else if (path.equals("/api/unlink") && post) {
                boolean done = WebSession.unlink(cookies);
                send(exchange, done ? 200 : 401, "application/json", (done ? "{\"ok\":true}" : "{}").getBytes());
            } else if (path.equals("/api/data")) {
                byte[] body = data();
                if (body == null) send(exchange, 503, "text/plain", "the scripts aren't loaded yet".getBytes());
                else send(exchange, 200, "application/json; charset=utf-8", body);
            } else if (path.startsWith("/sprites/")) {
                sprite(exchange, path.substring("/sprites/".length()));
            } else if (PAGES.containsKey(path) || ROUTES.matcher(path).matches()) {
                String file = PAGES.getOrDefault(path, "index.html");
                try (InputStream in = Website.class.getResourceAsStream("/web/" + file)) {
                    if (in == null) send(exchange, 404, "text/plain", "not found".getBytes());
                    else if (file.equals("index.html")) send(exchange, 200, type(file), page(path, new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                    else send(exchange, 200, type(file), in.readAllBytes());
                }
            } else {
                send(exchange, 404, "text/plain", "not found".getBytes());
            }
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "Website request failed", throwable);
        }
    }

    // releasing or editing a patch: admins only, checked before anything they sent is read
    private static void patch(HttpExchange exchange, String cookies) throws Exception {
        // another site can't send json here without asking first (which is never answered), so it can't use their sign in
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase().startsWith("application/json")) {
            send(exchange, 415, "application/json", "{}".getBytes());
            return;
        }
        WebSession.Session session = WebSession.current(cookies);
        if (session == null || !WebSession.admin(session)) {
            send(exchange, session == null ? 401 : 403, "application/json", "{}".getBytes());
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MOST_BODY + 1);
        if (body.length > MOST_BODY) {
            send(exchange, 413, "application/json", "{}".getBytes());
            return;
        }
        send(exchange, 200, "application/json; charset=utf-8", WebData.releasePatch(session.player(), body));
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new java.util.HashMap<>();
        if (raw == null) return out;
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) continue;
            out.put(java.net.URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    // cloudflare caches css/js for hours, so new builds get new urls
    private static final Map<String, String> VERSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    static String version(String file) {
        return VERSIONS.computeIfAbsent(file, name -> {
            try (InputStream in = Website.class.getResourceAsStream("/web/" + name)) {
                return in == null ? "0" : Integer.toHexString(java.util.Arrays.hashCode(in.readAllBytes()));
            } catch (IOException exception) {
                return "0";
            }
        });
    }

    // the shell page, with this url's link preview in it
    private static byte[] page(String path, String html) {
        byte[] current = data;
        if (path.startsWith("/enchantments/") && current == null) {
            try { current = data(); } catch (Exception ignored) {}
        }
        String meta = Embeds.meta(plugin, path, current);
        Matcher title = Pattern.compile("og:title\" content=\"([^\"]*)\"").matcher(meta);
        if (title.find()) html = html.replace("<title>beans</title>", "<title>" + title.group(1) + "</title>");
        return versioned(html).replace("<base href=\"/\">", "<base href=\"/\">\n" + meta).getBytes(StandardCharsets.UTF_8);
    }

    static String versioned(String html) {
        for (String file : new String[]{"style.css", "app.js", "site.js"})
            html = html.replace("\"" + file + "\"", "\"" + file + "?v=" + version(file) + "\"");
        return html;
    }

    private static String type(String file) {
        if (file.endsWith(".html")) return "text/html; charset=utf-8";
        if (file.endsWith(".css")) return "text/css; charset=utf-8";
        if (file.endsWith(".js")) return "text/javascript; charset=utf-8";
        return "application/octet-stream";
    }

    private static void reply(HttpExchange exchange, WebSession.Reply reply) throws IOException {
        if (reply.cookie() != null) exchange.getResponseHeaders().add("Set-Cookie", reply.cookie());
        if (reply.location() != null) exchange.getResponseHeaders().set("Location", reply.location());
        send(exchange, reply.status(), "text/html; charset=utf-8", reply.html().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", type.startsWith("image/") ? "public, max-age=86400" : "no-cache");
        boolean head = exchange.getRequestMethod().equals("HEAD");
        exchange.sendResponseHeaders(status, head ? -1 : body.length);
        if (head) return;
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    // only pngs out of the jar's textures folder: the path is looked up in the zip, never on disk
    private static void sprite(HttpExchange exchange, String path) throws IOException {
        ZipFile zip = textures;
        ZipEntry entry = zip == null || !path.endsWith(".png") || path.contains("..") ? null : zip.getEntry(TEXTURES + path);
        if (entry == null) {
            send(exchange, 404, "text/plain", "not found".getBytes());
            return;
        }
        try (InputStream in = zip.getInputStream(entry)) {
            send(exchange, 200, "image/png", in.readAllBytes());
        }
    }

    // ---------- data ----------

    /** The latest data; rebuilt in the background once it's older than refresh-seconds. */
    private static byte[] data() throws Exception {
        byte[] current = data;
        if (current == null) return rebuild().get(30, TimeUnit.SECONDS);
        if (System.currentTimeMillis() - builtAt > refreshMillis) rebuild();
        return current;
    }

    private static synchronized CompletableFuture<byte[]> rebuild() {
        if (building != null && !building.isDone()) return building;
        building = CompletableFuture.supplyAsync(() -> {
            byte[] built = build();
            if (built != null) {
                data = built;
                builtAt = System.currentTimeMillis();
            }
            return built != null ? built : data;
        }, builder);
        return building;
    }

    // the scripts' own export (it used to be written to json for github pages), off the main thread
    private static byte[] build() {
        if (!SkriptBridge.has("enchantmentsJson") || !SkriptBridge.has("effectsJson")) return null;
        Object enchantments = unwrap(SkriptBridge.callValue("enchantmentsJson"));
        Object effectsValue = unwrap(SkriptBridge.callValue("effectsJson"));
        if (!(enchantments instanceof JsonArray list) || !(effectsValue instanceof JsonObject effects)) {
            plugin.getLogger().warning("Website: enchantmentsJson()/effectsJson() gave "
                    + (enchantments == null ? "nothing" : enchantments.getClass().getName()) + " and "
                    + (effectsValue == null ? "nothing" : effectsValue.getClass().getName()));
            return null;
        }

        // a {token} effects.sk doesn't define: a vanilla effect icon
        for (JsonElement element : list) {
            JsonObject enchantment = element.getAsJsonObject();
            List<JsonElement> levels = new ArrayList<>();
            enchantment.getAsJsonArray("levels").forEach(levels::add);
            if (enchantment.has("ascended")) levels.add(enchantment.get("ascended"));
            for (JsonElement level : levels) {
                Matcher matcher = TOKEN.matcher(level.getAsJsonObject().get("description").getAsString());
                while (matcher.find()) {
                    String name = matcher.group(1);
                    if (effects.has(name)) continue;
                    JsonObject guess = new JsonObject();
                    guess.addProperty("type", "effect");
                    guess.addProperty("name", titleCase(name));
                    JsonArray sprites = new JsonArray();
                    sprites.add("gui:mob_effect/" + name);
                    guess.add("sprites", sprites);
                    effects.add(name, guess);
                }
            }
        }

        Set<String> wanted = new LinkedHashSet<>(UI_SPRITES.values());
        for (Map.Entry<String, JsonElement> effect : effects.entrySet()) {
            JsonElement sprites = effect.getValue().getAsJsonObject().get("sprites");
            if (sprites != null) sprites.getAsJsonArray().forEach(sprite -> wanted.add(sprite.getAsString()));
        }
        JsonObject sprites = new JsonObject();
        for (String sprite : wanted) {
            String path = spritePath(sprite);
            if (path != null) sprites.addProperty(sprite, "sprites/" + path);
        }

        JsonObject root = new JsonObject();
        root.add("enchantments", list);
        root.add("effects", effects);
        root.add("sprites", sprites);
        Gson gson = new GsonBuilder().disableHtmlEscaping().create();
        root.add("ui", gson.toJsonTree(UI_SPRITES));
        // the page redraws when this changes
        root.addProperty("hash", hash(gson.toJson(root)));
        root.addProperty("generated", Instant.now().toString());
        return gson.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    // skript-reflect hands java objects back in its ObjectWrapper
    private static Object unwrap(Object value) {
        if (value == null || !value.getClass().getName().endsWith("ObjectWrapper")) return value;
        try {
            return value.getClass().getMethod("get").invoke(value);
        } catch (ReflectiveOperationException exception) {
            return value;
        }
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (Exception exception) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private static String titleCase(String id) {
        StringBuilder out = new StringBuilder();
        for (String word : id.split("[_ ]+")) {
            if (word.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    // ---------- sprites ----------

    // where a sprite's texture may live, most likely first:
    // "gui:hud/heart/full" -> gui/sprites/hud/heart/full.png, "items:item/elytra" -> item/elytra.png
    private static String spritePath(String sprite) {
        ZipFile zip = textures;
        if (zip == null) return null;
        String cached = spritePaths.get(sprite);
        if (cached != null) return cached.isEmpty() ? null : cached;

        int colon = sprite.lastIndexOf(':');
        String atlas = colon < 0 ? "blocks" : sprite.substring(0, colon).replaceFirst("^minecraft:", "");
        String path = colon < 0 ? sprite : sprite.substring(colon + 1);
        Set<String> candidates = new LinkedHashSet<>();
        if (atlas.equals("gui")) candidates.add("gui/sprites/" + path + ".png");
        if (atlas.equals("particles")) candidates.add("particle/" + path + ".png");
        candidates.add(path + ".png");
        candidates.add("gui/sprites/" + path + ".png");
        candidates.add("gui/" + path + ".png");

        String found = null;
        for (String candidate : candidates) {
            if (zip.getEntry(TEXTURES + candidate) != null) {
                found = candidate;
                break;
            }
        }
        if (found == null) {
            // any texture with the same folder/name ending
            String tail = "/" + path + ".png";
            found = zip.stream()
                    .map(ZipEntry::getName)
                    .filter(name -> name.startsWith(TEXTURES) && ("/" + name).endsWith(tail))
                    .map(name -> name.substring(TEXTURES.length()))
                    .findFirst().orElse(null);
        }
        spritePaths.put(sprite, found == null ? "" : found);
        return found;
    }

    // the configured jar, else this version's client jar from Mojang (downloaded once)
    private static void openTextures(String configured) {
        try {
            Path jar;
            if (configured != null && !configured.isBlank()) {
                jar = Path.of(configured);
            } else {
                String version = Bukkit.getMinecraftVersion();
                jar = plugin.getDataFolder().toPath().resolve("web").resolve("client-" + version + ".jar");
                if (!Files.exists(jar)) download(version, jar);
            }
            textures = new ZipFile(jar.toFile());
            spritePaths.clear();
            // sprites only resolve once the jar's open
            rebuild();
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Website has no sprites (icons show as text): " + exception.getMessage());
        }
    }

    private static void download(String version, Path jar) throws Exception {
        plugin.getLogger().info("Website: downloading the " + version + " client jar for its sprites");
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        JsonObject manifest = json(client, "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        String versionUrl = null;
        for (JsonElement entry : manifest.getAsJsonArray("versions")) {
            if (entry.getAsJsonObject().get("id").getAsString().equals(version)) {
                versionUrl = entry.getAsJsonObject().get("url").getAsString();
                break;
            }
        }
        if (versionUrl == null) throw new IOException("Mojang doesn't list version " + version);
        String clientUrl = json(client, versionUrl).getAsJsonObject("downloads").getAsJsonObject("client").get("url").getAsString();
        Files.createDirectories(jar.getParent());
        Path part = jar.resolveSibling(jar.getFileName() + ".part");
        HttpResponse<Path> response = client.send(HttpRequest.newBuilder(URI.create(clientUrl)).build(), HttpResponse.BodyHandlers.ofFile(part));
        if (response.statusCode() != 200) throw new IOException("client jar download got " + response.statusCode());
        Files.move(part, jar, StandardCopyOption.REPLACE_EXISTING);
    }

    private static JsonObject json(HttpClient client, String url) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException(url + " got " + response.statusCode());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
