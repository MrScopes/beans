package me.mrscopes.beans.enchantments;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.util.Date;
import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.bars.Effects;
import me.mrscopes.beans.hud.EnchantHud;
import me.mrscopes.beans.skript.SkriptBridge;
import me.mrscopes.beans.world.Bounds;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The rules every enchant goes by: which ones an entity has and in what order, whether one may run, and
 * cooldowns. The enchants themselves are scripts (enchantments/custom); what they set is read from
 * {-ce::*} once and kept until zcache.sk says it changed. Combat runs them, MiningEnchants does pickaxes.
 * <p>
 * State stays in the variables the scripts use too: {-cached enchantments::*}, {-enchant cooldown::*},
 * {-cooldown multiplier::*}, {-no proc::*}.
 */
public final class Enchants {

    private Enchants() {}

    /** One enchant as its script and zcache.sk set it. */
    static final class Definition {
        final String name;
        final boolean listed; // has a display and a priority
        final boolean known;
        final double priority;
        final long maxLevel;
        final boolean disabled, ultimate, ability;
        final List<String> abilities;
        final Object onAttack, onAbsorbed, onAttacked, onShoot, onHit, onDeath, onKill;
        /** what it throws and what it stops ({@link Shots}) */
        final Object onShotMove, onShotHit, onShotReturn, onShotEnd, onGuard;
        private final Map<String, Object> thresholds;

        Definition(String name) {
            this.name = name;
            Object priority = get("priority"), max = get("max level");
            listed = get("display") != null && priority != null;
            known = get("display") != null || max != null || get("type") != null;
            this.priority = SkriptBridge.number(priority, 0);
            maxLevel = (long) SkriptBridge.number(max, 0);
            disabled = Boolean.TRUE.equals(get("disabled"));
            ultimate = Boolean.TRUE.equals(get("ultimate"));
            List<String> abilities = new ArrayList<>();
            for (Object each : SkriptBridge.copy("-ce::" + name + "::abilities::*").values()) if (each instanceof String text) abilities.add(text);
            this.abilities = List.copyOf(abilities);
            ability = !abilities.isEmpty();
            onAttack = get("onAttack");
            onAbsorbed = get("onAbsorbed");
            onAttacked = get("onAttacked");
            onShoot = get("onShoot");
            onHit = get("onHit");
            onDeath = get("onDeath");
            onKill = get("onKill");
            onShotMove = get("onShotMove");
            onShotHit = get("onShotHit");
            onShotReturn = get("onShotReturn");
            onShotEnd = get("onShotEnd");
            onGuard = get("onGuard");
            thresholds = new HashMap<>(SkriptBridge.copy("-ce::" + name + "::threshold::*"));
        }

        private Object get(String key) {
            return SkriptBridge.get("-ce::" + name + "::" + key);
        }

        /** the draw an arrow needs, or 0 */
        double threshold(long level) {
            return SkriptBridge.number(thresholds.get(Long.toString(level)), 0);
        }
    }

    record Owned(Definition enchant, long level) {}

    private static final Map<String, Definition> DEFINITIONS = new ConcurrentHashMap<>();

    static Definition definition(String name) {
        return DEFINITIONS.computeIfAbsent(name, Definition::new);
    }

    /** goes up when an enchant's script (re)loads: what shows them is drawn again (UpgradeMenu) */
    private static int version;

    public static int version() {
        return version;
    }

    /** its script (re)loaded. MiningEnchants passes this on */
    public static void reload(String enchantment) {
        version++;
        DEFINITIONS.remove(enchantment);
        ItemLore.reset();
        Combat.runLast();
    }

    public static void reloadAll() {
        version++;
        DEFINITIONS.clear();
        ItemLore.reset();
        Combat.runLast();
    }

    // ---------- what an entity has ----------

    private static ItemStack solid(ItemStack item) {
        return item == null || item.isEmpty() ? null : item;
    }

    static ItemStack tool(Entity entity) {
        return entity instanceof LivingEntity living && living.getEquipment() != null ? solid(living.getEquipment().getItemInMainHand()) : null;
    }

    static ItemStack helmet(Entity entity) {
        return entity instanceof LivingEntity living && living.getEquipment() != null ? solid(living.getEquipment().getHelmet()) : null;
    }

    /** the custom enchants written on an item, by name */
    static Map<String, Long> on(ItemStack item) {
        if (item == null || item.isEmpty()) return Map.of();
        PersistentDataContainer own = item.getPersistentDataContainer().get(CustomEnchantments.enchantmentNamespace, PersistentDataType.TAG_CONTAINER);
        if (own == null) return Map.of();
        Map<String, Long> levels = new HashMap<>();
        for (NamespacedKey key : own.getKeys()) {
            Long level = own.get(key, PersistentDataType.LONG);
            if (level != null) levels.put(key.getKey(), level);
        }
        return levels;
    }

