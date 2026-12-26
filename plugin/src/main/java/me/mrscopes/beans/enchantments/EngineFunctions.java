package me.mrscopes.beans.enchantments;

import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.classes.ClassInfo;
import ch.njol.skript.lang.function.FunctionEvent;
import ch.njol.skript.lang.function.Functions;
import ch.njol.skript.lang.function.JavaFunction;
import ch.njol.skript.lang.function.Parameter;
import ch.njol.skript.registrations.Classes;
import ch.njol.skript.util.Timespan;
import me.mrscopes.beans.bars.Bars;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.function.DefaultFunction;
import org.skriptlang.skript.common.function.FunctionArguments;
import org.skriptlang.skript.common.function.Parameter.Modifier;

import java.util.Map;
import java.util.function.BiFunction;

/** What the enchant scripts use of {@link Enchants}, {@link ItemLore} and {@link ItemUpdates}. */
public final class EngineFunctions {

    private EngineFunctions() {}

    private static DefaultFunction.Builder<Boolean> action(SkriptAddon addon, String name, String description) {
        return DefaultFunction.builder(addon, name, Boolean.class).description(description);
    }

    private static long level(FunctionArguments arguments) {
        return arguments.<Number>get("level").longValue();
    }

    private static double number(FunctionArguments arguments, String name) {
        Number number = arguments.get(name);
        return number == null ? 0 : number.doubleValue();
    }

    private static boolean yes(FunctionArguments arguments, String name) {
        return Boolean.TRUE.equals(arguments.get(name));
    }

    public static void register(SkriptAddon addon) {
        // ---------- /damagereport ----------

        Functions.register(action(addon, "damageReportToggle", "Turns a player's damage report on or off. True: it's on now.")
                .parameter("player", Player.class)
                .build(arguments -> DamageReport.toggle(arguments.get("player"))));

        Functions.register(action(addon, "damageStep", "For the damage report, right after a script sets the damage in a damage event: what did it (an enchantment's id or any text) and whose it is, \"attacker\" or \"victim\".")
                .parameter("victim", Entity.class)
                .parameter("name", String.class)
                .parameter("side", String.class)
                .build(arguments -> {
                    DamageReport.step(arguments.<Entity>get("victim"), arguments.get("name"), arguments.get("side"));
                    return true;
                }));

        // ---------- running enchants ----------

        Functions.register(action(addon, "enchantCanRun", "Whether an enchant may run now: enabled, not sealed, its chance (with luck) and its cooldown. active: an ability they used, ability: which one.")
                .parameter("player", Entity.class)
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("luck", Number.class, Modifier.OPTIONAL)
                .parameter("active", Boolean.class, Modifier.OPTIONAL)
                .parameter("ability", String.class, Modifier.OPTIONAL)
                .build(arguments -> Enchants.canRun(arguments.get("player"), arguments.get("enchantment"), level(arguments), number(arguments, "luck"), yes(arguments, "active"), arguments.get("ability"))));

        Functions.register(action(addon, "enchantChanceRoll", "Rolls an enchant's \"chance\", boosted by luck. No chance = always, 0 = never.")
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("luck", Number.class, Modifier.OPTIONAL)
                .build(arguments -> Enchants.roll(arguments.get("enchantment"), level(arguments), number(arguments, "luck"))));

        Functions.register(action(addon, "isAlly", "Whether they're on the same side: clanmates, and summons with their owner and the owner's clanmates. Nobody is their own ally.")
                .parameter("entity", Entity.class)
                .parameter("other", Entity.class)
                .build(arguments -> Enchants.ally(arguments.get("entity"), arguments.get("other"))));

        Functions.register(action(addon, "enchantEnemy", "Whether an enchant from the first should hit the second: not them, allies (isAlly), armor stands or anyone in spawn.")
                .parameter("player", Entity.class)
                .parameter("entity", Entity.class)
                .build(arguments -> Enchants.enemy(arguments.get("player"), arguments.get("entity"))));

        Functions.register(action(addon, "enchantBlockedOn", "Whether {-no proc::<target>::<enchantment>} keeps that enchant from procing on them.")
                .parameter("target", Entity.class)
                .parameter("enchantment", String.class)
                .build(arguments -> Enchants.blockedOn(arguments.get("target"), arguments.get("enchantment"))));

        Functions.register(DefaultFunction.builder(addon, "summonHealthMultiplier", Number.class)
                .description("What a summon's max health is multiplied by, from its owner's \"summon health\" stats.")
                .parameter("owner", Entity.class)
                .build(arguments -> Enchants.summonHealth(arguments.get("owner"))));

        Functions.register(action(addon, "runAbilityBind", "Runs the abilities on the item bound to that key. True if any is, so the key's normal action is skipped.")
                .parameter("player", Player.class)
                .parameter("bind", String.class)
                .parameter("item", ItemStack.class)
                .build(arguments -> Enchants.runBind(arguments.get("player"), arguments.get("bind"), arguments.get("item"))));

        // ---------- shots and guards (enchantments/projectiles.sk explains them) ----------

        Functions.register(DefaultFunction.builder(addon, "enchantShoot", Number.class)
                .description("Shoots an enchant's projectile and returns its id. speed: blocks a tick, range: blocks, size: how much bigger than their body the hit area is, step: blocks between onShotMove (0: once a tick).")
                .parameter("enchantment", String.class)
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("from", Location.class)
                .parameter("direction", Vector.class)
                .parameter("speed", Number.class)
                .parameter("range", Number.class)
                .parameter("size", Number.class, Modifier.OPTIONAL)
                .parameter("step", Number.class, Modifier.OPTIONAL)
                .parameter("gravity", Number.class, Modifier.OPTIONAL)
                .parameter("walls", Boolean.class, Modifier.OPTIONAL)
                .parameter("pierce", Boolean.class, Modifier.OPTIONAL)
                .parameter("display", Entity.class, Modifier.OPTIONAL)
                .parameter("target", Entity.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Shots.Shot shot = new Shots.Shot(arguments.get("enchantment"), arguments.get("owner"), level(arguments), arguments.get("from"));
                    shot.range = number(arguments, "range");
                    shot.size = number(arguments, "size");
                    shot.step = number(arguments, "step");
                    shot.gravity = number(arguments, "gravity");
                    shot.walls = !Boolean.FALSE.equals(arguments.get("walls"));
                    shot.pierce = yes(arguments, "pierce");
                    shot.display = arguments.get("display");
                    shot.target = arguments.get("target");
                    return Shots.shoot(shot, arguments.get("direction"), number(arguments, "speed"));
                }));

