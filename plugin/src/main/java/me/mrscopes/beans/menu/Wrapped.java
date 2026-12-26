package me.mrscopes.beans.menu;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.ArrayList;
import java.util.List;

/**
 * Text split into lines here instead of on the client, which can't be asked how many lines it made:
 * a menu has to know how tall a text is to place it. A line starting with "▸ " or "» " keeps what
 * wraps under its text, not under the arrow.
 */
record Wrapped(Component text, int rows, double width) {
    /** one letter, or a sprite */
    private record Glyph(int letter, Component sprite, Style style, double width) {}

    /** {@code width}: the most pixels a line can take (the default font's, before scaling) */
    static Wrapped of(List<Component> paragraphs, double width) {
        List<List<Glyph>> lines = new ArrayList<>();
        for (Component paragraph : paragraphs) {
            List<Glyph> glyphs = new ArrayList<>();
            flatten(paragraph, Style.empty(), glyphs);
            List<Glyph> part = new ArrayList<>();
            for (Glyph glyph : glyphs) {
                if (glyph.sprite == null && glyph.letter == '\n') {
                    wrap(part, width, lines);
                    part = new ArrayList<>();
                } else part.add(glyph);
            }
            wrap(part, width, lines);
        }
        var text = Component.text();
        double widest = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) text.append(Component.newline());
            widest = Math.max(widest, width(lines.get(i)));
            join(lines.get(i), text);
        }
        return new Wrapped(text.build(), lines.size(), widest);
    }

    private static void wrap(List<Glyph> glyphs, double width, List<List<Glyph>> lines) {
        List<Glyph> indent = new ArrayList<>();
        if (glyphs.size() > 2 && (glyphs.get(0).letter == '▸' || glyphs.get(0).letter == '»') && glyphs.get(1).letter == ' ') {
            for (int i = 0; i < Math.round((glyphs.get(0).width + 4) / 4); i++) indent.add(new Glyph(' ', null, Style.empty(), 4));
        }
        List<Glyph> line = new ArrayList<>();
        // the line has a word on it, not just the indent
        boolean started = false;
        int at = 0;
        while (at < glyphs.size()) {
            int end = at;
            while (end < glyphs.size() && glyphs.get(end).letter != ' ') end++;
            end = brackets(glyphs, at, end, width / 2);
            List<Glyph> word = glyphs.subList(at, end);
            if (started && width(line) + width(word) > width) {
                lines.add(line);
                line = new ArrayList<>(indent);
            }
            line.addAll(word);
            if (!word.isEmpty()) started = true;
            if (end < glyphs.size()) line.add(glyphs.get(end));
            at = end + 1;
        }
        lines.add(line);
    }

    /** where the word ends: one that opens a ( goes on to its ), so it isn't split over two lines (unless it's long) */
    private static int brackets(List<Glyph> glyphs, int at, int end, double most) {
        int depth = 0;
        for (int i = at; i < glyphs.size(); i++) {
            int letter = glyphs.get(i).letter;
            if (i >= end && depth <= 0 && letter == ' ') return i;
            if (letter == '(') depth++;
            if (letter == ')') depth--;
            if (i >= end && width(glyphs.subList(at, i + 1)) > most) return end;
        }
        return depth <= 0 ? glyphs.size() : end;
    }

    private static double width(List<Glyph> glyphs) {
        double width = 0;
        for (Glyph glyph : glyphs) width += glyph.width;
        return width;
    }

    /** letters of the same style go back together */
    private static void join(List<Glyph> glyphs, TextComponent.Builder into) {
        StringBuilder run = new StringBuilder();
        Style style = null;
        for (Glyph glyph : glyphs) {
            if (style != null && (glyph.sprite != null || !glyph.style.equals(style))) {
                into.append(Component.text(run.toString(), style));
                run.setLength(0);
                style = null;
            }
            if (glyph.sprite != null) into.append(glyph.sprite);
            else {
                style = glyph.style;
                run.appendCodePoint(glyph.letter);
            }
        }
        if (style != null) into.append(Component.text(run.toString(), style));
    }

    private static void flatten(Component component, Style parent, List<Glyph> into) {
        Style style = component.style().merge(parent, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (component instanceof TextComponent text) {
            boolean bold = style.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
            text.content().codePoints().forEach(letter -> into.add(new Glyph(letter, null, style, letter(letter) + (bold ? 1 : 0))));
        } else {
            into.add(new Glyph(0, component.children(List.of()).style(style), style, 8));
        }
        for (Component child : component.children()) flatten(child, style, into);
    }

    /** a letter's width in the default font, the gap after it included */
    private static int letter(int letter) {
        return switch (letter) {
            case '!', '\'', ',', '.', ':', ';', 'i', '|', '·' -> 2;
            case '`', 'l' -> 3;
            case ' ', '"', '(', ')', 'I', '[', ']', 't', '{', '}' -> 4;
            case '*', '<', '>', 'f', 'k' -> 5;
            case '@', '~', '»', '«' -> 7;
            default -> letter < 0x250 ? 6 : 8;
        };
    }
}
