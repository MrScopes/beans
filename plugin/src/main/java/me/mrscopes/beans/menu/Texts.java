package me.mrscopes.beans.menu;

import io.papermc.paper.adventure.PaperAdventure;
import net.kyori.adventure.text.Component;
import org.skriptlang.skript.bukkit.text.TextComponentParser;

import java.util.LinkedHashMap;
import java.util.Map;

/** Script-style text ("&e&lSPIN", "<rainbow>...") to components, the way Skript's "formatted" does it. */
public final class Texts {
    private Texts() {}

    /** the menus redraw the same few strings over and over (lights, buttons): parse each once */
    private static final Map<String, net.minecraft.network.chat.Component> CACHE = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, net.minecraft.network.chat.Component> eldest) {
            return size() > 1024;
        }
    };

    public static Component parse(String text) {
        return TextComponentParser.instance().parse(text);
    }

    static net.minecraft.network.chat.Component vanilla(String text) {
        net.minecraft.network.chat.Component cached = CACHE.get(text);
        if (cached == null) {
            cached = PaperAdventure.asVanilla(parse(text));
            CACHE.put(text, cached);
        }
        return cached;
    }
}