        Functions.register(DefaultFunction.builder(addon, "enchantFollow", Number.class)
                .description("Makes an entity (a bat) an enchant's projectile: it moves how it likes, but guards block it or send it back. Returns the shot's id.")
                .parameter("enchantment", String.class)
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("entity", Entity.class)
                .build(arguments -> Shots.follow(arguments.get("enchantment"), arguments.get("owner"), level(arguments), arguments.get("entity"))));

        Functions.register(DefaultFunction.builder(addon, "enchantBeam", Number.class)
                .description("A shot that's a line (flames, lightning), aimed with enchantBeamTo. End it with shotEnd.")
                .parameter("enchantment", String.class)
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .build(arguments -> Shots.beam(arguments.get("enchantment"), arguments.get("owner"), level(arguments))));

        Functions.register(action(addon, "enchantBeamTo", "Aims a beam. False: a guard stopped it. After this its owner can be someone else (shotOwner).")
                .parameter("shot", Number.class)
                .parameter("from", Location.class)
                .parameter("to", Location.class)
                .build(arguments -> Shots.beamTo(Shots.get(arguments.get("shot")), arguments.get("from"), arguments.get("to"))));

        Functions.register(DefaultFunction.builder(addon, "shotOwner", Entity.class)
                .description("Whose shot it is now, nothing once it's gone.")
                .parameter("shot", Number.class)
                .build(arguments -> {
                    Shots.Shot shot = Shots.get(arguments.get("shot"));
                    return shot == null ? null : shot.owner;
                }));

        Functions.register(DefaultFunction.builder(addon, "shotPower", Number.class)
                .description("What to multiply a shot's damage by: 1, or more once a counter sent it back.")
                .parameter("shot", Number.class)
                .build(arguments -> {
                    Shots.Shot shot = Shots.get(arguments.get("shot"));
                    return shot == null ? 1 : shot.power;
                }));

