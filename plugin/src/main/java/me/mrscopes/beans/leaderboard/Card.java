package me.mrscopes.beans.leaderboard;

import io.papermc.paper.adventure.PaperAdventure;
import org.bukkit.craftbukkit.entity.CraftTextDisplay;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * A board's hologram, a card of displays standing on its location. Every part has a fixed
 * billboard facing the location's yaw (0 faces south, -90 east), placed with its translation:
 * <ul>
 *   <li>frame: the entries again with invisible text and an accent background, stretched a little
 *       past the panel: a border that always fits the text</li>
 *   <li>panel: the entries on a dark background (text grows up from the location)</li>
 *   <li>tab: the title with rim lights, on its own framed strip above the panel</li>
 *   <li>icon: spins above the tab, with a particle ring</li>
 * </ul>
 * They aren't persistent, so they go with their chunk; {@link Leaderboards} builds them again when
 * it's loaded. Main thread only.
 */
final class Card {
    static final Color DARK = Color.fromARGB(250, 13, 15, 24);
    /** "", 5 rows, "": a line is about a quarter block tall. */
    static final int LINES = 7;
    static final float HEIGHT = LINES * 0.25f;

    final TextDisplay panel, frame, tab, tabFrame;
    final ItemDisplay icon;
    /** The text last put on the panel, so the same text is never sent again. */
    String text;
    /** The tab's three light patterns, parsed and converted once. */
    final net.minecraft.network.chat.Component[] tabs = new net.minecraft.network.chat.Component[3];
    int step;

    private Card(TextDisplay panel, TextDisplay frame, TextDisplay tab, TextDisplay tabFrame, ItemDisplay icon) {
        this.panel = panel;
        this.frame = frame;
        this.tab = tab;
        this.tabFrame = tabFrame;
        this.icon = icon;
    }

    static Card build(Board board) {
        Location location = board.location;
        World world = location.getWorld();
        Color accent = board.accent;

        // each frame is its panel stretched so about 0.05 of a block shows on every side (sideways
        // 3.5%, which is about that on a 3 block wide card), set 0.05 lower and a hair behind
        TextDisplay frame = spawnText(world, location, accent, new Vector3f(0, -0.05f, -0.012f),
                new Vector3f(1.035f, (HEIGHT + 0.1f) / HEIGHT, 1));
        TextDisplay panel = spawnText(world, location, DARK, new Vector3f(), new Vector3f(1, 1, 1));
        // the tab sits just above the frame; at scale 1.22 it's about 0.3 tall
        float tabY = HEIGHT + 0.14f;
        TextDisplay tabFrame = spawnText(world, location, accent, new Vector3f(0, tabY - 0.05f, -0.012f),
                new Vector3f(1.27f, 1.62f, 1));
        TextDisplay tab = spawnText(world, location, DARK, new Vector3f(0, tabY, 0), new Vector3f(1.22f, 1.22f, 1));
        frame.setTextOpacity((byte) 0);
        tabFrame.setTextOpacity((byte) 0);
        frame.setAlignment(TextDisplay.TextAlignment.LEFT);
        panel.setAlignment(TextDisplay.TextAlignment.LEFT);

        ItemStack item = board.icon != null ? board.icon.clone() : new ItemStack(Material.NETHER_STAR);
        ItemDisplay icon = world.spawn(location, ItemDisplay.class, display -> {
            display.setPersistent(false);
            display.setItemStack(item);
            // shields and tridents have an off-center hand model: show their inventory icon instead
            if (item.getType() == Material.SHIELD || item.getType() == Material.TRIDENT) {
                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GUI);
            }
            display.setBillboard(Display.Billboard.FIXED);
            display.setBrightness(new Display.Brightness(15, 15));
            display.setTransformation(transformation(new Vector3f(), new Vector3f(0.85f, 0.85f, 0.85f)));
            display.setTeleportDuration(10);
        });

        Card card = new Card(panel, frame, tab, tabFrame, icon);
        for (int step = 0; step < 3; step++) {
            card.tabs[step] = PaperAdventure.asVanilla(Leaderboards.parse(tabText(board, step)));
        }
        card.showTab(0);
        return card;
    }

    private static TextDisplay spawnText(World world, Location location, Color background, Vector3f translation, Vector3f scale) {
        return world.spawn(location, TextDisplay.class, display -> {
            display.setPersistent(false);
            style(display, background, translation, scale);
        });
    }

    /** The look every card part shares, the packet strips under the card too. */
    static void style(TextDisplay display, Color background, Vector3f translation, Vector3f scale) {
        display.setBillboard(Display.Billboard.FIXED);
        display.setBackgroundColor(background);
        display.setLineWidth(1000);
        display.setBrightness(new Display.Brightness(15, 15));
        display.setTransformation(transformation(translation, scale));
        display.setShadowed(true);
    }

    static Transformation transformation(Vector3f translation, Vector3f scale) {
        return new Transformation(translation, new AxisAngle4f(), scale, new AxisAngle4f());
    }

    /** The title between two rows of rim lights; {@code step} moves which lights are lit (a chase). */
    private static String tabText(Board board, int step) {
        String[] lights = new String[3];
        for (int i = 0; i < 3; i++) {
            lights[i] = (i + step) % 3 == 0 ? "<" + board.accentHex + ">●" : "&8●";
        }
        String left = lights[0] + " " + lights[1] + " " + lights[2];
        String right = lights[2] + " " + lights[1] + " " + lights[0];
        return "  " + left + "  <" + board.accentHex + "><bold>" + board.title + "</bold>  " + right + "  ";
    }

    private void showTab(int step) {
        net.minecraft.network.chat.Component text = tabs[step % 3];
        ((CraftTextDisplay) tab).getHandle().setText(text);
        ((CraftTextDisplay) tabFrame).getHandle().setText(text);
    }

    void setText(String text) {
        this.text = text;
        Leaderboards.setText(text, panel, frame);
    }

    boolean alive() {
        return panel.isValid() && frame.isValid() && tab.isValid() && tabFrame.isValid() && icon.isValid();
    }

    void remove() {
        for (Entity entity : new Entity[]{panel, frame, tab, tabFrame, icon}) {
            if (entity.isValid()) entity.remove();
        }
    }

    /** Twice a second: the icon turns, the tab lights chase, and a ring of the accent color circles the icon. */
    void animate(Board board) {
        step++;
        Location center = board.location.clone().add(0, HEIGHT + 0.95, 0);
        center.setYaw((step * 45) % 360);
        icon.teleport(center);
        showTab(step);

        World world = center.getWorld();
        Particle.DustOptions dust = new Particle.DustOptions(board.accent, 0.8f);
        for (int k = 0; k < 6; k++) {
            double angle = Math.toRadians(k * 60 + step * 20);
            world.spawnParticle(Particle.DUST, center.getX() + 0.6 * Math.cos(angle), center.getY(),
                    center.getZ() + 0.6 * Math.sin(angle), 1, 0, 0, 0, 0, dust);
        }
        if (step % 4 == 0) {
            world.spawnParticle(Particle.END_ROD, center, 2, 0.25, 0.25, 0.25, 0);
        }
    }
}
