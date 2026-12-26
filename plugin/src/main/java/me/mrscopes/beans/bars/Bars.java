package me.mrscopes.beans.bars;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import me.mrscopes.beans.enchantments.DataTags;
import me.mrscopes.beans.menu.Texts;
import me.mrscopes.beans.skript.SkriptBridge;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.skriptlang.skript.bukkit.text.TextComponentParser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The nametag, health bar, health number and effects bar over every living entity: text displays riding it.
 * In spawn there's only the nametag. Health is compared every tick, so however it changes the bar follows,
 * and nothing is sent while it stays the same.
 * <p>
 * The scripts (healthbar/healthbar.sk) decide where spawn is ({@code barInSpawn}) and what a player's nametag
 * says ({@code nametagText}). {@code {-no bar::%entity%}} keeps an entity from getting any. Main thread only.
 */
public final class Bars implements Listener {
    /** the health bar's length, in spaces */
    private static final int LENGTH = 50;
    private static final int EFFECTS_RATE = 10, NAMETAG_RATE = 1200;
    /** ticks a player's own bars stay away after they could last have been gliding */
    private static final int OWN_SETTLE = 10;
    /** entities a script reload goes over per tick */
    private static final int RESET_PER_TICK = 20;
    private static final String TAG = "bar";
    private static final Color CLEAR = Color.fromARGB(0, 0, 0, 0);

    private static final Map<UUID, Bar> BARS = new HashMap<>();
    private static final ArrayDeque<LivingEntity> RESET = new ArrayDeque<>();
    private static Plugin plugin;
    private static BukkitTask ticker;
    private static int age;

    private static final class Bar {
        final LivingEntity entity;
        TextDisplay nametag;
        /** all null in spawn */
        TextDisplay health, number, effects;

        /** what's on the bar, in half hearts. NaN: draw it */
        double shownHealth = Double.NaN, shownMax, shownAbsorption;
        /** what the next change is compared with for its flash, NaN: nothing yet */
        double flashFrom = Double.NaN;
        /** the bar without its flash, put up a tick after it */
        Component settled;
        int settleAt;

        String effectsText = "";
        /** when the effects bar is drawn next, -1: when something changes */
        int effectsAt = -1;

        /** whether a player is shown their own bars right now, and until when they aren't whatever the setting */
        boolean ownShown;
        int ownHiddenUntil;

        Bar(LivingEntity entity) {
            this.entity = entity;
        }

        List<TextDisplay> parts() {
            List<TextDisplay> parts = new ArrayList<>(4);
            parts.add(nametag);
            if (health != null) {
                parts.add(health);
                parts.add(number);
                parts.add(effects);
            }
            return parts;
        }
    }

    private Bars() {}

    public static void enable(Plugin owner) {
        plugin = owner;
        Bukkit.getPluginManager().registerEvents(new Bars(), owner);
        ticker = Bukkit.getScheduler().runTaskTimer(owner, Bars::tick, 1, 1);
    }

    public static void disable() {
        if (ticker != null) ticker.cancel();
        for (Bar bar : BARS.values()) bar.parts().forEach(Entity::remove);
        BARS.clear();
    }

    /** runs it now, or next tick if a script calls from another thread */
    public static void main(Runnable run) {
        if (Bukkit.isPrimaryThread()) run.run();
        else Bukkit.getScheduler().runTask(plugin, run);
    }

    // ---------- for scripts ----------

    /** (re)makes its bars, if it should have any */
    public static void create(Entity entity) {
        if (!(entity instanceof LivingEntity living) || entity instanceof ArmorStand) return;
        // a body lying on the ground (arise's corpse) has no bar. once raised it gets one
        if (entity.getScoreboardTags().contains("beans.corpse")) return;
        if (SkriptBridge.get("-no bar::" + SkriptBridge.key(entity)) != null) return;
        if (!living.isValid() || living.isDead()) return;
        remove(entity);

        Bar bar = new Bar(living);
        bar.nametag = part(living, 0.15, new Vector3f(0.75f, 0.75f, 0.75f));
        bar.nametag.setSeeThrough(true);
        BARS.put(entity.getUniqueId(), bar);
        nametag(bar);
        if (!inSpawn(bar)) addParts(bar);
        ownView(bar, true);
        visibility(bar);
    }

    public static void remove(Entity entity) {
        Bar bar = BARS.remove(entity.getUniqueId());
        if (bar == null) return;
        bar.parts().forEach(Entity::remove);
        Effects.barRemoved(entity);
    }

    /** whether its health bar is up (not in spawn, not vanished...) */
    public static boolean shown(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        return bar != null && bar.health != null;
    }