    /**
     * What works on an entity's item, highest priority first. Players always go by their cache, mobs by theirs
     * if they have one (cacheMobEnchantments), otherwise by the item itself.
     */
    static List<Owned> sorted(ItemStack item, Entity entity) {
        String type = item == null ? null : Books.typeOf(item.getType());
        Map<String, ?> levels = Map.of();
        if (entity != null && type != null) levels = SkriptBridge.copy("-cached enchantments::" + SkriptBridge.key(entity) + "::" + type + "::*");
        if (levels.isEmpty() && !(entity instanceof Player)) levels = on(item);
        if (levels.isEmpty()) return List.of();
        List<Owned> found = new ArrayList<>(levels.size());
        for (Map.Entry<String, ?> each : levels.entrySet()) {
            if (each.getKey() == null || !(each.getValue() instanceof Number level)) continue; // "vanilla" is a list
            Definition enchant = definition(each.getKey());
            if (enchant.listed) found.add(new Owned(enchant, level.longValue()));
        }
        // ties by name, so the order is always the same
        found.sort((a, b) -> a.enchant.priority != b.enchant.priority ? Double.compare(b.enchant.priority, a.enchant.priority) : a.enchant.name.compareTo(b.enchant.name));
        return found;
    }

    // ---------- may it run ----------

    /** its "chance" with luck. none = always, 0 = never */
    static boolean roll(String enchantment, long level, double luck) {
        Object value = EnchantStats.stat(enchantment, "chance", level);
        if (value == null) return true;
        double chance = SkriptBridge.number(value, 0) * (1 + luck);
        return chance > 0 && ThreadLocalRandom.current().nextDouble() < chance;
    }

    /** active = an ability they used (ability disable), anything else is a passive (passive disable) */
    static boolean canRun(Entity entity, String enchantment, long level, double luck, boolean active, String ability) {
        if (entity == null) return false;
        Definition enchant = definition(enchantment);
        if (enchant.disabled && !(entity instanceof Player player && player.isOp())) return false;
        if (active) {
            long left = Effects.left(entity.getUniqueId(), "ability disable");
            if (left > 0) {
                if (entity instanceof Player) SkriptBridge.call("abilitiesDisabledNotice", entity, left == Long.MAX_VALUE ? Timespan.infinite() : new Timespan(left));
                return false;
            }
        } else if (Effects.left(entity.getUniqueId(), "passive disable") > 0) return false;

        // "manual chance" enchants roll it themselves
        if (EnchantStats.stat(enchantment, "manual chance", level) == null && !roll(enchantment, level, luck)) return false;

        // with an ability, "cooldown" is the ability's and the passive part has none
        if (!active && enchant.ability) return true;
        Object until = SkriptBridge.get(cooldownName(entity, ability != null ? ability : enchantment));
        return !(until instanceof java.util.Date date) || date.getTime() <= System.currentTimeMillis();
    }

    /** {-no proc::<entity>::<enchantment>}: it doesn't proc on them (rifts and atomic) */
    static boolean blockedOn(Entity target, String enchantment) {
        return target != null && SkriptBridge.get("-no proc::" + SkriptBridge.key(target) + "::" + enchantment) != null;
    }

    // ---------- cooldowns ----------

    private static String cooldownName(Entity entity, String key) {
        return "-enchant cooldown::" + SkriptBridge.key(entity) + "::" + key;
    }

    /** the stat an ability's cooldown is in: the enchant's own uses "cooldown", others "<ability> cooldown" */
    static String cooldownKey(String ability) {
        return ability.equals(SkriptBridge.get("-ce ability::" + ability + "::enchantment")) ? "cooldown" : ability + " cooldown";
    }

    static double cooldownMultiplier(Entity entity) {
        double multiplier = 1;
        for (Object each : SkriptBridge.copy("-cooldown multiplier::" + SkriptBridge.key(entity) + "::*").values()) multiplier *= SkriptBridge.number(each, 1);
        return multiplier;
    }

    static void startCooldown(Entity entity, String enchantment, long level, boolean active, String ability) {
        if (entity == null || !active && definition(enchantment).ability) return;
        Object cooldown = EnchantStats.stat(enchantment, ability != null ? cooldownKey(ability) : "cooldown", level);
        if (!(cooldown instanceof Timespan)) return;
        String name = cooldownName(entity, ability != null ? ability : enchantment);
        SkriptBridge.set(name, new Date(System.currentTimeMillis() + Math.round(EnchantStats.magnitude(cooldown) * cooldownMultiplier(entity))));
        SkriptBridge.set(name + "::level", level);
    }

    static void resetCooldown(Entity entity, String key) {
        SkriptBridge.delete(cooldownName(entity, key == null ? "*" : key));
    }

