package me.mrscopes.beans.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Link previews (discord etc. don't run js, so the tags go in the html we send). */
final class Embeds {

    private Embeds() {}

    private static final Map<String, String> RARITY_COLORS = Map.of("common", "#9aa4b2", "legendary", "#ffb347", "ultimate", "#ff5a5a");
    private static final Pattern TOKEN = Pattern.compile("\\{([a-z0-9_]+)(?::(\\d+))?}");

    /** The head tags for a page, or the site's default ones. */
    static String meta(JavaPlugin plugin, String path, byte[] data) {
        String base = plugin.getConfig().getString("website.public-url", "/");
        if (!base.endsWith("/")) base += "/";
        String[] parts = path.replaceAll("^/+|/+$", "").split("/");
        try {
            if (parts.length == 2 && parts[0].equals("player")) {
                String tags = player(base, java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                if (tags != null) return tags;
            }
            if (parts.length == 2 && parts[0].equals("enchantments") && data != null) {
                String tags = enchantment(base, parts[1], data);
                if (tags != null) return tags;
            }
        } catch (Exception ignored) {
            // a preview isn't worth failing the page over
        }
        String title = switch (parts[0]) {
            case "enchantments" -> "Enchantments";
            case "leaderboards" -> "Leaderboards";
            case "giveaways" -> "Giveaways";
            case "changelog" -> "Changelog";
            default -> null;
        };
        String address = plugin.getConfig().getString("website.server-address", "");
        return tags(title == null ? "beans" : title + " · beans",
                "Mine, fight and level up with 100+ custom enchants." + (address.isEmpty() ? "" : " Play at " + address),
                base + path.replaceAll("^/+", ""), null, "#b66bff");
    }

    private static String player(String base, String name) throws Exception {
        byte[] body = WebData.player(name, null);
        if (body == null) return null;
        JsonObject p = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject stats = p.getAsJsonObject("stats");
        String real = p.get("name").getAsString();

        // short lines, nothing that's zero
        List<String> top = new ArrayList<>();
        String rank = p.get("rank").getAsString();
        if (!rank.equals("default")) top.add(cap(rank));
        top.add("Level " + p.get("level").getAsInt());
        if (p.has("clan")) top.add("Clan " + p.get("clan").getAsString());
        top.add(p.get("online").getAsBoolean() ? "Playing now" : "Last seen " + ago(p.get("lastSeen").getAsLong()));

        double kills = stats.get("kills").getAsDouble(), deaths = stats.get("deaths").getAsDouble();
        List<String> numbers = new ArrayList<>();
        if (stats.get("money").getAsDouble() > 0) numbers.add("$" + compact(stats.get("money").getAsDouble()));
        if (stats.get("blocks").getAsDouble() > 0) numbers.add(compact(stats.get("blocks").getAsDouble()) + " blocks");
        if (kills > 0) numbers.add(compact(kills) + " kills · " + String.format("%.2f", deaths == 0 ? kills : kills / deaths) + " K/D");
        if (stats.get("trophies").getAsDouble() > 0) numbers.add(compact(stats.get("trophies").getAsDouble()) + " trophies");
        long minutes = stats.get("playtime").getAsLong();
        if (minutes > 0) numbers.add((minutes >= 60 ? minutes / 60 + "h" : minutes + "m") + " played");

        List<String> lines = new ArrayList<>();
        lines.add(String.join(" · ", top));
        if (!numbers.isEmpty()) lines.add(String.join(" · ", numbers));
        // their top-10 spots, best first
        List<JsonObject> boards = new ArrayList<>();
        for (JsonElement element : p.getAsJsonArray("leaderboards"))
            if (element.getAsJsonObject().get("rank").getAsInt() <= 10) boards.add(element.getAsJsonObject());
        boards.sort(java.util.Comparator.comparingInt(board -> board.get("rank").getAsInt()));
        if (!boards.isEmpty()) {
            List<String> spots = new ArrayList<>();
            for (JsonObject board : boards.subList(0, Math.min(3, boards.size())))
                spots.add("#" + board.get("rank").getAsInt() + " " + board.get("title").getAsString().replaceFirst("^Top ", ""));
            lines.add("🏆 " + String.join(" · ", spots));
        }
        if (!p.getAsJsonArray("ultimates").isEmpty()) {
            List<String> ults = new ArrayList<>();
            for (JsonElement u : p.getAsJsonArray("ultimates")) ults.add(cap(u.getAsString()));
            lines.add("✦ Wields " + String.join(", ", ults));
        }
        return tags(real, String.join("\n", lines), base + "player/" + real,
                "https://mc-heads.net/head/" + real + "/128", RANK_COLORS.getOrDefault(rank, "#b66bff"));
    }

    private static final Map<String, String> RANK_COLORS = Map.of("supporter", "#55FFFF", "elite", "#FFC83D", "mythic", "#B26BFF",
            "mod", "#FFD23F", "sr-mod", "#FF8C2B", "admin", "#FF5555");

    private static String ago(long millis) {
        long minutes = (System.currentTimeMillis() - millis) / 60000;
        if (minutes < 60) return "just now";
        if (minutes < 60 * 24) return minutes / 60 + "h ago";
        long days = minutes / 60 / 24;
        return days == 1 ? "yesterday" : days + " days ago";
    }

    private static String enchantment(String base, String id, byte[] data) {
        JsonObject all = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject effects = all.getAsJsonObject("effects");
        for (JsonElement element : all.getAsJsonArray("enchantments")) {
            JsonObject e = element.getAsJsonObject();
            if (!e.get("enchantment").getAsString().equals(id)) continue;
            String rarity = e.has("rarity") ? e.get("rarity").getAsString() : "common";
            int max = e.get("max level").getAsInt();
            JsonObject top = null;
            for (JsonElement level : e.getAsJsonArray("levels"))
                if (top == null || level.getAsJsonObject().get("level").getAsInt() == max) top = level.getAsJsonObject();

            StringBuilder description = new StringBuilder();
            if (rarity.equals("ultimate"))
                description.append("Wielder: ").append(e.has("wielder") ? e.get("wielder").getAsString() : "unclaimed").append(" (1 of 1)\n\n");
            description.append(tokens(top.get("description").getAsString(), effects));
            List<String> facts = new ArrayList<>();
            facts.add("Max level " + roman(max));
            if (top.has("chance")) facts.add(trim(Math.min(top.get("chance").getAsDouble(), 1) * 100) + "% chance");
            if (top.has("cooldown")) facts.add(trim(top.get("cooldown").getAsDouble()) + "s cooldown");
            description.append("\n\n").append(String.join(" · ", facts));

            String color = e.has("color") && e.get("color").getAsString().matches("#[0-9a-fA-F]{6}")
                    ? e.get("color").getAsString() : RARITY_COLORS.getOrDefault(rarity, "#b66bff");
            String kind = (rarity.equals("common") ? "" : cap(rarity) + " ") + cap(e.get("type").getAsString()) + " enchantment";
            return tags(cap(id) + " · " + kind, description.toString(), base + "enchantments/" + id, null, color);
        }
        return null;
    }

    // {strength:2} -> Strength II, {heart} -> ❤
    private static String tokens(String text, JsonObject effects) {
        Matcher matcher = TOKEN.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            String label = name.equals("heart") ? "❤" : effects.has(name) ? effects.getAsJsonObject(name).get("name").getAsString() : cap(name);
            if (matcher.group(2) != null) label += " " + roman(Integer.parseInt(matcher.group(2)));
            matcher.appendReplacement(out, Matcher.quoteReplacement(label));
        }
        return matcher.appendTail(out).toString();
    }

    private static String tags(String title, String description, String url, String image, String color) {
        StringBuilder out = new StringBuilder()
                .append("<meta property=\"og:site_name\" content=\"beans\">\n")
                .append("<meta property=\"og:title\" content=\"").append(Pages.esc(title)).append("\">\n")
                .append("<meta property=\"og:description\" content=\"").append(Pages.esc(description)).append("\">\n")
                .append("<meta name=\"description\" content=\"").append(Pages.esc(description)).append("\">\n")
                .append("<meta property=\"og:url\" content=\"").append(Pages.esc(url)).append("\">\n")
                .append("<meta name=\"theme-color\" content=\"").append(color).append("\">\n")
                .append("<meta name=\"twitter:card\" content=\"summary\">\n");
        if (image != null) out.append("<meta property=\"og:image\" content=\"").append(Pages.esc(image)).append("\">\n");
        return out.toString();
    }

    private static String cap(String id) {
        StringBuilder out = new StringBuilder();
        for (String word : id.split("[_ ]+")) {
            if (word.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    private static String compact(double n) {
        if (Math.abs(n) >= 1e9) return trim(n / 1e9) + "B";
        if (Math.abs(n) >= 1e6) return trim(n / 1e6) + "M";
        if (Math.abs(n) >= 1e4) return trim(n / 1e3) + "k";
        return String.format("%,d", (long) n);
    }

    private static String trim(double n) {
        return new java.math.BigDecimal(n).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static String roman(int n) {
        int[] values = {10, 9, 5, 4, 1};
        String[] letters = {"X", "IX", "V", "IV", "I"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) while (n >= values[i]) { out.append(letters[i]); n -= values[i]; }
        return out.toString();
    }
}
