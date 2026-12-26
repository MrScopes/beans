package me.mrscopes.beans.skript;

import ch.njol.skript.lang.function.Functions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextDecoration;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.bukkit.text.TextComponentParser;
import org.skriptlang.skript.common.function.DefaultFunction;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a patch written in discord (markdown) into Skript formatted text for changelog/changelog.sk. */
public final class ChangelogFunctions {

    private ChangelogFunctions() {}

    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^(\\s*)(\\d+)[.)]\\s+(.*)$");
    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.*)$");

    public static void register(SkriptAddon addon) {
        // a patch's title
        Functions.register(DefaultFunction.builder(addon, "changelogInline", String.class)
                .description("One line of discord markdown as formatted text.")
                .parameter("text", String.class)
                .build(arguments -> inline(arguments.get("text"))));

        // dialogs center every line: padding each to the widest one's width lines them up on the left
        Functions.register(DefaultFunction.builder(addon, "changelogAlign", String.class)
                .description("Pads each line of formatted text with spaces to the widest line, so a centered dialog shows it left aligned.")
                .parameter("text", String.class)
                .build(arguments -> align(arguments.get("text"))));

        Functions.register(DefaultFunction.builder(addon, "changelogWidth", Long.class)
                .description("The pixel width of the widest line of formatted text.")
                .parameter("text", String.class)
                .build(arguments -> {
                    long widest = 0;
                    for (String line : ((String) arguments.get("text")).split("\n", -1)) widest = Math.max(widest, width(line));
                    return widest;
                }));

        Functions.register(DefaultFunction.builder(addon, "changelogFormat", String.class)
                .description("A patch's text (discord markdown) as formatted text joined by new lines.")
                .parameter("content", String.class)
                .build(arguments -> format(arguments.get("content"))));
    }

    static String format(String content) {
        List<String> out = new ArrayList<>();
        // how far each open list level is indented (site.js does the same)
        java.util.ArrayDeque<Integer> levels = new java.util.ArrayDeque<>(List.of(0));
        for (String raw : content.split("\\R")) {
            String line = raw.stripTrailing();
            if (line.isBlank()) {
                levels = new java.util.ArrayDeque<>(List.of(0));
                // one blank line between groups, however many were typed
                if (!out.isEmpty() && !out.getLast().isEmpty()) out.add("");
                continue;
            }
            out.add(line(line, levels));
        }
        while (!out.isEmpty() && out.getLast().isEmpty()) out.removeLast();
        return String.join("\n", out);
    }

    private static String line(String line, java.util.ArrayDeque<Integer> levels) {
        Matcher matcher;
        if ((matcher = BULLET.matcher(line)).matches()) {
            int depth = depth(matcher.group(1), levels);
            if (depth > 0) return "   ".repeat(depth) + "&8◦ &7" + inline(matcher.group(2));
            return "&b• &f" + inline(matcher.group(2));
        }
        if ((matcher = NUMBERED.matcher(line)).matches()) {
            int depth = depth(matcher.group(1), levels);
            if (depth > 0) return "   ".repeat(depth) + "&8" + matcher.group(2) + ". &7" + inline(matcher.group(3));
            return "&b" + matcher.group(2) + ". &f" + inline(matcher.group(3));
        }
        // any other line ends the list
        levels.clear();
        levels.push(0);
        String trimmed = line.trim();
        if (trimmed.startsWith("-# ")) return "&8" + inline(trimmed.substring(3));
        if ((matcher = HEADING.matcher(trimmed)).matches()) {
            String color = switch (matcher.group(1).length()) {
                case 1 -> "&6&l";
                case 2 -> "&e&l";
                default -> "&e";
            };
            return color + inline(matcher.group(2));
        }
        if (trimmed.startsWith(">")) return "&8| &7" + inline(trimmed.replaceFirst("^>+\\s?", ""));
        return "&f" + inline(trimmed);
    }

    static String align(String text) {
        String[] lines = text.split("\n", -1);
        int[] widths = new int[lines.length];
        int widest = 0;
        for (int i = 0; i < lines.length; i++) widest = Math.max(widest, widths[i] = width(lines[i]));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            out.append(lines[i]).append(pad(widest - widths[i]));
        }
        return out.toString();
    }

    // spaces of exactly that many pixels: 4px plain ones and 5px bold ones (off by a pixel or two under 12)
    private static String pad(int pixels) {
        if (pixels <= 0) return "";
        for (int bold = 0; bold <= 3; bold++) {
            int rest = pixels - bold * 5;
            if (rest >= 0 && rest % 4 == 0) return "&r" + " ".repeat(rest / 4) + (bold > 0 ? "&l" + " ".repeat(bold) : "");
        }
        return "&r" + " ".repeat(Math.round(pixels / 4f));
    }

    static int width(String line) {
        return width(TextComponentParser.instance().parse(line), false);
    }

    private static int width(Component component, boolean bold) {
        TextDecoration.State state = component.style().decoration(TextDecoration.BOLD);
        if (state != TextDecoration.State.NOT_SET) bold = state == TextDecoration.State.TRUE;
        int width = 0;
        if (component instanceof TextComponent text) {
            String content = text.content();
            for (int i = 0; i < content.length(); ) {
                int code = content.codePointAt(i);
                width += advance(code) + (bold ? 1 : 0);
                i += Character.charCount(code);
            }
        }
        for (Component child : component.children()) width += width(child, bold);
        return width;
    }

    // the default font's advance (glyph plus its 1px gap)
    private static int advance(int code) {
        return switch (code) {
            case ' ', 'I', 't', '[', ']' -> 4;
            case '!', ',', '.', ':', ';', '|', 'i', '\'' -> 2;
            case 'l', '`' -> 3;
            case '"', '(', ')', '*', '<', '>', 'f', 'k', '{', '}' -> 5;
            case '@', '~' -> 7;
            case '•' -> 3;
            case '◦' -> 4;
            case '✧' -> 8;
            default -> 6;
        };
    }

    /** how deep a list item is: 2+ spaces (or a tab) further in than the last starts another level, like discord */
    private static int depth(String spaces, java.util.ArrayDeque<Integer> levels) {
        int indent = spaces.replace("\t", "    ").length();
        while (levels.size() > 1 && indent < levels.peek()) levels.pop();
        if (indent >= levels.peek() + 2) levels.push(indent);
        return levels.size() - 1;
    }

    // stand-ins for text that markdown shouldn't touch, swapped back at the end
    private static final char HOLD = '\uE000';

    static String inline(String text) {
        List<String> held = new ArrayList<>();

        // \* and friends are literal
        text = replace(text, Pattern.compile("\\\\([*_~`|<>\\\\\\[\\]()#-])"), m -> hold(held, escape(m.group(1))));
        // `code` and ```code``` keep what's in them
        text = replace(text, Pattern.compile("`{1,3}([^`]+)`{1,3}"), m -> hold(held, "<gray>" + escape(m.group(1)) + "</gray>"));
        // custom emoji show as :name:, timestamps as a date, mentions as plain text
        text = replace(text, Pattern.compile("<a?(:\\w+:)\\d+>"), m -> hold(held, m.group(1)));
        text = replace(text, Pattern.compile("<t:(\\d+)(?::\\w)?>"), m -> hold(held, date(Long.parseLong(m.group(1)))));
        text = replace(text, Pattern.compile("<(@[!&]?|#)\\d+>"), m -> hold(held, m.group(1).startsWith("#") ? "#channel" : "@someone"));
        // [text](url) and bare links click through
        text = replace(text, Pattern.compile("\\[([^\\]]+)]\\(<?(https?://[^)\\s>]+)>?\\)"), m -> hold(held, link(inline(m.group(1)), m.group(2))));
        text = replace(text, Pattern.compile("<?(https?://[^\\s<>]+)>?"), m -> hold(held, link(escape(m.group(1)), m.group(1))));
        // anything else that looks like a tag is just text (<3, a -> b)
        text = text.replace("<", "\\<");

        text = text.replaceAll("\\|\\|(.+?)\\|\\|", "<obfuscated>$1</obfuscated>");
        text = text.replaceAll("\\*\\*\\*(.+?)\\*\\*\\*", "<bold><italic>$1</italic></bold>");
        text = text.replaceAll("\\*\\*(.+?)\\*\\*", "<bold>$1</bold>");
        text = text.replaceAll("__(.+?)__", "<underlined>$1</underlined>");
        text = text.replaceAll("(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![\\w*])", "<italic>$1</italic>");
        text = text.replaceAll("(?<!\\w)_(?!\\s)(.+?)(?<!\\s)_(?!\\w)", "<italic>$1</italic>");
        text = text.replaceAll("~~(.+?)~~", "<strikethrough>$1</strikethrough>");

        for (int i = held.size() - 1; i >= 0; i--) text = text.replace(HOLD + String.valueOf(i) + HOLD, held.get(i));
        return text;
    }

    private static String hold(List<String> held, String text) {
        held.add(text);
        return HOLD + String.valueOf(held.size() - 1) + HOLD;
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("<", "\\<");
    }

    private static String link(String shown, String url) {
        String quoted = url.replace("'", "%27");
        return "<click:open_url:'" + quoted + "'><hover:show_text:'<gray>" + quoted + "'><aqua><underlined>" + shown + "</underlined></aqua></hover></click>";
    }

    private static String date(long seconds) {
        return DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(seconds));
    }

    private static String replace(String text, Pattern pattern, java.util.function.Function<Matcher, String> with) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) matcher.appendReplacement(out, Matcher.quoteReplacement(with.apply(matcher)));
        matcher.appendTail(out);
        return out.toString();
    }
}
