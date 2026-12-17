package me.mrscopes.beans.skript.expressions;

import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.util.Kleenean;
import me.mrscopes.beans.enchantments.EnchantStats;
import me.mrscopes.beans.skript.SkriptBridge;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

/**
 * "chance" of "nuke" at 5: an enchant's stat at a level, from {-ce::*} through
 * {@link EnchantStats}' cache. Potion effects above max level are worked out by enchantStatFallback
 * (enchantments/_reflect/_enchantments.sk).
 */
public class ExprEnchantStat extends SimpleExpression<Object> {

    public static void register(SyntaxRegistry registry) {
        registry.register(SyntaxRegistry.EXPRESSION, SyntaxInfo.Expression.builder(ExprEnchantStat.class, Object.class)
                .supplier(ExprEnchantStat::new)
                .addPattern("%string% of %string% at %integer%")
                .build());
    }

    private Expression<String> key;
    private Expression<String> enchantment;
    private Expression<? extends Number> level;

    @Override
    @SuppressWarnings("unchecked")
    public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
        key = (Expression<String>) expressions[0];
        enchantment = (Expression<String>) expressions[1];
        level = (Expression<? extends Number>) expressions[2];
        return true;
    }

    @Override
    protected Object @Nullable [] get(Event event) {
        String key = this.key.getSingle(event);
        String enchantment = this.enchantment.getSingle(event);
        Number levelNumber = this.level.getSingle(event);
        if (key == null || enchantment == null || levelNumber == null) return new Object[0];
        long level = levelNumber.longValue();
        Object value = EnchantStats.stat(enchantment, key, level);
        if (value == EnchantStats.FALLBACK) value = SkriptBridge.callValue("enchantStatFallback", key, enchantment, level);
        return value == null ? new Object[0] : new Object[]{value};
    }

    @Override
    public boolean isSingle() {
        return true;
    }

    @Override
    public Class<?> getReturnType() {
        return Object.class;
    }

    @Override
    public String toString(@Nullable Event event, boolean debug) {
        return key.toString(event, debug) + " of " + enchantment.toString(event, debug) + " at " + level.toString(event, debug);
    }
}