        Functions.register(action(addon, "shotEnd", "Ends a shot (onShotEnd gets \"removed\").")
                .parameter("shot", Number.class)
                .build(arguments -> {
                    Shots.end(Shots.get(arguments.get("shot")), "removed");
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "enchantGuard", Number.class)
                .description("A ball enemy shots, beams and arrows can't get into. It stays there and blocks them, or with returns: moves with its owner and sends them back the way they look, power times as strong. Returns its id.")
                .parameter("enchantment", String.class)
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("center", Location.class)
                .parameter("radius", Number.class)
                .parameter("duration", Timespan.class)
                .parameter("returns", Boolean.class, Modifier.OPTIONAL)
                .parameter("power", Number.class, Modifier.OPTIONAL)
                .build(arguments -> Shots.guard(arguments.get("enchantment"), arguments.get("owner"), level(arguments), arguments.get("center"), number(arguments, "radius"),
                        arguments.<Timespan>get("duration").getAs(Timespan.TimePeriod.MILLISECOND), yes(arguments, "returns"), arguments.get("power") == null ? 1 : number(arguments, "power"))));

        Functions.register(action(addon, "guardAlive", "Whether a guard is still up.")
                .parameter("guard", Number.class)
                .build(arguments -> Shots.guarding(arguments.get("guard"))));

        Functions.register(action(addon, "guardEnd", "Takes a guard down.")
                .parameter("guard", Number.class)
                .build(arguments -> {
                    Shots.endGuard(arguments.get("guard"));
                    return true;
                }));

        Functions.register(action(addon, "enchantShielded", "Whether a guard is between a blast (or anything that isn't a shot) and them.")
                .parameter("from", Location.class)
                .parameter("victim", Entity.class)
                .parameter("attacker", Entity.class)
                .build(arguments -> Shots.shielded(arguments.get("from"), arguments.get("victim"), arguments.get("attacker"))));

        Functions.register(action(addon, "enchantPlanetaryDevastation", "The planetary devastation ultimate, over where the player looks. gather and hold: ticks, pull: blocks a tick, crush: hearts a second, impact: hearts. False: no room there.")
                .parameter("player", Player.class)
                .parameter("range", Number.class)
                .parameter("radius", Number.class)
                .parameter("size", Number.class)
                .parameter("gather", Number.class)
                .parameter("hold", Number.class)
                .parameter("pull", Number.class)
                .parameter("crush", Number.class)
                .parameter("impact", Number.class)
                .build(arguments -> {
                    Player player = arguments.get("player");
                    double range = number(arguments, "range");
                    org.bukkit.Location eye = player.getEyeLocation();
                    org.bukkit.util.RayTraceResult hit = player.getWorld().rayTraceBlocks(eye, eye.getDirection(), range, org.bukkit.FluidCollisionMode.NEVER, true);
                    org.bukkit.Location aimed = hit == null ? eye.add(eye.getDirection().multiply(range))
                            : hit.getHitPosition().toLocation(player.getWorld()).add(hit.getHitBlockFace().getDirection().multiply(0.1));
                    return PlanetaryDevastation.cast(player, aimed, new PlanetaryDevastation.Settings(number(arguments, "radius"), number(arguments, "size"),
                            (int) number(arguments, "gather"), (int) number(arguments, "hold"), number(arguments, "pull"), number(arguments, "crush"), number(arguments, "impact")));
                }));

        Functions.register(action(addon, "enchantIndrasArrow", "The indra's arrow ultimate: draws it for charge ticks, then shoots where the player looks, speed blocks a tick. False: not in spawn, or not another one yet.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("charge", Number.class)
                .parameter("speed", Number.class)
                .parameter("range", Number.class)
                .build(arguments -> IndrasArrow.cast(arguments.get("player"), level(arguments), (int) number(arguments, "charge"), number(arguments, "speed"), number(arguments, "range"))));

        Functions.register(action(addon, "enchantIndrasBurst", "Where indra's arrow ends: a burst, then a lightning strike a second on every enemy there. damage and strike: hearts. Each hit also runs indrasArrowHit(victim, level, burst).")
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("at", Location.class)
                .parameter("radius", Number.class)
                .parameter("damage", Number.class)
                .parameter("strike", Number.class)
                .parameter("strikes", Number.class)
                .build(arguments -> {
                    IndrasArrow.burst(arguments.get("owner"), level(arguments), arguments.get("at"), number(arguments, "radius"), number(arguments, "damage"), number(arguments, "strike"), (int) number(arguments, "strikes"));
                    return true;
                }));

        Functions.register(action(addon, "enchantRasenshuriken", "The ultra big ball rasenshuriken ultimate: charges it for charge ticks, then throws where the player looks, speed blocks a tick. False: not in spawn, or not another one yet.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("charge", Number.class)
                .parameter("speed", Number.class)
                .parameter("range", Number.class)
                .build(arguments -> Rasenshuriken.cast(arguments.get("player"), level(arguments), (int) number(arguments, "charge"), number(arguments, "speed"), number(arguments, "range"))));

        Functions.register(action(addon, "enchantRasenshurikenBurst", "Where the rasenshuriken end: a ball that pulls enemies in for some seconds, grind hearts a second, then blows up for blast hearts. Each hit also runs rasenshurikenHit(victim, level, blast).")
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("at", Location.class)
                .parameter("radius", Number.class)
                .parameter("grind", Number.class)
                .parameter("seconds", Number.class)
                .parameter("blast", Number.class)
                .build(arguments -> {
                    Rasenshuriken.burst(arguments.get("owner"), level(arguments), arguments.get("at"), number(arguments, "radius"), number(arguments, "grind"), (int) number(arguments, "seconds"), number(arguments, "blast"));
                    return true;
                }));

        Functions.register(action(addon, "enchantAtomic", "What the atomic enchantment looks and sounds like: charges for charge ticks while its reach grows from from to radius, then the blast. No damage. False: theirs is still going.")
                .parameter("player", Player.class)
                .parameter("at", Location.class)
                .parameter("from", Number.class)
                .parameter("radius", Number.class)
                .parameter("charge", Number.class)
                .parameter("blast", Number.class)
                .build(arguments -> Atomic.start(arguments.get("player"), arguments.get("at"), number(arguments, "from"), number(arguments, "radius"), (int) number(arguments, "charge"), (int) number(arguments, "blast"))));

        Functions.register(action(addon, "enchantAtomicStop", "Ends a player's atomic without the blast. False: there's none.")
                .parameter("player", Player.class)
                .build(arguments -> Atomic.stop(arguments.get("player"))));

        Functions.register(action(addon, "enchantMegiddo", "The megiddo ultimate: lenses over the player that send beams at every enemy within radius, one each gap ticks after charge ticks. Each hit runs megiddoHit(victim, owner, level). False: in spawn, no room overhead, or theirs is still up.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("radius", Number.class)
                .parameter("charge", Number.class)
                .parameter("beams", Number.class)
                .parameter("gap", Number.class)
                .build(arguments -> Megiddo.cast(arguments.get("player"), level(arguments), number(arguments, "radius"), (int) number(arguments, "charge"), (int) number(arguments, "beams"), (int) number(arguments, "gap"))));

        Functions.register(action(addon, "enchantBlackFlash", "A spark over the victim only the player sees. window: ticks to look at it, size: blocks off its middle that still count, spread: how far to the side it can be. Runs blackFlashAimed(player, hit) after. False: they have one already.")
                .parameter("player", Player.class)
                .parameter("victim", Entity.class)
                .parameter("window", Number.class)
                .parameter("size", Number.class)
                .parameter("spread", Number.class)
                .build(arguments -> arguments.get("victim") instanceof org.bukkit.entity.LivingEntity victim && BlackFlash.start(arguments.get("player"), victim, (int) number(arguments, "window"), number(arguments, "size"), number(arguments, "spread"))));

        Functions.register(action(addon, "enchantBlackFlashStrike", "What a black flash looks and sounds like when it lands.")
                .parameter("player", Entity.class)
                .parameter("victim", Entity.class)
                .build(arguments -> {
                    if (arguments.get("victim") instanceof org.bukkit.entity.LivingEntity victim) BlackFlash.strike(arguments.get("player"), victim);
                    return true;
                }));

        Functions.register(action(addon, "enchantRasengan", "The rasengan: in their hand for lasts ticks, drills into the first enemy within reach, runs rasenganHit(victim, owner, level) and throws them. False: in spawn, or theirs is still up.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("lasts", Number.class)
                .parameter("reach", Number.class)
                .parameter("launch", Number.class)
                .build(arguments -> Rasengan.cast(arguments.get("player"), level(arguments), (int) number(arguments, "lasts"), number(arguments, "reach"), number(arguments, "launch"))));

        Functions.register(action(addon, "enchantAlmightyPush", "The almighty push ultimate: lifts them height blocks over charge ticks, then throws every enemy below within radius, down to the y of bottom. Runs almightyPushHit(victim, owner, level, wall) on each, again if they hit a wall or the ground. False: in spawn, or theirs is still going.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("radius", Number.class)
                .parameter("charge", Number.class)
                .parameter("height", Number.class)
                .parameter("force", Number.class)
                .parameter("bottom", Number.class)
                .build(arguments -> AlmightyPush.cast(arguments.get("player"), level(arguments), number(arguments, "radius"), (int) number(arguments, "charge"), number(arguments, "height"), number(arguments, "force"), number(arguments, "bottom"))));

        Functions.register(action(addon, "enchantDunkHold", "A basketball bounces next to them for that many ticks. 0: takes it away.")
                .parameter("player", Player.class)
                .parameter("ticks", Number.class)
                .build(arguments -> {
                    int ticks = (int) number(arguments, "ticks");
                    if (ticks > 0) Dunk.hold(arguments.get("player"), ticks);
                    else Dunk.drop(arguments.get("player"));
                    return true;
                }));

        Functions.register(action(addon, "enchantDunkBall", "Puts a basketball on an arrow.")
                .parameter("arrow", Entity.class)
                .build(arguments -> {
                    if (!(arguments.get("arrow") instanceof org.bukkit.entity.AbstractArrow arrow)) return false;
                    Dunk.carry(arrow);
                    return true;
                }));

        Functions.register(action(addon, "enchantDunkHoop", "A hoop that dunks on the victim, or without one waits that many ticks for an enemy within radius. Runs dunkHit(victim, owner, level). False: in spawn.")
                .parameter("owner", Entity.class)
                .parameter("level", Number.class)
                .parameter("at", Location.class)
                .parameter("radius", Number.class)
                .parameter("ticks", Number.class)
                .parameter("victim", Entity.class, Modifier.OPTIONAL)
                .build(arguments -> Dunk.hoop(arguments.get("owner"), level(arguments), arguments.get("at"), arguments.get("victim") instanceof org.bukkit.entity.LivingEntity victim ? victim : null, number(arguments, "radius"), (int) number(arguments, "ticks"))));

        Functions.register(action(addon, "enchantSmokeBomb", "Smoke bomb's cloud: a dome of smoke around a spot on the ground. Only looks.")
                .parameter("at", Location.class)
                .parameter("radius", Number.class)
                .parameter("ticks", Number.class)
                .build(arguments -> SmokeBomb.start(arguments.get("at"), number(arguments, "radius"), (int) number(arguments, "ticks"))));

        Functions.register(action(addon, "enchantHollowBlue", "Hollow purple's blue: a point where they aim that drags enemies and blocks within radius into it for lasts ticks. All three run hollowPurpleHit(victim, owner, level, technique) on who they hit. False: in spawn, or theirs is still up.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("range", Number.class)
                .parameter("radius", Number.class)
                .parameter("lasts", Number.class)
                .build(arguments -> HollowPurple.blue(arguments.get("player"), level(arguments), number(arguments, "range"), number(arguments, "radius"), (int) number(arguments, "lasts"))));

        Functions.register(action(addon, "enchantHollowRed", "Hollow purple's red: a shot that throws away everything within radius of what it hits.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("range", Number.class)
                .parameter("speed", Number.class)
                .parameter("radius", Number.class)
                .parameter("force", Number.class)
                .build(arguments -> HollowPurple.red(arguments.get("player"), level(arguments), number(arguments, "range"), number(arguments, "speed"), number(arguments, "radius"), number(arguments, "force"))));

        Functions.register(action(addon, "enchantHollowPurple", "Hollow purple itself: both merge for charge ticks, then a ball of that radius erases what it goes through.")
                .parameter("player", Player.class)
                .parameter("level", Number.class)
                .parameter("range", Number.class)
                .parameter("speed", Number.class)
                .parameter("radius", Number.class)
                .parameter("charge", Number.class)
                .build(arguments -> HollowPurple.purple(arguments.get("player"), level(arguments), number(arguments, "range"), number(arguments, "speed"), number(arguments, "radius"), (int) number(arguments, "charge"))));

        // ---------- king of the hill (events/koth.sk) ----------

        Functions.register(action(addon, "kothStart", "Puts up a hill on a free spot. length, claim, extend and most: seconds. False: one is up already, or there's no room.")
                .parameter("length", Number.class)
                .parameter("claim", Number.class)
                .parameter("extend", Number.class)
                .parameter("most", Number.class)
                .build(arguments -> me.mrscopes.beans.world.Koth.start(org.bukkit.Bukkit.getWorlds().getFirst(), new me.mrscopes.beans.world.Koth.Times(
                        (int) (number(arguments, "length") * 20), (int) (number(arguments, "claim") * 20), (int) (number(arguments, "extend") * 20), (int) (number(arguments, "most") * 20)))));

        Functions.register(action(addon, "kothStop", "Takes the hill down, nobody wins. False: there's none.")
                .build(arguments -> me.mrscopes.beans.world.Koth.stop()));

        Functions.register(action(addon, "kothOpen", "Whether there's a hill that can still be won.")
                .build(arguments -> me.mrscopes.beans.world.Koth.open()));

        Functions.register(DefaultFunction.builder(addon, "kothLocation", org.bukkit.Location.class)
                .description("The middle of the hill, nothing without one.")
                .build(arguments -> me.mrscopes.beans.world.Koth.location()));

        Functions.register(action(addon, "kothProtects", "Whether the hill keeps blocks there from changing. Anything that changes blocks outside the mine has to ask.")
                .parameter("at", org.bukkit.Location.class)
                .build(arguments -> me.mrscopes.beans.world.Koth.protects(arguments.<org.bukkit.Location>get("at"))));

        // ---------- cooldowns ----------

        Functions.register(action(addon, "startEnchantCooldown", "Starts an enchant's cooldown, or that of its ability (active, ability).")
                .parameter("player", Entity.class)
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("active", Boolean.class, Modifier.OPTIONAL)
                .parameter("ability", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Enchants.startCooldown(arguments.get("player"), arguments.get("enchantment"), level(arguments), yes(arguments, "active"), arguments.get("ability"));
                    return true;
                }));

        Functions.register(action(addon, "resetEnchantCooldown", "Ends one cooldown (an enchant's or an ability's id), or every one without it.")
                .parameter("player", Entity.class)
                .parameter("enchantment", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Enchants.resetCooldown(arguments.get("player"), arguments.get("enchantment"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "getRemainingEnchantCooldown", Timespan.class)
                .description("How long a cooldown has left, 0 seconds if it's ready.")
                .parameter("player", Entity.class)
                .parameter("enchantment", String.class)
                .build(arguments -> new Timespan(Enchants.cooldownLeft(arguments.get("player"), arguments.get("enchantment")))));

        Functions.register(action(addon, "reduceCooldown", "Takes a flat time and a percent (0-100) of what's left off one cooldown, or off every one without an enchantment.")
                .parameter("player", Entity.class)
                .parameter("flat", Timespan.class, Modifier.OPTIONAL)
                .parameter("percent", Number.class, Modifier.OPTIONAL)
                .parameter("enchantment", String.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Timespan flat = arguments.get("flat");
                    Enchants.reduceCooldown(arguments.get("player"), flat == null ? 0 : flat.getAs(Timespan.TimePeriod.MILLISECOND), number(arguments, "percent"), arguments.get("enchantment"));
                    return true;
                }));

        Functions.register(DefaultFunction.builder(addon, "abilityCooldownKey", String.class)
                .description("The stat an ability's cooldown is in.")
                .parameter("ability", String.class)
                .build(arguments -> Enchants.cooldownKey(arguments.get("ability"))));

        // ---------- what they have ----------

        keyed("sortedEnchantments", "player", Entity.class, (item, entity) -> {
            java.util.LinkedHashMap<String, Object> levels = new java.util.LinkedHashMap<>();
            for (Enchants.Owned owned : Enchants.sorted(item, (Entity) entity)) levels.put(owned.enchant().name, owned.level());
            return levels;
        });
        keyed("keyedVanillaEnchantments", null, null, (item, nothing) -> Enchants.vanilla(item));

        Functions.register(action(addon, "cacheEnchantments", "Looks up again which enchants a player has on.")
                .parameter("player", Player.class)
                .build(arguments -> {
                    Player player = arguments.get("player");
                    Bars.main(() -> Enchants.cache(player));
                    return true;
                }));

        Functions.register(action(addon, "cacheMobEnchantments", "The same for a mob, from what it wears and holds. Cleared when it dies.")
                .parameter("entity", Entity.class)
                .build(arguments -> {
                    Entity entity = arguments.get("entity");
                    Bars.main(() -> Enchants.cacheMob(entity));
                    return true;
                }));

        // ---------- items ----------

        Functions.register(DefaultFunction.builder(addon, "enchantItem", ItemStack.class)
                .description("The item with an enchant at that level (0 takes it off) and its lore. player: whose it is, for their binds.")
                .parameter("item", ItemStack.class)
                .parameter("enchantment", String.class)
                .parameter("level", Number.class)
                .parameter("player", Player.class, Modifier.OPTIONAL)
                .build(arguments -> ItemLore.enchant(arguments.get("item"), arguments.get("enchantment"), level(arguments), arguments.get("player"))));

        Functions.register(DefaultFunction.builder(addon, "updatedItem", ItemStack.class)
                .description("An enchanted item or book as it should look now: air if it goes away, nothing if it's fine or needs the main thread (needsAscendedSerial).")
                .parameter("item", ItemStack.class)
                .parameter("player", Player.class, Modifier.OPTIONAL)
                .build(arguments -> ItemLore.update(arguments.get("item"), arguments.get("player")).item()));

        Functions.register(action(addon, "sameItem", "The server's own test for whether a slot changed.")
                .parameter("first", ItemStack.class)
                .parameter("second", ItemStack.class)
                .build(arguments -> ItemLore.same(arguments.get("first"), arguments.get("second"))));

        Functions.register(action(addon, "needsAscendedSerial", "Whether updating the item hands out a new ascended number, which only the main thread may.")
                .parameter("item", ItemStack.class)
                .build(arguments -> ItemLore.needsSerial(arguments.get("item"))));

        Functions.register(action(addon, "updateInventory", "Brings every enchanted item and book in an inventory up to date, off the main thread. Items that move meanwhile are never written over.")
                .parameter("inventory", Inventory.class)
                .parameter("player", Player.class, Modifier.OPTIONAL)
                .build(arguments -> {
                    Inventory inventory = arguments.get("inventory");
                    Player player = arguments.get("player");
                    Bars.main(() -> ItemUpdates.update(inventory, player));
                    return true;
                }));

        Functions.register(action(addon, "enchantLoreReset", "Has lore texts made again, after the scripts that write them reload.")
                .build(arguments -> {
                    ItemLore.reset();
                    return true;
                }));
    }

    /** a function with a list as its answer, with keys: "for {_enchantment}, {_level} in keyed name(...)" */
    private static void keyed(String name, String second, Class<?> type, BiFunction<ItemStack, Object, Map<String, ?>> answer) {
        Parameter<?> item = new Parameter<>("item", Classes.getExactClassInfo(ItemType.class), true, null);
        Parameter<?>[] parameters = second == null ? new Parameter<?>[]{item} : new Parameter<?>[]{item, new Parameter<>(second, info(type), true, null)};
        Functions.registerFunction(new JavaFunction<Object>(name, parameters, Classes.getExactClassInfo(Object.class), false) {
            /** per thread: the scripts use these async too */
            private final ThreadLocal<String[]> keys = new ThreadLocal<>();

            @Override
            public Object[] execute(FunctionEvent<?> event, Object[][] arguments) {
                Object given = arguments.length == 0 || arguments[0] == null || arguments[0].length == 0 ? null : arguments[0][0];
                ItemStack stack = given instanceof ItemType itemType ? itemType.getRandom() : null;
                Object other = arguments.length < 2 || arguments[1] == null || arguments[1].length == 0 ? null : arguments[1][0];
                Map<String, ?> values = answer.apply(stack, other);
                keys.set(values.keySet().toArray(new String[0]));
                return values.values().toArray();
            }

            @Override
            public String[] returnedKeys() {
                return keys.get();
            }

            @Override
            public boolean resetReturnValue() {
                keys.remove();
                return true;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> ClassInfo<T> info(Class<?> type) {
        return (ClassInfo<T>) Classes.getExactClassInfo(type);
    }
}