    static long cooldownLeft(Entity entity, String key) {
        return SkriptBridge.get(cooldownName(entity, key)) instanceof java.util.Date until ? Math.max(0, until.getTime() - System.currentTimeMillis()) : 0;
    }

    /** takes flat + percent (0-100) of what's left off one cooldown, or all of them without a key */
    static void reduceCooldown(Entity entity, long flat, double percent, String key) {
        if (key == null) {
            for (String each : SkriptBridge.copy(cooldownName(entity, "*")).keySet()) if (each != null) reduceCooldown(entity, flat, percent, each);
            return;
        }
        if (!(SkriptBridge.get(cooldownName(entity, key)) instanceof java.util.Date until)) return;
        long left = until.getTime() - System.currentTimeMillis();
        long less = flat + Math.round(left * Math.clamp(percent, 0, 100) / 100);
        if (left <= 0 || less >= left) resetCooldown(entity, key);
        else SkriptBridge.set(cooldownName(entity, key), new Date(until.getTime() - less));
    }

    // ---------- who's an enemy ----------

    static Entity owner(Entity entity) {
        return SkriptBridge.get("-" + SkriptBridge.key(entity) + "::owner") instanceof Entity owner ? owner : null;
    }

    static boolean same(Entity a, Entity b) {
        return a != null && b != null && a.getUniqueId().equals(b.getUniqueId());
    }

    /** whether they're on the same side: clanmates, and anyone's summons with their owner and the owner's clanmates. nobody is their own ally */
    public static boolean ally(Entity a, Entity b) {
        if (a == null || b == null || same(a, b)) return false;
        Entity first = owner(a), second = owner(b);
        if (first == null) first = a;
        if (second == null) second = b;
        if (same(first, second)) return true;
        Object clan = SkriptBridge.get("clan::" + SkriptBridge.key(first));
        return clan != null && Objects.equals(clan, SkriptBridge.get("clan::" + SkriptBridge.key(second)));
    }

    /** whether an enchant from entity should hit target: not them, allies, armor stands or in spawn */
    static boolean enemy(Entity entity, Entity target) {
        if (entity == null || target == null) return false;
        if (target.isDead() || !(target instanceof LivingEntity) || target instanceof ArmorStand || same(entity, target)) return false;
        return !ally(entity, target) && !Bounds.in(target.getLocation(), Bounds.SPAWN);
    }

    /** summons' max health multiplier from "summon health" stats (arise). it's a passive */
    static double summonHealth(Entity owner) {
        double multiplier = 1;
        if (!(owner instanceof Player) || Effects.left(owner.getUniqueId(), "passive disable") > 0) return multiplier;
        for (String type : List.of("sword", "armor", "bow")) {
            for (Map.Entry<String, Object> each : SkriptBridge.list("-cached enchantments::" + SkriptBridge.key(owner) + "::" + type + "::*").entrySet()) {
                if (each.getKey() != null && each.getValue() instanceof Number level && definition(each.getKey()).known)
                    multiplier += SkriptBridge.number(EnchantStats.stat(each.getKey(), "summon health", level.longValue()), 0);
            }
        }
        return multiplier;
    }

    // ---------- abilities ----------

    /**
     * Runs every ability on the item bound to that key, each on its own cooldown. True if any is bound to it,
     * so the key's normal action (drop, swap hands) is skipped.
     */
    static boolean runBind(Player player, String bind, ItemStack item) {
        boolean bound = false;
        for (Owned owned : sorted(item, player)) {
            for (String ability : owned.enchant.abilities) {
                if (!bind.equals(bind(ability, player))) continue;
                Object function = SkriptBridge.get("-ce ability::" + ability + "::function");
                if (function == null) continue;
                bound = true;
                if (!canRun(player, owned.enchant.name, owned.level, 0, true, ability)) continue;
                startCooldown(player, owned.enchant.name, owned.level, true, ability);
                // an enemy's disturb magic: it's used up, but nothing happens
                if (SkriptBridge.has("magicDisturbed") && Boolean.TRUE.equals(SkriptBridge.callValue("magicDisturbed", player, ability))) continue;
                SkriptBridge.run(function, player, owned.level);
            }
        }
        return bound;
    }

    /** the key an ability is on for them (binds belong to the player, not the item) */
    static Object bind(String ability, Player player) {
        Object own = player == null ? null : SkriptBridge.get("ability bind::" + SkriptBridge.key(player) + "::" + ability);
        return own != null ? own : SkriptBridge.get("-ce ability::" + ability + "::bind");
    }

    // ---------- the cache ----------

    private static final List<String> TYPES = List.of("armor", "sword", "pickaxe", "bow");

