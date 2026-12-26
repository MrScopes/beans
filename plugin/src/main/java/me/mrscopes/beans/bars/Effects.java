package me.mrscopes.beans.bars;

import me.mrscopes.beans.Beans;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * What's on an entity besides its potion effects, and the text of its effects bar (drawn by {@link Bars}).
 * An effect is only a name to this: scripts make up new ones whenever they like (healthbar/effects.sk),
 * their icon is {@code {-effect::<effect>::display}} and what they do is up to the script.
 * <ul>
 * <li>a time: shows the seconds left, gone when it runs out</li>
 * <li>stacks: show their count until they're set to 0, or until its time is up if it has one too</li>
 * </ul>
 * Reading (has, left) is safe from any thread.
 */
public final class Effects {
    /** a jump boost this strong stops jumping: shown as "jump disable" */
    private static final int JUMP_DISABLE_AMPLIFIER = 99;
    /** an effect with longer left than this isn't counted down on the bar */
    private static final int LONG = 72000;
    private static final String SMALL = "⁰¹²³⁴⁵⁶⁷⁸⁹";

    private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();

    private Effects() {}

    private static final class Entry {
        /** when it ends (millis), 0 = it isn't timed */
        volatile long until;
        volatile int stacks;
        /** instead of the effect's own icon, null = its own */
        volatile String icon;

        boolean expired() {
            return until > 0 && until <= System.currentTimeMillis();
        }
    }

    private static final class State {
        final Map<String, Entry> entries = new ConcurrentSkipListMap<>();
        volatile boolean firework;
        volatile long jumpUntil;
        /** when they can jump again, 0 = they can */
        volatile long jumpLock;
    }

    /** the bar's text, and whether something on it is counting down */
    record Drawn(String text, boolean timed) {}

    // ---------- for scripts ----------

    /** starts an effect. add: on top of what's left (it never shortens one that's running). since: when a "jump disable" that's renewed every tick (quagmire) started, null for one that lasts by itself */
    public static void apply(Entity entity, String effect, long millis, boolean add, Long since) {
        String name = name(effect);
        int ticks = (int) Math.min(millis / 50, Integer.MAX_VALUE / 2);
        switch (name) {
            case "elytra disable" -> {
                if (entity instanceof Player player) {
                    player.setCooldown(Material.ELYTRA, add ? player.getCooldown(Material.ELYTRA) + ticks : ticks);
                }
            }
            case "firework disable" -> {
                if (entity instanceof Player player) {
                    player.setCooldown(Material.FIREWORK_ROCKET, ticks);
                    state(entity).firework = true;
                }
            }
            case "jump disable" -> {
                long now = System.currentTimeMillis();
                State state = state(entity);
                state.jumpUntil = since != null ? after(since, millis) : Math.max(state.jumpUntil, after(now, millis));
                if (entity instanceof LivingEntity living) lockJump(living, state, since != null ? now + 150 : after(now, millis));
            }
            default -> {
                Entry entry = entry(entity, name);
                long now = System.currentTimeMillis();
                entry.until = add && entry.until > 0 ? after(entry.until, millis) : Math.max(entry.until, after(now, millis));
            }
        }
    }

    /** no jumping until then (it never shortens one) */
    private static void lockJump(LivingEntity entity, State state, long until) {
        boolean locked = state.jumpLock > 0;
        state.jumpLock = Math.max(state.jumpLock, until);
        if (locked) return;
        AttributeInstance jump = entity.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null && jump.getModifier(noJump()) == null) jump.addTransientModifier(new AttributeModifier(noJump(), -1, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        unlockLater(entity, state);
    }

    private static void unlockLater(LivingEntity entity, State state) {
        long left = Math.min(state.jumpLock - System.currentTimeMillis(), LONG * 50L);
        Bukkit.getScheduler().runTaskLater(Beans.getInstance(), () -> {
            if (state.jumpLock > System.currentTimeMillis()) unlockLater(entity, state);
            else unlockJump(entity, state);
        }, Math.max(1, (left + 49) / 50));
    }

    private static void unlockJump(Entity entity, State state) {
        state.jumpLock = 0;
        AttributeInstance jump = entity instanceof LivingEntity living ? living.getAttribute(Attribute.JUMP_STRENGTH) : null;
        if (jump != null) jump.removeModifier(noJump());
    }

    private static NamespacedKey noJump() {
        return new NamespacedKey(Beans.getInstance(), "no_jump");
    }

    public static void stacks(Entity entity, String effect, int stacks) {
        if (stacks > 0) {
            entry(entity, name(effect)).stacks = stacks;
            return;
        }
        State state = STATES.get(entity.getUniqueId());
        Entry entry = state == null ? null : state.entries.get(name(effect));
        if (entry == null) return;
        entry.stacks = 0;
        if (entry.until == 0) state.entries.remove(name(effect));
    }

    /** this entity's own icon for an effect it has, null for the usual one again */
    public static void icon(Entity entity, String effect, String icon) {
        entry(entity, name(effect)).icon = icon;
    }

    public static void clear(Entity entity, String effect) {
        State state = STATES.get(entity.getUniqueId());
        if (state == null) return;
        state.entries.remove(name(effect));
        if (name(effect).equals("jump disable")) unlockJump(entity, state);
    }

    public static void clearAll(Entity entity) {
        State state = STATES.get(entity.getUniqueId());
        if (state == null) return;
        state.entries.clear();
        unlockJump(entity, state);
    }

    /** millis a timed effect has left, 0 if it isn't on (Long.MAX_VALUE: forever) */
    public static long left(UUID entity, String effect) {
        State state = STATES.get(entity);
        if (state != null && name(effect).equals("jump disable")) return state.jumpLock == 0 ? 0 : Math.max(0, state.jumpLock - System.currentTimeMillis());
        Entry entry = state == null ? null : state.entries.get(name(effect));
        if (entry == null || entry.until == 0) return 0;
        return entry.until == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0, entry.until - System.currentTimeMillis());
    }

