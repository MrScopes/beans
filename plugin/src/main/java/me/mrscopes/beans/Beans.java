package me.mrscopes.beans;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import me.mrscopes.beans.command.Registry;
import me.mrscopes.beans.display.PlayerDisplays;
import me.mrscopes.beans.display.PrivateEntities;
import me.mrscopes.beans.leaderboard.Leaderboards;
import me.mrscopes.beans.menu.Menus;
import me.mrscopes.beans.mine.AsyncBlocks;
import me.mrscopes.beans.mine.MiningEnchants;
import me.mrscopes.beans.mine.MiningRewards;
import me.mrscopes.beans.map.MapManager;
import me.mrscopes.beans.mine.MineManager;
import me.mrscopes.beans.puppet.Puppets;
import me.mrscopes.beans.skript.BeansSkript;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class Beans extends JavaPlugin {
    private static Beans instance;
    public static Beans getInstance() {
        return instance;
    }

    private MiniMessage miniMessage;
    public MiniMessage getMiniMessage() {
        return miniMessage;
    }

    private MapManager mapManager;
    public MapManager getMapManager() {
        return mapManager;
    }

    private MineManager mineManager;
    public MineManager getMineManager() {
        return mineManager;
    }

    private BeansSkript skript;
    public BeansSkript getSkript() {
        return skript;
    }

    @Override
    public void onEnable() {
        instance = this;
        
        skript = new BeansSkript();
        miniMessage = MiniMessage.miniMessage();

        mapManager = new MapManager(this);
        mineManager = new MineManager(this);
        PlayerDisplays.enable(this);
        Leaderboards.enable(this);
        PrivateEntities.enable(this);
        Menus.enable(this);
        me.mrscopes.beans.bars.Bars.enable(this);
        me.mrscopes.beans.hud.EnchantHud.enable(this);
        me.mrscopes.beans.enchantments.BookEvents.enable(this);
        me.mrscopes.beans.enchantments.Combat.enable(this);
        me.mrscopes.beans.enchantments.Shots.enable(this);
        me.mrscopes.beans.enchantments.PlanetaryDevastation.enable(this);
        me.mrscopes.beans.enchantments.Scenes.enable(this);
        me.mrscopes.beans.enchantments.ItemUpdates.enable(this);
        me.mrscopes.beans.world.Protection.enable(this);
        me.mrscopes.beans.world.Koth.enable(this);
        me.mrscopes.beans.trade.Trades.enable(this);
        me.mrscopes.beans.sidebar.Levels.enable(this);
        me.mrscopes.beans.sidebar.Sidebar.enable(this);
        me.mrscopes.beans.casino.Casino.enable(this);
        AsyncBlocks.enable(this);
        MiningEnchants.enable(this);
        MiningRewards.enable(this);
        Puppets.enable(this);
        me.mrscopes.beans.disguise.Disguises.enable(this);
        me.mrscopes.beans.voice.VoiceMutes.enable(this);
        me.mrscopes.beans.web.Website.enable(this);

        this.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, commands -> {
            new Registry(commands.registrar());
        });

        Bukkit.getScheduler().runTask(this, () -> {
            mineManager.generateMineSnapshots(() -> {
                getLogger().info("Mines loaded: " + mineManager.getMineCount());
                mineManager.restoreRandomMine();
                getLogger().info("Restored a random mine.");
            });
        });
    }

    @Override
    public void onDisable() {
        me.mrscopes.beans.test.FakePlayers.removeAll();
        me.mrscopes.beans.web.Website.disable();
        Puppets.disable();
        Menus.disable();
        me.mrscopes.beans.mine.MineCrystal.remove();
        me.mrscopes.beans.bars.Bars.disable();
        me.mrscopes.beans.hud.EnchantHud.disable();
        me.mrscopes.beans.enchantments.Shots.disable();
        me.mrscopes.beans.enchantments.PlanetaryDevastation.disable();
        me.mrscopes.beans.enchantments.Scenes.disable();
        me.mrscopes.beans.world.Koth.disable();
        me.mrscopes.beans.enchantments.ItemUpdates.disable();
        me.mrscopes.beans.trade.Trades.disable();
        me.mrscopes.beans.sidebar.Sidebar.disable();
        me.mrscopes.beans.sidebar.Levels.disable();
        me.mrscopes.beans.casino.Casino.disable();
        Leaderboards.disable();
        MiningEnchants.disable();
        AsyncBlocks.disable();
        if (mineManager != null) {
            mineManager.stopBeaconSoundTask();
        }
    }
}
