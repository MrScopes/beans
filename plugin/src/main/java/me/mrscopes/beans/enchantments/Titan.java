package me.mrscopes.beans.enchantments;

import me.mrscopes.beans.world.Bounds;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * A titan that rises behind someone with a bow, does something for a while and lets go. Its displays sit at the
 * shooter and turn with them, their transformations put them where they belong: following costs one teleport each.
 * Putting the bow away or dying ends it before it lets go.
 */
abstract class Titan implements Scenes.Scene {
    /** ticks between following the shooter, and how long it stays after letting go */
    private static final int FOLLOW = 2, AFTER = 14;

    final Player shooter;
    final long level;
    final int charge;
    /** how far in front of the shooter the body is (behind: less than 0) */
    final float back;
    /** turns with the way they face, and with where they aim */
    final List<BlockDisplay> body = new ArrayList<>(), held = new ArrayList<>();
    int age, released = -1;

    Titan(Player shooter, long level, int charge, float back) {
        this.shooter = shooter;
        this.level = level;
        this.charge = charge;
        this.back = back;
    }

    /** whether one is up for them already */
    static boolean busy(Player shooter) {
        for (Scenes.Scene each : Scenes.running()) if (each instanceof Titan titan && titan.shooter == shooter) return true;
        return false;
    }

    /** where what it holds is, looking the way they aim */
    abstract Location grip();

    /** every tick before it lets go. drawn: 0 to 1 */
    abstract void draw(float drawn);

    abstract void release();

    Location feet() {
        Location at = shooter.getLocation();
        at.setPitch(0);
        return at;
    }

    /** starts as nothing and grows into place */
    BlockDisplay part(List<BlockDisplay> group, Location at, Material material, Transformation shown, boolean light) {
        BlockDisplay made = Scenes.display(at, material, shown, light);
        Scenes.vanish(made, 0);
        made.setTeleportDuration(FOLLOW + 1);
        group.add(made);
        Scenes.later(() -> {
            if (made.isValid() && released < 0) Scenes.glide(made, shown, 8);
        }, 2);
        return made;
    }

    /** a box of the body. x: its left, z: from the middle of the body */
    void piece(Material material, float x, float y, float z, float wide, float high, float deep, float lean) {
        part(body, feet(), material, Scenes.box(new Vector3f(x, y, back + z), new Quaternionf().rotateZ(lean), new Vector3f(wide, high, deep)), true);
    }

    private boolean drawing() {
        return shooter.isOnline() && !shooter.isDead() && shooter.getWorld() == body.getFirst().getWorld()
                && shooter.getInventory().getItemInMainHand().getType() == Material.BOW && !Bounds.in(shooter.getLocation(), Bounds.SPAWN);
    }

    @Override
    public final boolean tick() {
        age++;
        if (released >= 0) {
            if (++released == AFTER - 9) for (BlockDisplay each : body) Scenes.vanish(each, 8);
            return released >= AFTER;
        }
        if (!drawing()) return true;
        if (age % FOLLOW == 0) {
            Location feet = feet(), grip = grip();
            for (BlockDisplay each : body) each.teleport(feet);
            for (BlockDisplay each : held) each.teleport(grip);
        }
        if (age % 10 == 1) shooter.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 15, 2, false, false, false));
        draw(Math.min(1, age / (float) charge));
        if (age >= charge) {
            released = 0;
            release();
        }
        return false;
    }

    @Override
    public void remove() {
        body.forEach(Entity::remove);
        held.forEach(Entity::remove);
    }
}