    // ---------- for Bars ----------

    /** they died: timed ones end. stacks stay, whoever owns them clears them (some have more to undo) */
    static void died(Entity entity) {
        State state = STATES.get(entity.getUniqueId());
        if (state == null) return;
        state.entries.values().removeIf(entry -> entry.until > 0);
        unlockJump(entity, state);
    }

    /** the bar went away: how these two show starts over */
    static void barRemoved(Entity entity) {
        State state = STATES.get(entity.getUniqueId());
        if (state == null) return;
        state.firework = false;
        state.jumpUntil = 0;
    }

    static void forget(UUID entity) {
        STATES.remove(entity);
    }

    static Drawn draw(LivingEntity entity) {
        List<String> shown = new ArrayList<>();
        boolean timed = false;
        boolean jumpDisabled = false;
        long now = System.currentTimeMillis();
        State state = STATES.get(entity.getUniqueId());
        if (state != null && state.jumpLock > now) jumpDisabled = true;

        Set<Object> hidden = null;
        for (PotionEffect effect : entity.getActivePotionEffects()) {
            if (effect.getType().equals(PotionEffectType.JUMP_BOOST) && effect.getAmplifier() >= JUMP_DISABLE_AMPLIFIER) {
                jumpDisabled = true;
                continue;
            }
            String type = effect.getType().getKey().getKey().replace('_', ' ');
            if (hidden == null) hidden = new HashSet<>(SkriptBridge.list("-effects bar hidden::*").values());
            if (hidden.contains(type) || !(SkriptBridge.get("-effect::" + type + "::display") instanceof String icon)) continue;
            shown.add(entry(icon, effect.getAmplifier() > 0 ? effect.getAmplifier() + 1 : 0));
            if (!effect.isInfinite() && effect.getDuration() < LONG) timed = true;
        }

        if (jumpDisabled) {
            shown.add(entry(iconOf("jump disable"), state == null ? 0 : seconds(state.jumpUntil - now)));
            timed = true;
        } else if (state != null) {
            state.jumpUntil = 0;
        }

        if (entity instanceof Player player) {
            int elytra = player.getCooldown(Material.ELYTRA);
            if (elytra > 0) {
                shown.add(entry(iconOf("elytra disable"), seconds(elytra * 50L)));
                timed = true;
            }
            // only when it was disabled: using one has a cooldown too
            if (state != null && state.firework) {
                int firework = player.getCooldown(Material.FIREWORK_ROCKET);
                if (firework > 0) {
                    shown.add(entry(iconOf("firework disable"), seconds(firework * 50L)));
                    timed = true;
                } else {
                    state.firework = false;
                }
            }
        }

        if (state != null) {
            state.entries.values().removeIf(Entry::expired);
            List<String> stacked = new ArrayList<>();
            for (Map.Entry<String, Entry> each : state.entries.entrySet()) {
                Entry entry = each.getValue();
                String icon = entry.icon != null ? entry.icon : iconOf(each.getKey());
                if (entry.until > 0) {
                    boolean forever = entry.until == Long.MAX_VALUE;
                    // with both, the count is the interesting part
                    shown.add(entry(icon, entry.stacks > 0 ? entry.stacks : forever ? 0 : seconds(entry.until - now)));
                    if (!forever) timed = true;
                } else if (entry.stacks > 0) {
                    stacked.add(entry(icon, entry.stacks));
                }
            }
            shown.addAll(stacked);
        }

        if (entity.getFireTicks() > 0) {
            shown.add(entry(iconOf("ignite"), seconds(entity.getFireTicks() * 50L)));
            timed = true;
        }
        return new Drawn(String.join(" ", shown), timed);
    }

    // ---------- helpers ----------

    /** script names don't care about case */
    private static String name(String effect) {
        return effect.toLowerCase(Locale.ROOT);
    }

    private static State state(Entity entity) {
        return STATES.computeIfAbsent(entity.getUniqueId(), uuid -> new State());
    }

    private static Entry entry(Entity entity, String name) {
        Entry entry = state(entity).entries.computeIfAbsent(name, ignored -> new Entry());
        // it ran out and the bar hasn't been drawn since: that's over
        if (entry.expired()) {
            entry.until = 0;
            entry.stacks = 0;
            entry.icon = null;
        }
        return entry;
    }

    private static long after(long from, long millis) {
        return millis > Long.MAX_VALUE / 4 || from == Long.MAX_VALUE ? Long.MAX_VALUE : from + millis;
    }

    /** its name if no script gave it an icon */
    private static String iconOf(String effect) {
        return SkriptBridge.get("-effect::" + effect + "::display") instanceof String icon ? icon : "<gray>" + effect;
    }

    /** the icon with a small number after it, white whatever color the icon left behind. 0 = no number */
    private static String entry(String icon, int number) {
        if (number <= 0) return icon;
        StringBuilder small = new StringBuilder(icon).append("<white>");
        for (char digit : String.valueOf(number).toCharArray()) small.append(SMALL.charAt(digit - '0'));
        return small.toString();
    }

    /** rounded up, 0 under a second */
    private static int seconds(long millis) {
        long ticks = millis / 50;
        return ticks >= 20 ? (int) Math.min((ticks + 19) / 20, Integer.MAX_VALUE) : 0;
    }
}