    /** draws the health bar and number next tick, changed or not */
    public static void redrawHealth(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar != null) bar.shownHealth = Double.NaN;
    }

    /** draws the effects bar next tick */
    public static void redrawEffects(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar != null) bar.effectsAt = age;
    }

    public static void redrawNametag(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar != null) nametag(bar);
    }

    /** they changed whether they see their own bars */
    public static void ownView(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar != null) ownView(bar, true);
    }

    /** it went in or out of spawn */
    public static void spawnChanged(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar == null) return;
        syncSpawn(bar);
        visibility(bar);
    }

    /** the scripts were (re)loaded: everything gets the bars it should have */
    public static void reset() {
        RESET.clear();
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity instanceof LivingEntity living) {
                    RESET.add(living);
                } else if (entity instanceof TextDisplay && DataTags.get(entity.getPersistentDataContainer(), TAG) != null) {
                    // left behind by something
                    Entity on = entity.getVehicle();
                    Bar bar = on == null ? null : BARS.get(on.getUniqueId());
                    if (bar == null || !bar.parts().contains(entity)) entity.remove();
                }
            }
        }
    }

    // ---------- the parts ----------

    private static TextDisplay part(LivingEntity entity, double height, Vector3f scale) {
        double raised = height + SkriptBridge.number(SkriptBridge.get("-bar height modifier::" + SkriptBridge.key(entity)), 0);
        TextDisplay part = entity.getWorld().spawn(spot(entity), TextDisplay.class, display -> {
            if (entity instanceof Player player) player.hideEntity(plugin, display);
            display.setPersistent(false);
            display.setBillboard(Display.Billboard.CENTER);
            display.setTransformation(new Transformation(new Vector3f(0, (float) raised, 0), new Quaternionf(), scale, new Quaternionf()));
            display.setLineWidth(400);
            display.setViewRange(0.5f);
            display.setShadowed(true);
            DataTags.set(display.getPersistentDataContainer(), TAG, true);
        });
        entity.addPassenger(part);
        return part;
    }

    /** where its passengers sit. they're made there, so they don't slide up from its feet */
    private static Location spot(LivingEntity entity) {
        return entity.getLocation().add(0, entity.getHeight(), 0);
    }

    private static void addParts(Bar bar) {
        if (bar.health != null) return;
        bar.health = part(bar.entity, 0.25, new Vector3f(0.35f, 1.25f, 0.35f));
        background(bar.health, false);
        bar.number = part(bar.entity, 0.45, new Vector3f(0.6f, 0.6f, 0.6f));
        bar.effects = part(bar.entity, 0.7, new Vector3f(0.5f, 0.5f, 0.5f));
        background(bar.effects, false);
        bar.shownHealth = Double.NaN;
        bar.flashFrom = Double.NaN;
        bar.settled = null;
        bar.effectsText = "";
        bar.effectsAt = age;
        ownView(bar, true);
        drawHealth(bar);
    }

    private static void removeParts(Bar bar) {
        if (bar.health == null) return;
        bar.health.remove();
        bar.number.remove();
        bar.effects.remove();
        bar.health = bar.number = bar.effects = null;
    }

    private static boolean inSpawn(Bar bar) {
        // the scripts are reloading: how it was. they go over every bar once they're back
        if (!SkriptBridge.has("barInSpawn")) return bar.health == null;
        return Boolean.TRUE.equals(SkriptBridge.callValue("barInSpawn", bar.entity));
    }

    private static boolean syncSpawn(Bar bar) {
        boolean inSpawn = inSpawn(bar);
        if (inSpawn == (bar.health == null)) return false;
        if (inSpawn) removeParts(bar);
        else addParts(bar);
        return true;
    }

    /** a teleport can drop them, and doesn't always count as going in or out of spawn */
    private static void teleported(Entity entity) {
        Bar bar = BARS.get(entity.getUniqueId());
        if (bar == null) return;
        for (TextDisplay part : bar.parts()) {
            if (!part.isValid() || !part.getWorld().equals(entity.getWorld())) {
                create(entity);
                return;
            }
        }
        if (syncSpawn(bar)) visibility(bar);
        for (TextDisplay part : bar.parts()) {
            if (entity.equals(part.getVehicle())) continue;
            // next to it first, so they don't fly over from where it was
            part.teleport(spot(bar.entity));
            entity.addPassenger(part);
        }
    }

    /**
     * You only see your own bars with "view own bars" on, and not around gliding: it pulls what rides you down into
     * your face. Your game starts a glide by itself and tells the server afterwards, so hiding them once it began is
     * too late by your ping. They go as soon as you could start one: in the air with an elytra on.
     */
    private static void ownView(Bar bar, boolean partsChanged) {
        if (!(bar.entity instanceof Player player)) return;
        if (lowPose(player) || couldGlide(player)) bar.ownHiddenUntil = age + OWN_SETTLE;
        boolean show = age >= bar.ownHiddenUntil && wantsOwnView(player);
        if (show == bar.ownShown && !partsChanged) return;
        bar.ownShown = show;
        for (TextDisplay part : bar.parts()) {
            if (show) player.showEntity(plugin, part);
            else player.hideEntity(plugin, part);
        }
    }

    private static boolean wantsOwnView(Player player) {
        Object setting = SkriptBridge.get("setting::" + player.getUniqueId() + "::view own bars");
        if (setting == null) setting = SkriptBridge.get("-setting::view own bars::default");
        return "enabled".equals(setting);
    }

    /** lying flat: gliding, swimming, crawling, a riptide spin */
    private static boolean lowPose(Player player) {
        return player.isGliding() || switch (player.getPose()) {
            case FALL_FLYING, SWIMMING, SPIN_ATTACK -> true;
            default -> false;
        };
    }

    private static boolean couldGlide(Player player) {
        if (((Entity) player).isOnGround() || player.isFlying() || player.isInsideVehicle() || player.isInWater()) return false;
        ItemStack chest = player.getInventory().getChestplate();
        return chest != null && chest.hasData(DataComponentTypes.GLIDER);
    }

    /** sneaking and invisibility hide it all. invisibility even in spawn (the afk pool is inside it) */
    private static void visibility(Bar bar) {
        boolean invisible = bar.entity.hasPotionEffect(PotionEffectType.INVISIBILITY);
        boolean shown = !invisible && (!bar.entity.isSneaking() || inSpawn(bar));
        for (TextDisplay part : bar.parts()) {
            part.setTextOpacity((byte) (shown ? 255 : 0));
            if (part == bar.nametag || part == bar.number) background(part, shown);
        }
    }

    private static void background(TextDisplay display, boolean shown) {
        display.setDefaultBackground(shown);
        if (!shown) display.setBackgroundColor(CLEAR);
    }

    private static void nametag(Bar bar) {
        if (bar.entity instanceof Player player) {
            if (!SkriptBridge.has("nametagText")) return;
            String text = SkriptBridge.callText("nametagText", player);
            bar.nametag.text(text.isEmpty() ? Component.text(player.getName(), NamedTextColor.GRAY)
                    : TextComponentParser.instance().parseSafe(text));
            return;
        }
        Component name = bar.entity.customName();
        bar.nametag.text(name != null ? name : Component.text(bar.entity.getName()));
    }

    // ---------- every tick ----------

    private static void tick() {
        age++;
        for (int i = 0; i < RESET_PER_TICK && !RESET.isEmpty(); i++) {
            LivingEntity entity = RESET.poll();
            if (!entity.isValid()) continue;
            Bar bar = BARS.get(entity.getUniqueId());
            if (bar == null) {
                create(entity);
            } else {
                nametag(bar);
                spawnChanged(entity);
                redrawEffects(entity);
            }
        }
        for (Bar bar : new ArrayList<>(BARS.values())) {
            ownView(bar, false);
            if (bar.entity instanceof Player && age % NAMETAG_RATE == 0) nametag(bar);
            if (bar.health == null || bar.entity.isDead()) continue;
            if (bar.settled != null && age >= bar.settleAt) {
                bar.health.text(bar.settled);
                bar.settled = null;
            }
            drawHealth(bar);
            if (bar.effectsAt >= 0 && age >= bar.effectsAt) drawEffects(bar);
        }
    }

    private static void drawEffects(Bar bar) {
        Effects.Drawn drawn = Effects.draw(bar.entity);
        bar.effectsAt = drawn.timed() ? age + EFFECTS_RATE : -1;
        if (drawn.text().equals(bar.effectsText)) return;
        bar.effectsText = drawn.text();
        bar.effects.text(drawn.text().isEmpty() ? Component.text(" ") : Texts.parse(drawn.text()));
    }

    private static void drawHealth(Bar bar) {
        AttributeInstance attribute = bar.entity.getAttribute(Attribute.MAX_HEALTH);
        double max = attribute == null ? 0 : attribute.getValue();
        double health = bar.entity.getHealth(), absorption = bar.entity.getAbsorptionAmount();
        if (max <= 0) return;
        if (health == bar.shownHealth && max == bar.shownMax && absorption == bar.shownAbsorption) return;
        bar.shownHealth = health;
        bar.shownMax = max;
        bar.shownAbsorption = absorption;

        // hearts, one decimal: 8.5/10, absorption tacked on in gold
        TextComponent.Builder number = Component.text()
                .append(Component.text(hearts(health), NamedTextColor.WHITE))
                .append(Component.text("/", NamedTextColor.DARK_GRAY))
                .append(Component.text(hearts(max), NamedTextColor.WHITE));
        if (absorption > 0) number.append(Component.text(" +" + hearts(absorption), NamedTextColor.GOLD));
        bar.number.text(number.build());

        double capacity = max + absorption;
        int green = Math.clamp(Math.round(health / capacity * LENGTH), 0, LENGTH);
        int gold = Math.clamp(Math.round(absorption / capacity * LENGTH), 0, LENGTH - green);
        NamedTextColor color = green <= 10 ? NamedTextColor.RED : green <= 24 ? NamedTextColor.YELLOW : NamedTextColor.GREEN;
        Component plain = line(green, color, 0, null, gold);

        // what was lost shows dark red for a tick, what was healed dark green
        int change = Double.isNaN(bar.flashFrom) ? 0 : (int) Math.round((health - bar.flashFrom) / capacity * LENGTH);
        bar.flashFrom = health;
        if (change == 0) {
            bar.settled = null;
            bar.health.text(plain);
            return;
        }
        if (change < 0) {
            bar.health.text(line(green, color, Math.min(-change, LENGTH - green - gold), NamedTextColor.DARK_RED, gold));
        } else {
            int healed = Math.min(change, green);
            bar.health.text(line(green - healed, color, healed, NamedTextColor.DARK_GREEN, gold));
        }
        bar.settled = plain;
        bar.settleAt = age + 1;
    }

    /** the bar: struck through spaces. health, the flash, absorption, then what's empty */
    private static Component line(int health, NamedTextColor color, int flash, NamedTextColor flashColor, int gold) {
        return Component.text()
                .append(segment(health, color))
                .append(segment(flash, flashColor))
                .append(segment(gold, NamedTextColor.GOLD))
                .append(segment(LENGTH - health - flash - gold, NamedTextColor.DARK_GRAY))
                .build();
    }

    private static Component segment(int length, NamedTextColor color) {
        return length <= 0 ? Component.empty() : Component.text(" ".repeat(length), color, TextDecoration.STRIKETHROUGH);
    }

    /** half hearts to "8.5" */
    private static String hearts(double health) {
        long tenths = Math.round(health / 2 * 10);
        return tenths % 10 == 0 ? String.valueOf(tenths / 10) : tenths / 10 + "." + tenths % 10;
    }

    // ---------- events ----------

    private static void later(int ticks, Runnable run) {
        Bukkit.getScheduler().runTaskLater(plugin, run, ticks);
    }

    /** spawned, or its chunk loaded. a tick later: scripts mark what shouldn't get one right after spawning it */
    @EventHandler
    public void onAdd(EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof LivingEntity living && !(living instanceof Player)) later(1, () -> create(living));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        later(1, () -> create(event.getPlayer()));
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        later(3, () -> create(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        Effects.died(event.getEntity());
        remove(event.getEntity());
    }

    /** their effects stay: relogging doesn't get rid of a disable */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        remove(event.getPlayer());
    }

    @EventHandler
    public void onRemove(EntityRemoveFromWorldEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof LivingEntity) || entity instanceof Player) return;
        Bar bar = BARS.remove(entity.getUniqueId());
        if (!plugin.isEnabled()) return;
        // its chunk can be on its way out: nothing in it may be removed until that's done
        later(1, () -> {
            if (bar != null) bar.parts().forEach(Entity::remove);
            // only out of reach for now, or in another world
            if (!entity.isDead() || Bukkit.getEntity(entity.getUniqueId()) != null) return;
            Effects.forget(entity.getUniqueId());
            SkriptBridge.delete("-no bar::" + SkriptBridge.key(entity));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        later(1, () -> teleported(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(EntityTeleportEvent event) {
        if (BARS.containsKey(event.getEntity().getUniqueId())) later(1, () -> teleported(event.getEntity()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPotionEffect(EntityPotionEffectEvent event) {
        Entity entity = event.getEntity();
        if (!BARS.containsKey(entity.getUniqueId())) return;
        boolean invisibility = event.getModifiedType().equals(PotionEffectType.INVISIBILITY);
        later(1, () -> {
            redrawEffects(entity);
            Bar bar = BARS.get(entity.getUniqueId());
            if (invisibility && bar != null) visibility(bar);
        });
    }

    /** fire, lava, sunlight, fire aspect and the scripts' ignite() all land here */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (BARS.containsKey(event.getEntity().getUniqueId())) later(1, () -> redrawEffects(event.getEntity()));
    }

    /** usually hidden already (ownView). if not, right now rather than next tick */
    @EventHandler
    public void onGlide(EntityToggleGlideEvent event) {
        Bar bar = BARS.get(event.getEntity().getUniqueId());
        if (bar == null) return;
        bar.ownHiddenUntil = age + OWN_SETTLE;
        ownView(bar, false);
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        later(1, () -> {
            Bar bar = BARS.get(event.getPlayer().getUniqueId());
            if (bar != null) visibility(bar);
        });
    }

    /** a command can change their tag, clan or rank */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        later(2, () -> redrawNametag(event.getPlayer()));
    }
}