    /** {-cached enchantments::<player>::<type>::*}: of each type the first item with any counts, the worn helmet and the held item before the rest */
    public static void cache(Player player) {
        Refit.all(player);
        Map<String, Map<String, Object>> found = new HashMap<>();
        ItemStack helmet = helmet(player);
        if (helmet != null && helmet.getType() == Material.LEATHER_HELMET) cacheItem(found, player, "armor", helmet);
        consider(found, player, tool(player));
        for (ItemStack item : player.getInventory().getContents()) consider(found, player, item);

        // borrowed enchantments (gluttony) sit on top of their own while they last
        String key = SkriptBridge.key(player);
        for (String type : List.of("sword", "armor", "bow")) {
            for (Map.Entry<String, Object> stolen : SkriptBridge.copy("-stolen enchantments::" + key + "::" + type + "::*").entrySet()) {
                if (stolen.getKey() == null || !(stolen.getValue() instanceof Number level)) continue;
                Map<String, Object> own = found.computeIfAbsent(type, ignored -> new HashMap<>());
                if (SkriptBridge.number(own.get(stolen.getKey()), 0) < level.doubleValue()) own.put(stolen.getKey(), level);
            }
        }
        store(key, found);
        SkriptBridge.delete("-enchant hud order::" + key + "::*");
        EnchantHud.refresh(player);
    }

    private static void consider(Map<String, Map<String, Object>> found, Player player, ItemStack item) {
        if (item == null || item.isEmpty()) return;
        String type = switch (item.getType()) {
            case DIAMOND_SWORD -> "sword";
            case DIAMOND_PICKAXE -> "pickaxe";
            case LEATHER_HELMET -> "armor";
            case BOW -> "bow";
            default -> null;
        };
        if (type != null && !found.containsKey(type)) cacheItem(found, player, type, item);
    }

    /** the same cache for mobs (bosses, /dummy), from what they wear and hold. cleared on death */
    static void cacheMob(Entity entity) {
        Map<String, Map<String, Object>> found = new HashMap<>();
        EntityEquipment equipment = entity instanceof LivingEntity living ? living.getEquipment() : null;
        if (equipment != null) {
            ItemStack helmet = helmet(entity);
            if (helmet != null && helmet.getType() == Material.LEATHER_HELMET) cacheItem(found, entity, "armor", helmet);
            for (ItemStack item : new ItemStack[]{equipment.getItemInMainHand(), equipment.getItemInOffHand()}) {
                String type = item.isEmpty() ? null : Books.typeOf(item.getType());
                if (type != null && !found.containsKey(type)) cacheItem(found, entity, type, item);
            }
        }
        store(SkriptBridge.key(entity), found);
    }

    private static void cacheItem(Map<String, Map<String, Object>> found, Entity entity, String type, ItemStack item) {
        Map<String, Object> levels = new HashMap<>(on(item));
        // ultimates only count for their wielder (dummies are the exception)
        if (SkriptBridge.get("-dummy::" + SkriptBridge.key(entity)) == null)
            levels.keySet().removeIf(name -> definition(name).ultimate && (!(entity instanceof Player)
                    || !Boolean.TRUE.equals(SkriptBridge.callValue("ultimateActive", entity, new ItemType(item), name))));
        Map<String, Object> vanilla = vanilla(item);
        if (!vanilla.isEmpty()) levels.put("vanilla", vanilla);
        if (!levels.isEmpty()) found.put(type, levels);
    }

    /** an item's vanilla enchants by name ("fire aspect") */
    static Map<String, Object> vanilla(ItemStack item) {
        Map<String, Object> levels = new LinkedHashMap<>();
        if (item == null || item.isEmpty()) return levels;
        for (Map.Entry<Enchantment, Integer> each : item.getEnchantments().entrySet()) levels.put(SkriptBridge.key(each.getKey()), each.getValue());
        return levels;
    }

    /** only writes what changed, so nothing reading it meanwhile sees it empty */
    private static void store(String key, Map<String, Map<String, Object>> found) {
        for (String type : TYPES) replace("-cached enchantments::" + key + "::" + type, found.getOrDefault(type, Map.of()));
    }

    @SuppressWarnings("unchecked")
    private static void replace(String name, Map<String, Object> now) {
        Map<String, Object> before = new HashMap<>(SkriptBridge.copy(name + "::*"));
        for (String each : before.keySet()) if (each != null && !now.containsKey(each)) {
            SkriptBridge.delete(name + "::" + each + "::*");
            SkriptBridge.delete(name + "::" + each);
        }
        now.forEach((each, value) -> {
            if (value instanceof Map<?, ?> nested) replace(name + "::" + each, (Map<String, Object>) nested);
            else if (!value.equals(before.get(each))) SkriptBridge.set(name + "::" + each, value);
        });
    }
}
