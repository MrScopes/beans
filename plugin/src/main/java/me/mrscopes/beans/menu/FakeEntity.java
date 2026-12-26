package me.mrscopes.beans.menu;

import io.papermc.paper.adventure.PaperAdventure;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftTextDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import net.minecraft.network.syncher.EntityDataAccessor;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.lang.reflect.Field;

/**
 * One entity that only exists as packets for one player (see {@link FakeScene}). It's an unspawned
 * Bukkit entity, so it's styled with the normal API; the scene sends whatever changed.
 * Main thread only.
 */
public final class FakeEntity {
    final Entity bukkit;
    final net.minecraft.world.entity.Entity handle;
    /** the client has it */
    boolean sent;
    /** its position changed since the last flush */
    boolean moved;
    /** rides the viewer (client side only) */
    boolean mounted;

    /** where it sits on its menu (menu coordinates), for the menus' own use */
    public double x, y;
    /** what it's scaled to when nothing (hover) is changing it */
    public float baseScale = 1;

    /**
     * where the client has it (or will): kept here, not on the entity, since moving a real entity
     * works out its hitbox and chunk every time (a click box follows the crosshair every tick)
     */
    double posX, posY, posZ;
    float yaw, pitch;

    private String lastText;

    /** what it wears on its head (armor stands), sent apart from its data */
    ItemStack helmet;
    boolean equipmentChanged;

    FakeEntity(Entity bukkit) {
        this.bukkit = bukkit;
        this.handle = ((CraftEntity) bukkit).getHandle();
        Location at = bukkit.getLocation();
        posX = at.getX();
        posY = at.getY();
        posZ = at.getZ();
        yaw = at.getYaw();
        pitch = at.getPitch();
    }

    public int id() {
        return handle.getId();
    }

    public Display display() {
        return (Display) bukkit;
    }

    public double posX() {
        return posX;
    }

    public double posY() {
        return posY;
    }

    public double posZ() {
        return posZ;
    }

    public Location location() {
        return new Location(bukkit.getWorld(), posX, posY, posZ, yaw, pitch);
    }

    /** moves it (sent with the next flush). Not moving at all sends nothing */
    public void moveTo(Location location) {
        double x = location.getX(), y = location.getY(), z = location.getZ();
        float newYaw = location.getYaw(), newPitch = location.getPitch();
        if (x == posX && y == posY && z == posZ && newYaw == yaw && newPitch == pitch) return;
        posX = x;
        posY = y;
        posZ = z;
        yaw = newYaw;
        pitch = newPitch;
        moved = true;
    }

    // ---------- text displays ----------

    /** Text the way a script writes it ("&e&lSPIN", "<gold>..."), lines split on \n. Unchanged text costs nothing. */
    public void text(String text) {
        if (text.equals(lastText)) return;
        lastText = text;
        ((CraftTextDisplay) bukkit).getHandle().setText(Texts.vanilla(text));
    }

    public void text(Component text) {
        lastText = null;
        ((CraftTextDisplay) bukkit).getHandle().setText(PaperAdventure.asVanilla(text));
    }

    public void background(Color color) {
        ((TextDisplay) bukkit).setBackgroundColor(color);
    }

    public void lineWidth(int width) {
        ((TextDisplay) bukkit).setLineWidth(width);
    }

    /** lines line up on their left edge (the box itself stays where it is) */
    public void alignLeft() {
        ((TextDisplay) bukkit).setAlignment(TextDisplay.TextAlignment.LEFT);
    }

    // ---------- item displays ----------

    public void item(ItemStack item) {
        ((ItemDisplay) bukkit).setItemStack(item);
    }

    public ItemStack item() {
        return ((ItemDisplay) bukkit).getItemStack();
    }

    // ---------- armor stands ----------

    public void helmet(ItemStack item) {
        helmet = item == null ? null : item.clone();
        equipmentChanged = true;
    }

    // ---------- block displays ----------

    public void block(org.bukkit.block.data.BlockData data) {
        ((org.bukkit.entity.BlockDisplay) bukkit).setBlock(data);
    }

    // ---------- interactions ----------

    public void size(float width, float height) {
        ((Interaction) bukkit).setInteractionWidth(width);
        ((Interaction) bukkit).setInteractionHeight(height);
    }

    // ---------- displays ----------

    /*
     * The parts of a display's transformation, written straight into its data. Going through
     * Bukkit's get/setTransformation builds and takes apart a matrix every time, which was most of
     * what a spinning wheel cost. Setting the same value again sends nothing.
     */
    private static final EntityDataAccessor<Vector3fc> TRANSLATION = accessor("DATA_TRANSLATION_ID");
    private static final EntityDataAccessor<Vector3fc> SCALE = accessor("DATA_SCALE_ID");
    private static final EntityDataAccessor<Quaternionfc> LEFT_ROTATION = accessor("DATA_LEFT_ROTATION_ID");

    @SuppressWarnings("unchecked")
    private static <T> EntityDataAccessor<T> accessor(String name) {
        try {
            Field field = net.minecraft.world.entity.Display.class.getDeclaredField(name);
            field.setAccessible(true);
            return (EntityDataAccessor<T>) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Display." + name + " is gone (did the server update?)", e);
        }
    }

    public void scale(float x, float y, float z) {
        handle.getEntityData().set(SCALE, new Vector3f(x, y, z));
    }

    public void scale(float scale) {
        scale(scale, scale, scale);
    }

    public void translation(float x, float y, float z) {
        handle.getEntityData().set(TRANSLATION, new Vector3f(x, y, z));
    }

    public void rotation(Quaternionf left) {
        handle.getEntityData().set(LEFT_ROTATION, new Quaternionf(left));
    }

    /** the next transformation change glides over {@code ticks}, starting now */
    public void glide(int ticks) {
        display().setInterpolationDuration(ticks);
        display().setInterpolationDelay(0);
    }
}
