package me.mrscopes.beans.leaderboard;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.papermc.paper.command.brigadier.Commands;

import java.util.Locale;

/** /top [board]: a board's top 5, and your own row under it when you're lower. */
public final class TopCommand {
    public TopCommand(Commands commands) {
        commands.register(
                Commands.literal("top")
                        .executes(context -> {
                            Leaderboards.sendTop(context.getSource().getSender(), null);
                            return 1;
                        })
                        .then(Commands.argument("board", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    String typed = builder.getRemainingLowerCase();
                                    for (String id : Leaderboards.ids()) {
                                        if (id.toLowerCase(Locale.ROOT).startsWith(typed)) builder.suggest(id);
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(context -> {
                                    Leaderboards.sendTop(context.getSource().getSender(),
                                            StringArgumentType.getString(context, "board"));
                                    return 1;
                                }))
                        .build(),
                "Leaderboards: /top <board>"
        );
    }
}
