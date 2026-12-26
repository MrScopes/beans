package me.mrscopes.beans.skript;

import me.mrscopes.beans.skript.expressions.*;
import me.mrscopes.beans.skript.sections.SecThread;

import ch.njol.skript.Skript;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.addon.AddonModule;

public class BeansSkript implements AddonModule {
    private final SkriptAddon skriptAddon;
    public SkriptAddon getSkriptAddon() {
        return skriptAddon;
    }

    public BeansSkript() {
        skriptAddon = Skript.instance().registerAddon(BeansSkript.class, "Beans");
        skriptAddon.loadModules(this);
    }

    @Override
    public void load(SkriptAddon skriptAddon) {
        ExprBeans.register(skriptAddon.syntaxRegistry());
        ExprCustomEnchantment.register(skriptAddon.syntaxRegistry());
        ExprCustomEnchantments.register(skriptAddon.syntaxRegistry());
        ExprEnchantStat.register(skriptAddon.syntaxRegistry());
        SecThread.register(skriptAddon.syntaxRegistry());
        BeansFunctions.register(skriptAddon);
        BeansFunctions.registerGear(skriptAddon);
        LeaderboardFunctions.register(skriptAddon);
        TextFunctions.register(skriptAddon);
        ChangelogFunctions.register(skriptAddon);
        me.mrscopes.beans.web.Website.registerFunctions(skriptAddon);
        me.mrscopes.beans.disguise.DisguiseFunctions.register(skriptAddon);
        me.mrscopes.beans.voice.VoiceFunctions.register(skriptAddon);
        MenuFunctions.register(skriptAddon);
        BarFunctions.register(skriptAddon);
        HudFunctions.register(skriptAddon);
        EnchantFunctions.register(skriptAddon);
        me.mrscopes.beans.enchantments.EngineFunctions.register(skriptAddon);
        EarningFunctions.register(skriptAddon);
        me.mrscopes.beans.trade.TradeFunctions.register(skriptAddon);
        me.mrscopes.beans.casino.CasinoFunctions.register(skriptAddon);
    }

    @Override
    public String name() {
        return "beans";
    }
}
