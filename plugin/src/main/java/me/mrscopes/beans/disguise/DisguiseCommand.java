package me.mrscopes.beans.disguise;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/**
 * /disguise: the profiles dialog. Its subcommands do the same without it (and are what tests use):
 *   /disguise as <name> [leave] [join]     switch to a profile (leave/join: show those messages, default true)
 *   /disguise self [leave] [join]          back to your own account
 *   /disguise create <name> [uuid|random] [skin username]   a new profile (no uuid: a random one)
 *   /disguise skin <name> [skin username]  wear a real player's skin (none: the default skin)
 *   /disguise group <name> <group>         the group it shows as (right away if someone's on it)
 *   /disguise perms <name> <staff|group>   your staff permissions, or only its group's (/disguise always works)
 *   /disguise delete <name> [wipe|keep]    shows what it'd wipe and asks; wipe: wipe its data now; keep: only off the list
 * /disguises: who is disguised as who.
 */
public final class DisguiseCommand {

    public DisguiseCommand(Commands commands) {
        SuggestionProvider<CommandSourceStack> names = (context, builder) -> {
            if (context.getSource().getSender() instanceof Player player) {
                Profiles.Owner owner = Profiles.owner(Disguises.realOf(player));
                String typed = builder.getRemainingLowerCase();
                if (owner != null) {
                    for (Profiles.Alt alt : owner.alts) {
                        if (alt.name.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(alt.name);
                    }
                }
            }
            return builder.buildFuture();
        };

        SuggestionProvider<CommandSourceStack> groups = (context, builder) -> {
            if (!(context.getSource().getSender() instanceof Player player)) return builder.buildFuture();
            String typed = builder.getRemainingLowerCase();
            for (String group : Disguises.groups(Disguises.realOf(player))) if (group.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(group);
            return builder.buildFuture();
        };

        LiteralArgumentBuilder<CommandSourceStack> disguise = Commands.literal("disguise")
                .requires(source -> Disguises.canUse(source.getSender()))
                .executes(context -> run(context, Disguises::openMain))
                .then(Commands.literal("as")
                        .then(Commands.argument("name", StringArgumentType.word()).suggests(names)
                                .executes(context -> as(context, true, true))
                                .then(Commands.argument("leave", BoolArgumentType.bool())
                                        .then(Commands.argument("join", BoolArgumentType.bool())
                                                .executes(context -> as(context,
                                                        BoolArgumentType.getBool(context, "leave"),
                                                        BoolArgumentType.getBool(context, "join")))))))
                .then(Commands.literal("self")
                        .executes(context -> run(context, player -> Disguises.switchTo(player, null, true, true)))
                        .then(Commands.argument("leave", BoolArgumentType.bool())
                                .then(Commands.argument("join", BoolArgumentType.bool())
                                        .executes(context -> run(context, player -> Disguises.switchTo(player, null,
                                                BoolArgumentType.getBool(context, "leave"),
                                                BoolArgumentType.getBool(context, "join")))))))
                .then(Commands.literal("create")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .executes(context -> create(context, null, null))
                                .then(Commands.argument("uuid", StringArgumentType.word())
                                        .executes(context -> create(context, StringArgumentType.getString(context, "uuid"), null))
                                        .then(Commands.argument("skin", StringArgumentType.word())
                                                .executes(context -> create(context, StringArgumentType.getString(context, "uuid"),
                                                        StringArgumentType.getString(context, "skin")))))))
                .then(Commands.literal("skin")
                        .then(Commands.argument("name", StringArgumentType.word()).suggests(names)
                                .executes(context -> skin(context, ""))
                                .then(Commands.argument("skin", StringArgumentType.word())
                                        .executes(context -> skin(context, StringArgumentType.getString(context, "skin"))))))
                .then(Commands.literal("group")
                        .then(Commands.argument("name", StringArgumentType.word()).suggests(names)
                                .then(Commands.argument("group", StringArgumentType.word()).suggests(groups)
                                        .executes(context -> rank(context, StringArgumentType.getString(context, "group"), null)))))
                .then(Commands.literal("perms")
                        .then(Commands.argument("name", StringArgumentType.word()).suggests(names)
                                .then(Commands.literal("staff").executes(context -> rank(context, null, false)))
                                .then(Commands.literal("group").executes(context -> rank(context, null, true)))))
                .then(Commands.literal("delete")
                        .then(Commands.argument("name", StringArgumentType.word()).suggests(names)
                                .executes(context -> delete(context, player -> alt -> Disguises.confirmDelete(player, alt)))
                                .then(Commands.literal("wipe").executes(context -> delete(context, player -> alt -> Disguises.delete(player, alt, true))))
                                .then(Commands.literal("keep").executes(context -> delete(context, player -> alt -> Disguises.delete(player, alt, false))))));
        commands.register(disguise.build(), "Switch between alternate profiles", List.of("profile", "profiles"));

        commands.register(Commands.literal("disguises")
                .requires(source -> Disguises.canUse(source.getSender()))
                .executes(context -> {
                    Disguises.sendList(context.getSource().getSender());
                    return 1;
                })
                .build(), "Who is disguised as who");
    }

    private static int as(CommandContext<CommandSourceStack> context, boolean leave, boolean join) {
        return run(context, player -> {
            String name = StringArgumentType.getString(context, "name");
            Profiles.Owner owner = Profiles.owner(Disguises.realOf(player));
            Profiles.Alt alt = owner == null ? null : owner.alt(name);
            if (alt == null) Disguises.send(player, "&cYou have no profile named &f" + name + "&c. &7(/disguise create " + name + ")");
            else Disguises.switchTo(player, alt, leave, join);
        });
    }

    private static int rank(CommandContext<CommandSourceStack> context, String group, Boolean groupOnly) {
        return run(context, player -> {
            String name = StringArgumentType.getString(context, "name");
            Profiles.Owner owner = Profiles.owner(Disguises.realOf(player));
            Profiles.Alt alt = owner == null ? null : owner.alt(name);
            if (alt == null) Disguises.send(player, "&cYou have no profile named &f" + name + "&c.");
            else Disguises.setRank(player, alt, group, groupOnly);
        });
    }

    private static int delete(CommandContext<CommandSourceStack> context,
                              java.util.function.Function<Player, java.util.function.Consumer<Profiles.Alt>> action) {
        return run(context, player -> {
            String name = StringArgumentType.getString(context, "name");
            Profiles.Owner owner = Profiles.owner(Disguises.realOf(player));
            Profiles.Alt alt = owner == null ? null : owner.alt(name);
            if (alt == null) Disguises.send(player, "&cYou have no profile named &f" + name + "&c.");
            else action.apply(player).accept(alt);
        });
    }

    private static int skin(CommandContext<CommandSourceStack> context, String username) {
        return run(context, player -> {
            String name = StringArgumentType.getString(context, "name");
            Profiles.Owner owner = Profiles.owner(Disguises.realOf(player));
            Profiles.Alt alt = owner == null ? null : owner.alt(name);
            if (alt == null) Disguises.send(player, "&cYou have no profile named &f" + name + "&c.");
            else Disguises.copySkin(player, alt, username);
        });
    }

    private static int create(CommandContext<CommandSourceStack> context, String uuid, String skin) {
        return run(context, player -> {
            String name = StringArgumentType.getString(context, "name");
            // "random" in the uuid spot: a random one (so a skin can follow it)
            String id = "random".equalsIgnoreCase(uuid) ? null : uuid;
            String problem = Disguises.create(player, name, id, skin);
            if (problem != null) Disguises.send(player, "&c" + problem);
            else Disguises.send(player, "&7Made &d" + name + " &8(" + Profiles.owner(Disguises.realOf(player)).alt(name).uuid
                    + ")&7. &7Switch with &f/disguise as " + name);
        });
    }

    private static int run(CommandContext<CommandSourceStack> context, java.util.function.Consumer<Player> action) {
        if (!(context.getSource().getSender() instanceof Player player)) {
            context.getSource().getSender().sendMessage("Players only.");
            return 0;
        }
        action.accept(player);
        return 1;
    }
}
